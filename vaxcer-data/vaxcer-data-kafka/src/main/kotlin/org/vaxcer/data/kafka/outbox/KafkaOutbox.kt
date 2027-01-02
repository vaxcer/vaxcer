package org.vaxcer.data.kafka.outbox

import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.Dialect
import org.vaxcer.data.TransactionIsolation
import org.vaxcer.messaging.Message
import org.vaxcer.messaging.MessageHeader
import org.vaxcer.messaging.MessagePublisher
import java.util.UUID

/** Stores Kafka events in the caller's SQL transaction and relays committed rows to a publisher. */
public class KafkaOutbox(private val database: DatabaseClient) {
    init {
        require(database.dialect != Dialect.SQLSERVER && database.dialect != Dialect.ORACLE) { "KafkaOutbox does not support ${database.dialect}" }
    }

    // H2 rejects LIMIT in some compatibility modes. MySQL has no FETCH FIRST.
    private val firstRow = if (database.dialect == Dialect.H2) "FETCH FIRST 1 ROW ONLY" else "LIMIT 1"

    /**
     * Inserts an event into vaxcer_kafka_outbox. The business write must use the same database transaction.
     * [eventId] is sent in the [EVENT_ID_HEADER] header on every delivery. A null payload is a Kafka tombstone.
     */
    public suspend fun enqueue(
        topic: String,
        payload: ByteArray?,
        key: ByteArray? = null,
        eventId: UUID = UUID.randomUUID(),
    ): UUID {
        require(TOPIC.matches(topic) && topic != "." && topic != "..") { "Invalid Kafka topic: $topic" }
        check(database.isInTransaction()) { "Enqueue an outbox event inside a transaction on this database" }
        val inserted = database.sql("""
            INSERT INTO vaxcer_kafka_outbox (event_id, topic, message_key, payload)
            VALUES (:id, :topic, :key, :payload)
        """.trimIndent())
            .bind("id", eventId.toString())
            .bind("topic", topic)
            .bindNullable("key", key)
            .bindNullable("payload", payload)
            .execute()
        check(inserted == 1L) { "Expected to insert one outbox event: $eventId" }
        return eventId
    }

    /**
     * Sends up to [limit] events and returns the number of rows removed after acknowledgment.
     * Each delivery owns a SQL transaction and locks one row while waiting for the broker.
     * A failure stops the batch and leaves the row available for retry. Consumers can see duplicates.
     */
    public suspend fun publishPending(publisher: MessagePublisher, limit: Int = 100): Int {
        require(limit > 0) { "Outbox batch limit must be positive" }
        check(!database.isInTransaction()) { "Publish pending outbox events outside a transaction on this database" }
        repeat(limit) { sent ->
            val published = database.transactional(isolation = TransactionIsolation.READ_COMMITTED) {
                val event = database.sql("""
                    SELECT event_id, topic, message_key, payload FROM vaxcer_kafka_outbox
                    ORDER BY sequence_id $firstRow FOR UPDATE SKIP LOCKED
                """.trimIndent()).map { row ->
                    PendingEvent(row.get("event_id"), row.get("topic"), row.getOrNull("message_key"), row.getOrNull("payload"))
                }.oneOrNull() ?: return@transactional false
                val idHeader = MessageHeader(EVENT_ID_HEADER, event.id.encodeToByteArray())
                publisher.publish(event.topic, Message(event.payload, event.key, listOf(idHeader)))
                val deleted = database.sql("DELETE FROM vaxcer_kafka_outbox WHERE event_id = :id")
                    .bind("id", event.id).execute()
                check(deleted == 1L) { "Expected to delete one locked outbox event: ${event.id}" }
                true
            }
            if (!published) return sent
        }
        return limit
    }

    public companion object {
        /** A UTF-8 UUID that identifies one logical event across delivery attempts. */
        public const val EVENT_ID_HEADER: String = "vaxcer-event-id"
        private val TOPIC = Regex("[a-zA-Z0-9._-]{1,249}")
    }
}

internal class PendingEvent(val id: String, val topic: String, val key: ByteArray?, val payload: ByteArray?)
