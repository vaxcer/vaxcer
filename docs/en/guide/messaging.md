---
description: Publish and consume messages with Kafka consumer groups and offsets
---

# Messaging with Kafka

To use the same messaging API with RabbitMQ, see the [RabbitMQ guide](./rabbitmq).

Add `vaxcer-data-kafka` to send and receive Kafka messages. The module includes the Kafka client and the common API from `vaxcer-core`. The `org.vaxcer.messaging` package defines the message format and the publishing and subscription interfaces. The metrics module uses this API to measure processing outcomes and lag.

```kotlin
implementation("org.vaxcer:vaxcer-data-kafka:1.5.0")
```

Libraries that only need the messaging interfaces can depend on `vaxcer-core`.

## Connect to a broker

To enable the Kafka module, set `bootstrap-servers` in the working directory’s `config/application.toml`. This example uses a local broker on port `9092`.

```toml
[vaxcer.data.kafka]
bootstrap-servers = ["localhost:9092"]
retry-backoff = "250ms"

[vaxcer.data.kafka.producer-properties]
"compression.type" = "lz4"
"linger.ms" = 10

[vaxcer.data.kafka.consumer-properties]
"auto.offset.reset" = "latest"
```

`vaxcer.data.kafka.bootstrap-servers` accepts a list of addresses or a comma-separated string. Put shared TLS and SASL settings under `vaxcer.data.kafka.client-properties`. If producers and consumers use different credentials, broker addresses, or client IDs, set the Kafka keys in their respective property maps. Role-specific values take precedence. Profile files only need to specify the entries they change.

### Producer acknowledgments and idempotence

The default producer uses `acks=all` and idempotent publishing. To wait only for the leader, set `acks = 1` in `producer-properties`. Kafka then disables idempotence by default. To set `"enable.idempotence" = true` explicitly, satisfy Kafka's idempotence requirements, including `acks=all`. [Kafka producer configuration](https://kafka.apache.org/44/configuration/producer-configs/)

### Subscription read positions

Ordinary subscriptions read committed transactions by default. Set `"isolation.level" = "read_uncommitted"` in `consumer-properties` to allow records from aborted transactions. `"auto.offset.reset" = "latest"` starts ordinary subscriptions at the end of the partition when they have no valid committed position. SQL projections always use `read_committed` and resume from database checkpoints.

Managed subscriptions use the group ID from the subscription object. They fetch one record at a time, process it, and commit its offset. The subscription manages `group.id`, `max.poll.records`, and `enable.auto.commit`.

## Read topic identity and offsets {#topic-state}

Inject `KafkaTopicInspector` to read the broker's topic ID and offset range for every partition. You can call it with no subscriptions or while another instance owns some partitions. The module creates one Admin client on first use, shares it with checkpoint subscriptions, and closes it at shutdown. It uses the consumer's broker and security settings. Grant the client `DESCRIBE` access to the topic.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.data.kafka.KafkaTopicInspector
import org.vaxcer.data.kafka.KafkaTopicState

@Component
class OrderTopic(private val topics: KafkaTopicInspector) {
    suspend fun state(): KafkaTopicState = topics.inspect("orders")
}
```

`state.topicId` changes when a topic is recreated under the same name. Each entry in `state.partitions` maps a partition number to its earliest retained offset (`startOffset`) and exclusive end (`endOffsetExclusive`). An empty range has equal offsets, which can be greater than zero. Gaps are possible. Subtracting the offsets does not give a reliable record count.

`inspect` defaults to `IsolationLevel.READ_COMMITTED`, even if ordinary subscriptions use another isolation level. Its exclusive end is the last stable offset. An open transaction can hold that offset below the high watermark. Pass `org.apache.kafka.common.IsolationLevel.READ_UNCOMMITTED` to read the high watermark. [Kafka offset semantics](https://kafka.apache.org/44/javadoc/org/apache/kafka/clients/consumer/KafkaConsumer.html)

The inspector checks the topic ID and partition set before and after reading offsets. If either changes, the call fails with `IllegalStateException`. A missing topic, denied access, or another broker error fails the entire call with the Kafka client error. The broker must supply a topic ID and valid ranges for all partitions. Retry a changed topic from the beginning and compare its ID with any saved ID. Appends and retention can advance offsets between requests, so these ranges do not describe one instant across the topic.

## Publish a message

`MessagePublisher.publish` returns after the broker acknowledges the record. The default publisher requires an acknowledgment and rejects `acks=0`. It also rejects `transactional.id`. To manage transactions directly, register your own `MessagePublisher` Vaxel.

The default partitioner sends messages with the same key to the same partition. Changing the partition count can move a key to another partition.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.messaging.Message
import org.vaxcer.messaging.MessagePublisher

@Component
class OrderEvents(private val publisher: MessagePublisher) {
    suspend fun created(orderId: String, json: String) {
        publisher.publish("orders", Message(payload = json.encodeToByteArray(), key = orderId.encodeToByteArray()))
    }
}
```

