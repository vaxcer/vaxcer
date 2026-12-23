package org.vaxcer.data.rabbitmq

import com.rabbitmq.client.AMQP
import org.vaxcer.messaging.MessageObserver
import org.vaxcer.messaging.MessageSubscription
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

internal class RabbitMqDeliveryHandler(
    private val settings: RabbitMqProperties,
    private val subscription: MessageSubscription,
    private val codec: RabbitMqMessageCodec,
    private val observers: List<MessageObserver>,
) {
    suspend fun process(properties: AMQP.BasicProperties, body: ByteArray, acknowledge: () -> Unit, reject: () -> Unit) {
        val message = codec.decode(properties, body)
        val context = codec.context(properties)
        var retriesLeft = settings.maxRetries
        while (true) {
            currentCoroutineContext().ensureActive()
            val failure = try {
                withContext(context) { subscription.handle(message) }
                null
            } catch (failure: Throwable) { // An Error in the handler must not end the subscription.
                // A JVM failure says nothing about this message. Leave it unacknowledged for redelivery.
                if (failure is VirtualMachineError && failure !is StackOverflowError) throw failure
                currentCoroutineContext().ensureActive()
                failure
            }
            currentCoroutineContext().ensureActive()
            if (failure == null) {
                acknowledge()
                val age = properties.timestamp?.let { (System.currentTimeMillis() - it.time).coerceAtLeast(0) }
                observe { it.processed(subscription.group, subscription.destination, age) }
                return
            }
            observe { it.failed(subscription.group, subscription.destination) }
            log.warn("RabbitMQ handler failed for queue {} ({} retries left)", subscription.destination, retriesLeft, failure)
            if (retriesLeft == 0) {
                reject()
                return
            }
            retriesLeft--
            delay(settings.retryBackoff)
        }
    }

    private inline fun observe(update: (MessageObserver) -> Unit) {
        for (observer in observers) {
            try {
                update(observer)
            } catch (failure: Exception) {
                log.warn("Could not record RabbitMQ subscription metrics", failure)
            }
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(RabbitMqDeliveryHandler::class.java)
    }
}
