package org.vaxcer.data.rabbitmq

import com.rabbitmq.client.AMQP
import com.rabbitmq.client.CancelCallback
import com.rabbitmq.client.DeliverCallback
import com.rabbitmq.client.Delivery
import com.rabbitmq.client.ShutdownSignalException
import org.vaxcer.core.ApplicationWorker
import org.vaxcer.core.health.Health
import org.vaxcer.core.health.HealthIndicator
import org.vaxcer.messaging.MessageObserver
import org.vaxcer.messaging.MessageSubscription
import org.vaxcer.messaging.SubscriptionStoppedObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import com.rabbitmq.client.Channel as AmqpChannel
import kotlinx.coroutines.channels.Channel as Inbox

internal class RabbitMqConsumers(
    private val broker: RabbitMqBroker,
    private val properties: RabbitMqProperties,
    private val subscriptions: List<MessageSubscription>,
    private val codec: RabbitMqMessageCodec,
    private val observers: List<MessageObserver>,
    private val stoppedObservers: List<SubscriptionStoppedObserver>,
) : ApplicationWorker {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions = ConcurrentHashMap<String, ConsumerSession>()

    init {
        val queues = mutableSetOf<String>()
        for (subscription in subscriptions) {
            require(subscription.destination.isNotBlank() && subscription.group.isNotBlank()) { "A RabbitMQ subscription requires a queue and a group" }
            require(queues.add(subscription.destination)) { "Duplicate RabbitMQ subscription for queue '${subscription.destination}'" }
        }
    }

    override fun start() {
        broker.connect()
        for (subscription in subscriptions) {
            val queue = subscription.destination
            val first = open(queue)
            scope.launch {
                val handler = RabbitMqDeliveryHandler(properties, subscription, codec, observers)
                var initial: ConsumerSession? = first
                while (true) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val session = initial ?: open(queue)
                        initial = null
                        try {
                            session.consume(handler)
                        } finally {
                            sessions.remove(queue, session)
                            session.close()
                        }
                    } catch (failure: Throwable) {
                        currentCoroutineContext().ensureActive()
                        if (failure is VirtualMachineError || permanentChannelFailure(failure)) {
                            log.error("Stopping RabbitMQ subscription for queue {}", queue, failure)
                            for (observer in stoppedObservers) {
                                try {
                                    observer.stopped(subscription.group, queue, failure)
                                } catch (error: Exception) {
                                    log.warn("Could not report the stopped RabbitMQ subscription for queue {}", queue, error)
                                }
                            }
                            break
                        }
                        log.warn("Reconnecting RabbitMQ subscription for queue {}", queue, failure)
                        delay(1000)
                    }
                }
            }
        }
    }

    private fun open(queue: String): ConsumerSession = ConsumerSession(broker.channel(), queue, properties.prefetch).also {
        sessions[queue] = it
    }

    fun connected(): Boolean = if (subscriptions.isEmpty()) {
        // No subscription worker is available to restore the startup connection.
        broker.connect().isOpen
    } else {
        subscriptions.all { sessions[it.destination]?.isOpen == true }
    }

    override fun beginShutdown() {
        scope.cancel()
    }

    override fun stop() {
        beginShutdown()
        runBlocking { withTimeoutOrNull(properties.connectionTimeout) { scope.coroutineContext.job.join() } }
        sessions.values.forEach(ConsumerSession::close)
        sessions.clear()
    }

    private companion object {
        val log = LoggerFactory.getLogger(RabbitMqConsumers::class.java)

        fun permanentChannelFailure(failure: Throwable): Boolean = generateSequence(failure) { it.cause }
            .filterIsInstance<ShutdownSignalException>().any { signal ->
                // Retry missing or temporarily locked queues.
                (signal.reason as? AMQP.Channel.Close)?.replyCode in setOf(403, 406)
            }
    }
}

internal class ConsumerSession(private val channel: AmqpChannel, queue: String, prefetch: Int) : AutoCloseable {
    private val deliveries = Inbox<Delivery>(prefetch)
    private val stopped = CompletableDeferred<Throwable>()
    private val closed = AtomicBoolean()

    init {
        try {
            channel.addShutdownListener { stopped.complete(it) }
            channel.basicQos(prefetch)
            channel.basicConsume(queue, false, DeliverCallback { _, delivery ->
                val result = deliveries.trySend(delivery)
                if (result.isFailure && !result.isClosed) stopped.complete(IOException("RabbitMQ exceeded the subscription prefetch limit"))
            }, CancelCallback { stopped.complete(IOException("RabbitMQ canceled the consumer for queue '$queue'")) })
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    val isOpen: Boolean get() = channel.isOpen && !stopped.isCompleted && !closed.get()

    suspend fun consume(handler: RabbitMqDeliveryHandler): Nothing = coroutineScope {
        launch {
            for (delivery in deliveries) {
                if (!isOpen) break
                val tag = delivery.envelope.deliveryTag
                handler.process(delivery.properties, delivery.body,
                    acknowledge = { settle(tag, accepted = true) }, reject = { settle(tag, accepted = false) })
            }
        }
        throw stopped.await()
    }

    private fun settle(tag: Long, accepted: Boolean) {
        // A broker cancellation can stop the session while its channel is still open.
        if (!isOpen) throw CancellationException("RabbitMQ consumer session stopped")
        if (accepted) channel.basicAck(tag, false) else channel.basicReject(tag, false)
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            deliveries.cancel()
            try {
                channel.abort()
            } catch (failure: Exception) {
                log.debug("Could not close the RabbitMQ consumer channel", failure)
            }
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(ConsumerSession::class.java)
    }
}

internal class RabbitMqHealthIndicator(private val consumers: RabbitMqConsumers) : HealthIndicator {
    override val name: String = "rabbitmq"

    override suspend fun check(): Health = withContext(Dispatchers.IO) {
        try {
            if (consumers.connected()) Health.up() else Health.down()
        } catch (_: Exception) {
            Health.down()
        }
    }
}