The message body is a byte array. Headers retain their order and can contain duplicate names. To publish a deletion marker (tombstone) for a key, supply that key and a null body.

Use `KafkaPublisher.send(ProducerRecord)` to choose a partition or retrieve the broker-assigned offset. Cancelling the call can leave a record that has already reached the broker in place.

To publish an event only after a SQL transaction commits, write it to the [Kafka outbox](./kafka-outbox) in that transaction. Pending events remain available after a restart.

## Subscribe

Register a `MessageSubscription` as a Vaxel. Instances in the same group divide a topic's partitions among themselves. Use another group name for a subscription that needs to read the entire topic independently.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.messaging.Message
import org.vaxcer.messaging.MessageSubscription

@Component
class OrderListener(private val orders: Orders) : MessageSubscription {
    override val destination = "orders"
    override val group = "order-fulfillment"

    override suspend fun handle(message: Message) {
        val payload = message.payload ?: return
        orders.apply(payload.decodeToString())
    }
}
```

In the default web mode, consumers start after the HTTP server binds to its port. In [worker mode](./application-modes), consumers start after container initialization without opening an HTTP port. The one-shot entry point, `runVaxcerContext`, does not start consumers.

Each subscription processes one record at a time and checks for group rebalances while its handler runs. An ordinary subscription commits the next offset after the handler returns successfully.

### Failures and retries

If the handler fails, the consumer pauses that partition for `vaxcer.data.kafka.retry-backoff` and reads the same record again. The default delay is one second. Other partitions can process and commit records during the delay. The affected partition advances only after its handler succeeds.

If the partition is revoked during a retry, its new owner resumes at the stored position. The same record can be processed again if the process stops or a rebalance occurs just after processing. Use a deduplication key for external operations such as payments.

The consumer reconnects after a network failure, a topic metadata timeout, or a rebalance during a commit. If Kafka rejects the topic name for a running subscription (`InvalidTopicException`), the consumer stops that subscription and logs the error. Authentication or authorization errors, unrecoverable offsets, and unsupported broker versions also stop the subscription. So does a JVM failure such as `OutOfMemoryError` or `InternalError` in a handler. Its record is not committed. Correct the cause and restart the application.

When a rebalance revokes a partition with an active handler, the consumer cancels the handler. At shutdown, it waits up to `shutdown-timeout` for the active handler to finish, then requests cancellation and waits for cleanup. Long-running handlers must respond to coroutine cancellation.

### Observe a stopped subscription {#subscription-stopped}

Register an `org.vaxcer.messaging.SubscriptionStoppedObserver` Vaxel to receive `stopped(group, destination, cause)` once when a running Kafka subscription stops retrying. The callback includes failures before the first record. Use it to alert an operator or update your application's readiness. Normal shutdown and temporary reconnects do not trigger this callback. Other subscriptions continue running.

### Record metadata and subscription lag

`KafkaSubscription` passes a Kafka `ConsumerRecord` containing the topic, partition, offset, and timestamp. To store read model changes and the read position in one SQL transaction, see [Update a SQL read model from Kafka](./kafka-projection).

Register a `MessageObserver` Vaxel to observe processing results. Register a `SubscriptionLagObserver` to receive lag measurements per partition about every ten seconds. Lag is the readable end offset minus the offset immediately after the last processed record. Offsets can have gaps. The observer receives `null` when the partition is revoked.

### Partition assignment and external checkpoints {#partition-lifecycle}

Set `KafkaSubscription.rebalanceListener` to a Kafka `ConsumerRebalanceListener` to handle assignment, revocation, and partition loss for each subscription. The assignment callback runs before the consumer reads checkpoints. On revocation or loss, the consumer requests cancellation of any active handler for that partition before invoking the callback. Keep callbacks short because they run on the poll thread.

Implement `KafkaCheckpointSubscription` to manage your own checkpoint store. `nextOffset(partition)` returns the next offset to read and can return `null` on first assignment. A `null` result starts the subscription at the earliest retained offset. `handle` must save the data changes and the next offset before returning.

If your store detects a checkpoint from a previous topic with the same name, throw `InvalidKafkaCheckpointException` from `nextOffset`. The consumer stops that subscription before committing a starting position. Repair the checkpoint and restart the application. For a temporary store failure, propagate the original exception so the consumer can retry.

To use Kafka group lag monitoring as well, set `commitOffsetsToKafka = true` on the subscription. On assignment, the consumer validates all starting positions and commits them to Kafka in one call. After that, each successful handler call commits the next offset. Restarts still read the position from the external store.
