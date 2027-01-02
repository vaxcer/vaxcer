package org.vaxcer.data.kafka.outbox

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.Dialect
import org.vaxcer.data.MappedQuery
import org.vaxcer.data.Query
import org.vaxcer.data.RowMapper
import org.vaxcer.data.TransactionIsolation
import org.vaxcer.messaging.MessagePublisher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class KafkaOutboxTest {
    private val db = mockk<DatabaseClient> { every { dialect } returns Dialect.POSTGRESQL }
    private val outbox = KafkaOutbox(db)
    private val event = PendingEvent("5d3a986b-d498-46ff-86a3-5cdd76b8d07b", "orders", byteArrayOf(1), byteArrayOf(2))
    private val publisher = mockk<MessagePublisher>()
    private val rows = mockk<MappedQuery<PendingEvent>>()
    private val delete = mockk<Query>()

    @Test
    fun `when the dialect cannot lock and skip rows with the outbox query then construction fails`() {
        for (dialect in Dialect.entries) {
            val client = mockk<DatabaseClient> { every { this@mockk.dialect } returns dialect }
            if (dialect == Dialect.SQLSERVER || dialect == Dialect.ORACLE) assertFailsWith<IllegalArgumentException> { KafkaOutbox(client) }
            else KafkaOutbox(client)
        }
    }

    @Test
    fun `enqueue requires an active transaction and the relay requires its own transaction`() = runBlocking {
        coEvery { db.isInTransaction() } returns false
        assertFailsWith<IllegalStateException> { outbox.enqueue("orders", byteArrayOf(2)) }
        coEvery { db.isInTransaction() } returns true
        assertFailsWith<IllegalStateException> { outbox.publishPending(publisher) }
        verify(exactly = 0) { db.sql(any()) }
    }

    @Test
    fun `a publish failure leaves the event available with the same ID on retry`() = runBlocking {
        prepareRelay()
        coEvery { rows.oneOrNull() } returns event
        val attempts = mutableListOf<String>()
        val broker = MessagePublisher { topic, message ->
            assertEquals(event.topic, topic)
            assertContentEquals(event.key, message.key)
            assertContentEquals(event.payload, message.payload)
            val header = message.headers.single()
            assertEquals(KafkaOutbox.EVENT_ID_HEADER, header.name)
            attempts += checkNotNull(header.value).decodeToString()
            if (attempts.size == 1) error("Broker unavailable")
        }
        assertFailsWith<IllegalStateException> { outbox.publishPending(broker, limit = 1) }
        coVerify(exactly = 0) { delete.execute() }
        assertEquals(1, outbox.publishPending(broker, limit = 1))
        coVerify(exactly = 1) { delete.execute() }
        assertEquals(listOf(event.id, event.id), attempts)
    }

    @Test
    fun `an empty queue finishes the batch without publishing`() = runBlocking {
        prepareRelay()
        coEvery { rows.oneOrNull() } returns null
        assertEquals(0, outbox.publishPending(publisher))
        coVerify(exactly = 0) { publisher.publish(any(), any()) }
        coVerify(exactly = 0) { delete.execute() }
    }

    @Test
    fun `invalid topics and batch sizes fail before acquiring a connection`() = runBlocking {
        for (topic in listOf("", ".", "..", "two words", "x".repeat(250))) {
            assertFailsWith<IllegalArgumentException> { outbox.enqueue(topic, null) }
        }
        assertFailsWith<IllegalArgumentException> { outbox.publishPending(publisher, limit = 0) }
        coVerify(exactly = 0) { db.isInTransaction() }
    }

    private fun prepareRelay() {
        coEvery { db.isInTransaction() } returns false
        coEvery { db.transactional<Boolean>(isolation = TransactionIsolation.READ_COMMITTED, block = any()) } coAnswers {
            coroutineScope(arg<suspend CoroutineScope.() -> Boolean>(2))
        }
        val select = mockk<Query>()
        every { db.sql(match { it.startsWith("SELECT ") }) } returns select
        every { select.map(any<RowMapper<PendingEvent>>()) } returns rows
        every { db.sql(match { it.startsWith("DELETE ") }) } returns delete
        every { delete.bind("id", event.id) } returns delete
        coEvery { delete.execute() } returns 1L
    }
}
