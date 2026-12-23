package org.vaxcer.data.kafka

import org.vaxcer.core.ApplicationWorker
import org.vaxcer.messaging.MessageObserver
import org.vaxcer.messaging.SubscriptionLagObserver
import org.vaxcer.messaging.SubscriptionStoppedObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.kafka.clients.consumer.CloseOptions
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.InvalidOffsetException
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.common.Uuid
import org.apache.kafka.common.config.ConfigException
import org.apache.kafka.common.errors.AuthenticationException
import org.apache.kafka.common.errors.AuthorizationException
import org.apache.kafka.common.errors.FencedInstanceIdException
import org.apache.kafka.common.errors.InvalidTopicException
import org.apache.kafka.common.errors.UnsupportedVersionException
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.toJavaDuration

internal class KafkaConsumers(
    private val properties: KafkaProperties,
    private val subscriptions: List<KafkaSubscription>,
    private val observers: List<MessageObserver>,
    private val lagObservers: List<SubscriptionLagObserver>,
    private val stoppedObservers: List<SubscriptionStoppedObserver>,
    private val topicId: suspend (String) -> Uuid,
    private val createConsumer: (KafkaSubscription) -> Consumer<ByteArray, ByteArray> = { sub ->
        KafkaConsumer(properties.consumerSettings(sub), ByteArrayDeserializer(), ByteArrayDeserializer())
    },
) : ApplicationWorker {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableListOf<Job>()
    private val clients = ConcurrentHashMap.newKeySet<Consumer<ByteArray, ByteArray>>()
    @Volatile private var stopping = false

    init {
        val groups = mutableSetOf<Pair<String, String>>()
        for (sub in subscriptions) {
            require(sub.topic.isNotBlank() && sub.group.isNotBlank()) { "A Kafka subscription requires a topic and a consumer group" }
            require(groups.add(sub.topic to sub.group)) { "Duplicate Kafka subscription: ${sub.topic} (${sub.group})" }
        }
    }

    override fun start() {
        for (sub in subscriptions) {
            // Report invalid client settings during application startup.
            val first = consumer(sub)
            jobs += scope.launch {
                var next: Consumer<ByteArray, ByteArray>? = first
                do {
                    try {
                        val client = next ?: consumer(sub)
                        next = null
                        AutoCloseable { close(client) }.use {
                            val lag = if (lagObservers.isEmpty()) null else KafkaLag(client, sub, lagObservers)
                            KafkaPollLoop(client, sub, observers, lag, properties.retryBackoff, topicId = { topicId(sub.topic) })
                                .run { stopping }
                        }
                    } catch (e: Throwable) {
                        currentCoroutineContext().ensureActive()
                        if (stopping) break
                        val cause = fatalConsumerError(e)
                        if (cause != null) {
                            log.error("Stopping Kafka subscription for topic {} and group {}", sub.topic, sub.group, e)
                            for (observer in stoppedObservers) {
                                try {
                                    observer.stopped(sub.group, sub.topic, cause)
                                } catch (failure: Exception) {
                                    log.warn("Could not report the stopped Kafka subscription for topic {} and group {}", sub.topic, sub.group, failure)
                                }
                            }
                            break
                        }
                        log.error("Reconnecting Kafka subscription for topic {} and group {}", sub.topic, sub.group, e)
                        delay(1000)
                    }
                } while (!stopping)
            }
        }
    }

    private fun consumer(sub: KafkaSubscription): Consumer<ByteArray, ByteArray> = createConsumer(sub).also(clients::add)

    private fun close(client: Consumer<ByteArray, ByteArray>) {
        try {
            client.close(CloseOptions.timeout(properties.shutdownTimeout.toJavaDuration()))
        } finally {
            clients.remove(client)
        }
    }

    override fun beginShutdown() {
        stopping = true
    }

    override fun stop() {
        beginShutdown()
        runBlocking {
            if (withTimeoutOrNull(properties.shutdownTimeout) { jobs.joinAll(); true } == null) {
                scope.cancel(CancellationException("Timed out waiting for Kafka shutdown"))
                clients.forEach { it.wakeup() }
                jobs.joinAll()
            }
        }
        scope.cancel()
        clients.forEach(::close)
    }

    private companion object {
        val log = LoggerFactory.getLogger(KafkaConsumers::class.java)
    }
}

internal fun fatalConsumerError(failure: Throwable): Throwable? =
    generateSequence(failure) { it.cause }.firstOrNull {
        it is InvalidKafkaCheckpointException || it is InvalidOffsetException || it is ConfigException ||
            it is InvalidTopicException || it is AuthenticationException || it is AuthorizationException ||
            it is FencedInstanceIdException || it is UnsupportedVersionException || it is VirtualMachineError
    }
