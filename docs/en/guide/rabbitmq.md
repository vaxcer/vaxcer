---
description: Publish and consume AMQP 0-9-1 messages with RabbitMQ
---

# Messaging with RabbitMQ

Add `vaxcer-data-rabbitmq` to publish and consume messages on a RabbitMQ broker. Use `MessagePublisher`, `MessageSubscription`, and `Message` from `org.vaxcer.messaging`.

```kotlin
implementation("org.vaxcer:vaxcer-data-rabbitmq:1.5.0")
```

## Connect and declare broker resources

Set `vaxcer.messaging.rabbitmq.uri` in `config/application.toml` to enable the module. In this example, `orders` routes messages to `order-work`, and `orders-dead` routes failed messages to `order-failed`.

```toml
[vaxcer.messaging.rabbitmq]
uri = "amqp://localhost:5672"
declare = true

[[vaxcer.messaging.rabbitmq.exchanges]]
name = "orders"

[[vaxcer.messaging.rabbitmq.exchanges]]
name = "orders-dead"

[[vaxcer.messaging.rabbitmq.queues]]
name = "order-work"
dead-letter-exchange = "orders-dead"
dead-letter-routing-key = "failed"

[[vaxcer.messaging.rabbitmq.queues]]
name = "order-failed"

[[vaxcer.messaging.rabbitmq.bindings]]
exchange = "orders"
queue = "order-work"
routing-key = "created"

[[vaxcer.messaging.rabbitmq.bindings]]
exchange = "orders-dead"
queue = "order-failed"
routing-key = "failed"
```

The app opens a connection for consumers and topology at startup. With `declare = true`, it declares exchanges, queues, and bindings in that order each time it opens that connection. The publisher opens a separate connection on first use so publisher flow control cannot delay consumer acknowledgments. Startup fails if the broker is unreachable, a declaration fails, or the app cannot start a configured consumer. For broker-managed resources, keep `declare = false` and prepare the queues and routes before startup. You can configure dead-letter exchanges with [RabbitMQ policies](https://www.rabbitmq.com/docs/dlx). [RabbitMQ connection flow control](https://www.rabbitmq.com/docs/connections#flow-control)

Use `amqps://` for TLS. The client verifies the hostname and uses the JVM trust store. To provide the URI through the process environment, use `VAXCER_MESSAGING_RABBITMQ_URI`.

## Publish and consume a message

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.messaging.Message
import org.vaxcer.messaging.MessagePublisher
import org.vaxcer.messaging.MessageSubscription

@Component
class OrderEvents(private val publisher: MessagePublisher) {
    suspend fun created(orderId: String) {
        publisher.publish("orders/created", Message(orderId.encodeToByteArray()))
    }
}

@Component
class OrderListener(private val orders: Orders) : MessageSubscription {
    override val destination = "order-work"
    override val group = "fulfillment"

    override suspend fun handle(message: Message) {
        orders.fulfill(requireNotNull(message.payload).decodeToString())
    }
}
```

For `publish(destination, message)`, the first slash separates the exchange and routing key. A bare destination is a queue name on the default exchange. Use `RabbitMqPublisher.publish(exchange, routingKey, message)` to pass each name as a separate argument.

The module serializes publishes on its publisher channel and waits for a broker confirm for each persistent message. A negative confirm, a timeout, or an unroutable message fails the call. If the connection drops while the app is waiting for a confirm, the broker may already have accepted the message. A caller retry can create a duplicate. [RabbitMQ publisher confirms](https://www.rabbitmq.com/docs/confirms)

The body contains the payload bytes. The module uses AMQP table headers for message headers. It groups repeated values for one name in an AMQP array. Header order across different names can change. The module reserves `x-vaxcer-key` for the optional binary key and `x-vaxcer-null-payload` to distinguish a null body from an empty body.

For `MessageSubscription`, `destination` is the queue name and `group` is a metrics label. Consumers on the same queue share work across instances. To give another subscriber its own copy of each message, bind a separate queue to the exchange. Register one subscription per queue in each app.

If Kafka is enabled in the same app, RabbitMQ consumes only `BrokerMessageSubscription` Vaxels whose `broker` is `"rabbitmq"`. Unqualified subscriptions go to Kafka. Inject `RabbitMqPublisher` or `KafkaPublisher` to select the broker for publishing.

## Handle failures and observe the broker

Each subscription runs one handler at a time in a coroutine. RabbitMQ limits outstanding deliveries per subscription to `prefetch`. The consumer acknowledges a delivery after the handler succeeds. It keeps a failed delivery unacknowledged while retrying it in the same coroutine after `retry-backoff`. After `max-retries`, it rejects the delivery without requeueing. RabbitMQ routes it to the queue's dead-letter exchange if one is configured and drops it otherwise.

Retries count additional attempts for the current delivery. An app shutdown or a connection failure can cause RabbitMQ to redeliver an unacknowledged message and start a new set of attempts. Make handlers safe to run again. The module reconnects interrupted consumers. If the broker rejects a running subscription with an access or precondition error, the module stops the subscription and calls registered `SubscriptionStoppedObserver` instances. It does the same after a JVM failure such as `OutOfMemoryError` or `InternalError` in a handler. RabbitMQ then returns the unacknowledged message to the queue.

The `rabbitmq` readiness check verifies that all existing subscription sessions are active. For a publisher-only app, it reuses the connection opened at startup and reconnects only if that connection has closed. `vaxcer-metrics` records each handler attempt in `vaxcer_message_attempts_total` and reports `vaxcer_message_age_seconds` for successful deliveries that have a message timestamp. Labels use the subscription group and queue.

To propagate trace context in message headers, add [`vaxcer-tracing`](./tracing) or the OpenTelemetry Kotlin extension. If you only need RabbitMQ propagation, add the extension to `build.gradle.kts`.

```kotlin
runtimeOnly("io.opentelemetry:opentelemetry-extension-kotlin:1.68.0")
```

The publisher injects the current context. The subscription handler keeps the received context across coroutine suspensions and retries. The codec uses the application or global OpenTelemetry propagator and defaults to W3C Trace Context. Without the extension, the codec passes message headers through without injecting or extracting trace context.

## Configuration {#configuration}

All keys are under `vaxcer.messaging.rabbitmq`.

| Key | Default | Behavior |
| --- | --- | --- |
| `uri` | None | Enables the module. AMQP or AMQPS URI with a host |
| `declare` | `false` | Declares the configured topology when opening a connection |
| `exchanges` | Empty list | Each entry requires `name`. `type` can be `direct` (default), `topic`, or `fanout`. `durable` defaults to `true` |
| `queues` | Empty list | Each entry requires `name`. `durable` defaults to `true`. An optional `dead-letter-exchange` enables dead-lettering for the queue. An optional `dead-letter-routing-key` replaces the original routing key |
| `bindings` | Empty list | Each entry requires `exchange` and `queue`. `routing-key` defaults to an empty string |
| `prefetch` | `16` | Outstanding deliveries per subscription, from `1` to `65535` |
| `max-retries` | `3` | Additional handler attempts per delivery. Use `0` to reject after the first failure |
| `retry-backoff` | `1s` | Delay between handler attempts. Use a finite, nonnegative duration |
| `connection-timeout` | `5s` | Timeout for each TCP connect, AMQP handshake, or channel RPC. From `1ms` to `2147483647ms` |
| `confirm-timeout` | `5s` | Time to wait for the broker confirm after publishing. Use a finite duration of at least `1ms` |
