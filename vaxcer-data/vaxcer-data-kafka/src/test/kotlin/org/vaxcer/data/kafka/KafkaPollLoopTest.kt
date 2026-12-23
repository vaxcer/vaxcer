package org.vaxcer.data.kafka

import org.vaxcer.messaging.MessageObserver
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.MockConsumer
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.Uuid
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class KafkaPollLoopTest {
    private val partition = TopicPartition("orders", 0)
    private val consumer = MockConsumer<ByteArray, ByteArray>("earliest").apply { setMaxPollRecords(1) }

    @Test
    fun `when record handling fails then the next offset is committed only after a successful retry`() = runBlocking {
        val done = AtomicBoolean()
        val offsets = mutableListOf<Long>()
        val sub = subscription { record ->
            offsets += record.offset()
            if (offsets.size == 1) error("handler failed")
            done.set(true)
        }
        val observer = object : MessageObserver {
            override fun failed(group: String, destination: String) {
                consumer.schedulePollTask {
                    assertNull(consumer.committed(setOf(partition))[partition])
                    assertEquals(8L, consumer.position(partition))
                    consumer.addRecord(record(8))
                }
            }

            override fun processed(group: String, destination: String, recordAgeMillis: Long?) = Unit
        }
        assignRecord(8)
        withTimeout(5000) { KafkaPollLoop(consumer, sub, listOf(observer), retryBackoff = Duration.ZERO).run(done::get) }
        assertEquals(listOf(8L, 8L), offsets)
        assertEquals(9L, consumer.committed(setOf(partition)).getValue(partition).offset())
    }

    @Test
    fun `when the handler throws an Error then the record is retried`() = runBlocking {
        val done = AtomicBoolean()
        val offsets = mutableListOf<Long>()
        val sub = subscription { record ->
            offsets += record.offset()
            if (offsets.size == 1) throw NoClassDefFoundError("Missing")
            done.set(true)
        }
        val observer = afterFailure { consumer.schedulePollTask { consumer.addRecord(record(8)) } }
        assignRecord(8)
        withTimeout(5000) { KafkaPollLoop(consumer, sub, listOf(observer), retryBackoff = Duration.ZERO).run(done::get) }
        assertEquals(listOf(8L, 8L), offsets)
    }

    @Test
    fun `when the handler hits a JVM failure then the loop ends without a commit`() = runBlocking {
        val sub = subscription { throw InternalError("JVM failure") }
        val observer = afterFailure { error("A JVM failure is not a failed attempt") }
        assignRecord(8)
        assertFailsWith<InternalError> { withTimeout(5000) { KafkaPollLoop(consumer, sub, listOf(observer)).run { false } } }
        assertNull(consumer.committed(setOf(partition))[partition])
    }

    @Test
    fun `when one partition waits for retry then other partitions can process and commit`() = runBlocking {
        val other = TopicPartition(partition.topic(), 1)
        val clock = TestTimeSource()
        val done = AtomicBoolean()
        val order = mutableListOf<Int>()
        val sub = subscription { record ->
            order += record.partition()
            if (order.size == 1) error("retry")
            if (record.partition() == other.partition()) {
                clock += 5.seconds
            } else {
                done.set(true)
            }
        }
        val observer = afterFailure {
            consumer.schedulePollTask {
                assertEquals(setOf(partition), consumer.paused())
                assertNull(consumer.committed(setOf(partition))[partition])
                consumer.addRecord(record(8))
                consumer.addRecord(record(12, other))
            }
        }
        consumer.updateBeginningOffsets(mapOf(partition to 8L, other to 12L))
        consumer.schedulePollTask {
            consumer.rebalance(listOf(partition, other))
            consumer.addRecord(record(8))
        }
        val loop = KafkaPollLoop(consumer, sub, listOf(observer), retryBackoff = 5.seconds, clock = clock)
        withTimeout(5000) { loop.run(done::get) }
        assertEquals(listOf(0, 1, 0), order)
        val committed = consumer.committed(setOf(partition, other))
        assertEquals(9L, committed.getValue(partition).offset())
        assertEquals(13L, committed.getValue(other).offset())
    }

    @Test
    fun `when a waiting partition is reassigned then its old retry delay is cleared`() = runBlocking {
        val done = AtomicBoolean()
        val offsets = mutableListOf<Long>()
        val sub = subscription { record ->
            offsets += record.offset()
            if (offsets.size == 1) error("retry")
            done.set(true)
        }
        val observer = afterFailure {
            consumer.schedulePollTask {
                assertEquals(setOf(partition), consumer.paused())
                consumer.losePartitions(listOf(partition))
                consumer.rebalance(listOf(partition))
                assertEquals(emptySet(), consumer.paused())
                consumer.addRecord(record(8))
            }
        }
        assignRecord(8)
        val loop = KafkaPollLoop(consumer, sub, listOf(observer), retryBackoff = 5.seconds, clock = TestTimeSource())
        withTimeout(5000) { loop.run(done::get) }
        assertEquals(listOf(8L, 8L), offsets)
        assertEquals(9L, consumer.committed(setOf(partition)).getValue(partition).offset())
    }

    @Test
    fun `when a partition is revoked during processing then the handler is cancelled without a commit`() = runBlocking {
        val done = AtomicBoolean()
        val sub = subscription {
            consumer.schedulePollTask {
                consumer.rebalance(emptyList())
                done.set(true)
            }
            awaitCancellation()
        }
        assignRecord(8)
        withTimeout(5000) { KafkaPollLoop(consumer, sub, emptyList()).run(done::get) }
        assertNull(consumer.committed(setOf(partition))[partition])
    }

    @Test
    fun `when external checkpoint ownership changes then the consumer session ends`() = runBlocking {
        assignRecord(8)
        val sub = subscription { throw KafkaPartitionOwnershipException("another consumer owns the partition") }
        val failure = assertFailsWith<KafkaPartitionOwnershipException> {
            withTimeout(5000) { KafkaPollLoop(consumer, sub, emptyList()).run { false } }
        }
        assertNull(fatalConsumerError(failure))
        assertNull(consumer.committed(setOf(partition))[partition])
    }

    @Test
    fun `when offsets are stored externally then Kafka receives no offset commit`() = runBlocking {
        val done = AtomicBoolean()
        val listener = subscription { done.set(true) }
        val sub = object : KafkaCheckpointSubscription, KafkaSubscription by listener {
            override suspend fun nextOffset(partition: TopicPartition): Long = 8
        }
        consumer.updateEndOffsets(mapOf(partition to 9L))
        assignRecord(8)
        withTimeout(5000) { KafkaPollLoop(consumer, sub, emptyList()).run(done::get) }
        assertNull(consumer.committed(setOf(partition))[partition])
    }

    @Test
    fun `when checkpoint mirroring is enabled then the restored offset advances only after successful processing`() = runBlocking {
        val done = AtomicBoolean()
        var attempts = 0
        val listener = subscription { record ->
            assertEquals(8L, record.offset())
            if (++attempts == 1) error("retry")
            done.set(true)
        }
        val sub = object : KafkaCheckpointSubscription, KafkaSubscription by listener {
            override val commitOffsetsToKafka = true
            override suspend fun nextOffset(partition: TopicPartition): Long = 8
        }
        consumer.updateBeginningOffsets(mapOf(partition to 5L))
        consumer.updateEndOffsets(mapOf(partition to 12L))
        consumer.schedulePollTask {
            consumer.rebalance(listOf(partition))
            assertEquals(8L, consumer.committed(setOf(partition)).getValue(partition).offset())
            consumer.addRecord(record(8))
        }
        val observer = afterFailure {
            assertEquals(8L, consumer.committed(setOf(partition)).getValue(partition).offset())
            consumer.schedulePollTask { consumer.addRecord(record(8)) }
        }
        val loop = KafkaPollLoop(consumer, sub, listOf(observer), retryBackoff = Duration.ZERO)
        withTimeout(5000) { loop.run(done::get) }
        assertEquals(9L, consumer.committed(setOf(partition)).getValue(partition).offset())
    }

    @Test
    fun `when any checkpoint is invalid then every broker offset stays unchanged`() {
        val other = TopicPartition(partition.topic(), 1)
        val listener = subscription {}
        val sub = object : KafkaCheckpointSubscription, KafkaSubscription by listener {
            override val commitOffsetsToKafka = true
            override suspend fun nextOffset(partition: TopicPartition) = if (partition == other) 11L else 8L
        }
        val partitions = listOf(partition, other)
        consumer.assign(partitions)
        consumer.updateBeginningOffsets(partitions.associateWith { 5L })
        consumer.updateEndOffsets(partitions.associateWith { 10L })
        val previous = partitions.associateWith { OffsetAndMetadata(6L) }
        consumer.commitSync(previous)
        assertFailsWith<InvalidKafkaCheckpointException> {
            KafkaPollLoop(consumer, sub, emptyList()).onPartitionsAssigned(partitions)
        }
        assertEquals(previous, consumer.committed(partitions.toSet()))
    }

    @Test
    fun `when a subscription rejects its stored checkpoint then recovery is fatal and leaves the offset unchanged`() {
        val listener = subscription {}
        val sub = object : KafkaCheckpointSubscription, KafkaSubscription by listener {
            override val commitOffsetsToKafka = true
            override suspend fun nextOffset(partition: TopicPartition): Long? =
                throw InvalidKafkaCheckpointException("The stored topic ID has changed")
        }
        consumer.assign(listOf(partition))
        val previous = mapOf(partition to OffsetAndMetadata(6L))
        consumer.commitSync(previous)
        val failure = assertFailsWith<InvalidKafkaCheckpointException> {
            KafkaPollLoop(consumer, sub, emptyList()).onPartitionsAssigned(listOf(partition))
        }
        assertSame(failure, fatalConsumerError(IllegalStateException("Rebalance callback failed", failure)))
        assertNull(fatalConsumerError(IllegalStateException("Checkpoint store unavailable")))
        assertEquals(previous, consumer.committed(setOf(partition)))
    }

    @Test
    fun `when the broker topic ID changes between assignments then an overlapping offset is not restored or mirrored`() {
        val stored = Uuid.randomUuid()
        var current = stored
        val listener = subscription {}
        val sub = object : KafkaCheckpointSubscription, KafkaSubscription by listener {
            override val commitOffsetsToKafka = true
            override suspend fun nextOffset(partition: TopicPartition): Long = error("Topic ID required")
            override suspend fun nextOffsets(partitions: Collection<TopicPartition>, topicId: suspend () -> Uuid): Map<TopicPartition, Long?> {
                if (topicId() != stored) throw InvalidKafkaCheckpointException("Topic ID mismatch")
                return partitions.associateWith { 10L }
            }
        }
        val partitions = listOf(partition)
        consumer.assign(partitions)
        consumer.updateBeginningOffsets(mapOf(partition to 0L))
        consumer.updateEndOffsets(mapOf(partition to 20L))
        val loop = KafkaPollLoop(consumer, sub, emptyList(), topicId = { current })
        loop.onPartitionsAssigned(partitions)
        assertEquals(10L, consumer.position(partition))

        current = Uuid.randomUuid()
        consumer.seek(partition, 0L)
        val previous = mapOf(partition to OffsetAndMetadata(0L))
        consumer.commitSync(previous)
        assertFailsWith<InvalidKafkaCheckpointException> { loop.onPartitionsAssigned(partitions) }
        assertEquals(0L, consumer.position(partition))
        assertEquals(previous, consumer.committed(partitions.toSet()))
    }

    @Test
    fun `when a rebalance occurs then the subscription receives assignment before recovery and distinct loss notifications`() {
        val events = mutableListOf<String>()
        val listener = object : ConsumerRebalanceListener {
            override fun onPartitionsAssigned(partitions: Collection<TopicPartition>) { events += "assigned $partitions" }
            override fun onPartitionsRevoked(partitions: Collection<TopicPartition>) { events += "revoked $partitions" }
            override fun onPartitionsLost(partitions: Collection<TopicPartition>) { events += "lost $partitions" }
        }
        val sub = object : KafkaCheckpointSubscription {
            override val topic = partition.topic()
            override val group = "orders-worker"
            override val rebalanceListener = listener
            override suspend fun nextOffset(partition: TopicPartition): Long? {
                events += "restore $partition"
                return null
            }

            override suspend fun handle(record: ConsumerRecord<ByteArray, ByteArray>) = Unit
        }
        val partitions = listOf(partition)
        consumer.assign(partitions)
        consumer.updateBeginningOffsets(mapOf(partition to 0L))
        consumer.updateEndOffsets(mapOf(partition to 0L))
        val loop = KafkaPollLoop(consumer, sub, emptyList())
        loop.onPartitionsAssigned(partitions)
        loop.onPartitionsRevoked(partitions)
        loop.onPartitionsAssigned(partitions)
        loop.onPartitionsLost(partitions)
        loop.onPartitionsAssigned(emptyList())
        assertEquals(
            listOf(
                "assigned $partitions", "restore $partition", "revoked $partitions",
                "assigned $partitions", "restore $partition", "lost $partitions", "assigned []",
            ),
            events,
        )
    }

    @Test
    fun `when an external checkpoint is restored then the offset must fall within the retained range`() {
        var checkpoint: Long? = null
        val listener = subscription {}
        val sub = object : KafkaCheckpointSubscription, KafkaSubscription by listener {
            override suspend fun nextOffset(partition: TopicPartition) = checkpoint
        }
        consumer.assign(listOf(partition))
        consumer.updateBeginningOffsets(mapOf(partition to 5L))
        consumer.updateEndOffsets(mapOf(partition to 10L))
        val loop = KafkaPollLoop(consumer, sub, emptyList())
        loop.onPartitionsAssigned(listOf(partition))
        assertEquals(5L, consumer.position(partition))
        checkpoint = 8L
        loop.onPartitionsAssigned(listOf(partition))
        assertEquals(8L, consumer.position(partition))
        checkpoint = 4L
        assertFailsWith<IllegalStateException> { loop.onPartitionsAssigned(listOf(partition)) }
    }

    private fun afterFailure(action: () -> Unit) = object : MessageObserver {
        override fun failed(group: String, destination: String) = action()
        override fun processed(group: String, destination: String, recordAgeMillis: Long?) = Unit
    }

    private fun subscription(handleRecord: suspend (ConsumerRecord<ByteArray, ByteArray>) -> Unit): KafkaSubscription =
        object : KafkaSubscription {
            override val topic = partition.topic()
            override val group = "orders-worker"
            override suspend fun handle(record: ConsumerRecord<ByteArray, ByteArray>) = handleRecord(record)
        }

    private fun assignRecord(offset: Long) {
        consumer.updateBeginningOffsets(mapOf(partition to offset))
        consumer.schedulePollTask {
            consumer.rebalance(listOf(partition))
            consumer.addRecord(record(offset))
        }
    }

    private fun record(offset: Long, target: TopicPartition = partition) = ConsumerRecord(target.topic(), target.partition(), offset, byteArrayOf(), byteArrayOf(1))
}
