package org.vaxcer.data.kafka

import org.vaxcer.messaging.MessageObserver
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.Uuid
import org.slf4j.LoggerFactory
import java.time.Duration as PollDuration
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.toJavaDuration

/** Owns all consumer calls and keeps polling while a handler runs. */
internal class KafkaPollLoop(
    private val consumer: Consumer<ByteArray, ByteArray>,
    private val subscription: KafkaSubscription,
    private val observers: List<MessageObserver>,
    private val lag: KafkaLag? = null,
    private val retryBackoff: Duration = 1.seconds,
    private val clock: TimeSource = TimeSource.Monotonic,
    private val topicId: suspend () -> Uuid = { error("No Kafka topic ID lookup configured") },
) : ConsumerRebalanceListener {
    private val checkpointSubscription = subscription as? KafkaCheckpointSubscription
    private val retryAt = mutableMapOf<TopicPartition, TimeMark>()
    private var lifetime: CoroutineContext = EmptyCoroutineContext
    private var processing: TopicPartition? = null
    private var revoked = false
    private var task: Deferred<Throwable?>? = null

    suspend fun run(stopping: () -> Boolean) {
        lifetime = currentCoroutineContext()[Job] ?: EmptyCoroutineContext
        consumer.subscribe(listOf(subscription.topic), this)
        try {
            while (!stopping()) {
                currentCoroutineContext().ensureActive()
                val records = consumer.poll(nextPollTimeout())
                if (stopping()) break
                // max.poll.records=1 keeps later records available if the handler fails or the consumer loses the partition.
                val record = if (records.count() == 0) null else records.single()
                lag?.sample(record)
                if (record != null) process(record)
            }
        } finally {
            lag?.clear()
        }
    }

    private fun nextPollTimeout(): PollDuration {
        var timeout = POLL
        val retries = retryAt.iterator()
        while (retries.hasNext()) {
            val (partition, deadline) = retries.next()
            val remaining = -deadline.elapsedNow()
            if (remaining.isPositive()) {
                timeout = minOf(timeout, remaining.toJavaDuration())
            } else {
                consumer.resume(listOf(partition))
                retries.remove()
            }
        }
        return timeout
    }

    override fun onPartitionsRevoked(partitions: Collection<TopicPartition>) {
        releasePartitions(partitions)
        subscription.rebalanceListener?.onPartitionsRevoked(partitions)
    }

    override fun onPartitionsLost(partitions: Collection<TopicPartition>) {
        releasePartitions(partitions)
        subscription.rebalanceListener?.onPartitionsLost(partitions)
    }

    private fun releasePartitions(partitions: Collection<TopicPartition>) {
        partitions.forEach(retryAt::remove)
        lag?.revoked(partitions)
        val activePartition = processing
        if (activePartition != null && activePartition in partitions) {
            revoked = true
            task?.cancel()
        }
    }

    override fun onPartitionsAssigned(partitions: Collection<TopicPartition>) {
        subscription.rebalanceListener?.onPartitionsAssigned(partitions)
        // Restore paused partitions after reassignment. Discard retries from the previous assignment.
        partitions.forEach(retryAt::remove)
        if (processing != null) {
            consumer.pause(consumer.assignment())
        } else {
            consumer.resume(partitions)
            consumer.pause(retryAt.keys)
        }
        if (partitions.isEmpty()) return
        lag?.assigned(partitions)
        val external = checkpointSubscription ?: return
        // Check the broker's offset range after the previous owner's last database commit.
        val checkpoints = runBlocking(lifetime) {
            external.nextOffsets(partitions, topicId)
        }
        val beginnings = consumer.beginningOffsets(partitions)
        val ends = consumer.endOffsets(partitions)
        val positions = partitions.associateWith { partition ->
            val first = beginnings.getValue(partition)
            val offset = checkpoints.getValue(partition) ?: first
            if (offset !in first..ends.getValue(partition)) {
                throw InvalidKafkaCheckpointException("Kafka checkpoint is outside the retained offset range: ${subscription.group} $partition ($offset)")
            }
            OffsetAndMetadata(offset)
        }
        for ((partition, position) in positions) {
            val offset = position.offset()
            consumer.seek(partition, offset)
            lag?.advanced(partition, offset)
        }
        if (external.commitOffsetsToKafka) consumer.commitSync(positions)
    }

    private suspend fun process(record: ConsumerRecord<ByteArray, ByteArray>) = coroutineScope {
        val partition = TopicPartition(record.topic(), record.partition())
        processing = partition
        revoked = false
        consumer.pause(consumer.assignment())
        val handler = async(Dispatchers.IO) {
            try {
                subscription.handle(record)
                null
            } catch (e: Throwable) { // An Error in the handler must not end the subscription.
                // A JVM failure says nothing about this record. KafkaConsumers stops the subscription.
                if (e is VirtualMachineError && e !is StackOverflowError) throw e
                currentCoroutineContext().ensureActive()
                e
            }
        }
        task = handler
        try {
            while (withTimeoutOrNull(100) { handler.join(); true } == null) {
                // Pause newly assigned partitions in the rebalance callback. Rewind any records already fetched.
                val fetched = consumer.poll(PollDuration.ZERO)
                for (p in fetched.partitions()) {
                    val first = fetched.records(p).firstOrNull() ?: continue
                    consumer.seek(p, first.offset())
                }
                lag?.sample(if (revoked) null else record)
            }
            if (revoked) return@coroutineScope
            val error = handler.await()
            if (error == null) {
                if (checkpointSubscription == null || checkpointSubscription.commitOffsetsToKafka) {
                    consumer.commitSync(mapOf(partition to OffsetAndMetadata(record.offset() + 1, record.leaderEpoch(), "")))
                }
                lag?.advanced(partition, record.offset() + 1)
                val age = record.timestamp().takeIf { it >= 0 }?.let { (System.currentTimeMillis() - it).coerceAtLeast(0) }
                observe { it.processed(subscription.group, subscription.topic, age) }
            } else {
                observe { it.failed(subscription.group, subscription.topic) }
                if (error is KafkaPartitionOwnershipException) throw error
                log.warn("Kafka handler failed for group {} at {}@{}. Retrying the record", subscription.group, partition, record.offset(), error)
                consumer.seek(partition, record.offset())
                if (retryBackoff.isPositive()) retryAt[partition] = clock.markNow() + retryBackoff
            }
        } finally {
            task = null
            processing = null
            consumer.resume(consumer.assignment() - retryAt.keys)
        }
    }

    private inline fun observe(update: (MessageObserver) -> Unit) {
        for (observer in observers) {
            try {
                update(observer)
            } catch (e: Exception) {
                log.warn("Could not record Kafka subscription metrics", e)
            }
        }
    }

    private companion object {
        val POLL: PollDuration = PollDuration.ofMillis(200)
        val log = LoggerFactory.getLogger(KafkaPollLoop::class.java)
    }
}
