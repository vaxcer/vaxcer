package org.vaxcer.data.kafka

import org.vaxcer.messaging.SubscriptionStoppedObserver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.kafka.clients.consumer.CloseOptions
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.MockConsumer
import org.apache.kafka.common.KafkaException
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.AuthenticationException
import org.apache.kafka.common.errors.InvalidTopicException
import org.apache.kafka.common.errors.TimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class KafkaConsumersTest {
    @Test
    fun `an invalid topic or a JVM failure stops retries while a metadata timeout allows a retry`() {
        val invalidTopic = InvalidTopicException(setOf("order events"))
        assertSame(invalidTopic, fatalConsumerError(KafkaException(invalidTopic)))
        val jvmFailure = InternalError("JVM failure")
        assertSame(jvmFailure, fatalConsumerError(jvmFailure))
        assertNull(fatalConsumerError(TimeoutException("Metadata request timed out")))
    }

    @Test
    fun `when a subscription stops retrying before its first record then only its terminal cause is reported`() = runBlocking {
        val fatal = AuthenticationException("credentials rejected")
        val pollFailure = KafkaException(fatal)
        val closeFailure = TimeoutException("close timed out")
        val attempts = AtomicInteger()
        val stopped = CompletableDeferred<Unit>()
        val processed = CompletableDeferred<Unit>()
        val events = CopyOnWriteArrayList<Triple<String, String, Throwable>>()
        fun subscription(name: String) = object : KafkaSubscription {
            override val topic = name
            override val group = "group-$name"
            override suspend fun handle(record: ConsumerRecord<ByteArray, ByteArray>) {
                stopped.await()
                processed.complete(Unit)
            }
        }
        val failed = subscription("failed")
        val healthy = subscription("healthy")
        val workers = KafkaConsumers(
            KafkaProperties(listOf("localhost:9092")), listOf(failed, healthy), emptyList(), emptyList(),
            listOf(
                SubscriptionStoppedObserver { _, _, _ -> error("observer failed") },
                SubscriptionStoppedObserver { group, topic, cause ->
                    events.add(Triple(group, topic, cause))
                    stopped.complete(Unit)
                },
            ),
            topicId = { error("No checkpoint subscription") },
        ) { sub ->
            object : MockConsumer<ByteArray, ByteArray>("earliest") {
                override fun close(options: CloseOptions) {
                    super.close(options)
                    if (sub === failed && attempts.get() == 2) throw closeFailure
                }
            }.apply {
                if (sub === failed) {
                    setPollException(if (attempts.incrementAndGet() == 1) TimeoutException("retry") else pollFailure)
                } else {
                    val partition = TopicPartition(sub.topic, 0)
                    updateBeginningOffsets(mapOf(partition to 0L))
                    schedulePollTask {
                        rebalance(listOf(partition))
                        addRecord(ConsumerRecord(sub.topic, 0, 0, byteArrayOf(), byteArrayOf()))
                    }
                }
            }
        }
        try {
            workers.start()
            withTimeout(5000) { processed.await() }
        } finally {
            workers.stop()
        }
        assertEquals(2, attempts.get())
        assertEquals(listOf(closeFailure), pollFailure.suppressed.toList())
        assertEquals(listOf(Triple(failed.group, failed.topic, fatal)), events.toList())
    }
}
