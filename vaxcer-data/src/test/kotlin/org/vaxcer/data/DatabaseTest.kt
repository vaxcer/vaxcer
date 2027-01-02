package org.vaxcer.data

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactories
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.ConnectionFactoryMetadata
import io.r2dbc.spi.ConnectionFactoryOptions
import io.r2dbc.spi.TransactionDefinition
import io.r2dbc.spi.Wrapped
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Suppress("DEPRECATION") // Covers the R2DBC functions until their removal.
class DatabaseTest {
    private val events = mutableListOf<String>()
    private fun event(name: String): Publisher<Void> = Mono.fromRunnable { events += name }

    private val connection = mockk<Connection> {
        every { validate(any()) } returns Mono.just(true)
        every { close() } returns Mono.empty()
        every { beginTransaction(any<TransactionDefinition>()) } answers { event("begin") }
        every { rollbackTransaction() } answers { event("rollback") }
        every { setAutoCommit(true) } answers { event("auto-commit") }
    }

    @BeforeEach
    fun installDriver() {
        val factory = mockk<ConnectionFactory> {
            every { create() } returns Mono.just(connection)
            every { metadata } returns ConnectionFactoryMetadata { "test" }
        }
        mockkStatic(ConnectionFactories::class)
        every { ConnectionFactories.find(any<ConnectionFactoryOptions>()) } returns factory
    }

    @AfterEach
    fun removeDriver() = unmockkStatic(ConnectionFactories::class)

    private fun database(url: String) = Database(DatabaseProperties(url, pool = PoolProperties(initialSize = 0, maxSize = 1)))

    @Test
    fun `when Oracle reuses a connection then auto-commit returns only after an abandoned transaction rolls back`() = runBlocking {
        for (url in listOf("r2dbc:oracle://db/app", "r2dbc:postgresql://db/app")) {
            events.clear()
            database(url).use { database ->
                val client = DatabaseClient(database)
                client.withConnection { Mono.from(it.beginTransaction(mockk<TransactionDefinition>())).block() }
                client.withConnection { }
            }
            val expected = if ("oracle" in url) listOf("auto-commit", "begin", "rollback", "auto-commit", "rollback") else listOf("begin", "rollback", "rollback")
            assertEquals(expected, events)
        }
    }

    @Test
    @Timeout(10)
    fun `when a commit times out then the pool never reuses the physical connection`() = runBlocking {
        val calls: List<suspend DatabaseClient.() -> Unit> = listOf(
            { assertFailsWith<UnknownCommitOutcomeException> { transactional { } } },
            { withConnection { session -> assertFailsWith<UnknownCommitOutcomeException> { transactional(session) { } } } },
            { withConnection { session -> assertFailsWith<UnknownCommitOutcomeException> { transactional((session as Wrapped<*>).unwrap() as Connection) { } } } },
            { withSession { session -> assertFailsWith<UnknownCommitOutcomeException> { session.transactional { } } } },
        )
        for (call in calls) assertDiscarded(physicalConnection { every { commitTransaction() } returns Mono.never() }, call)
    }

    @Test
    @Timeout(10)
    fun `when BEGIN gets no answer in a session then the pool never reuses the physical connection`() = runBlocking {
        assertDiscarded(physicalConnection { every { beginTransaction(any<TransactionDefinition>()) } returns Mono.never() }) {
            withSession { session -> assertNull(withTimeoutOrNull(10) { session.transactional { "started" } }) }
        }
    }

    /** Runs [call] on a pool with one connection that stops answering. The next callers must get another connection. */
    private suspend fun assertDiscarded(stalled: Connection, call: suspend DatabaseClient.() -> Unit) {
        every { stalled.close() } returns Mono.never()
        // A client that keeps the connection must fail below. Without this answer, it waits for close() instead.
        every { stalled.rollbackTransaction() } returns Mono.empty()
        val healthy = physicalConnection()
        // The pool calls create() once and subscribes to the result for each new connection.
        val connections = ArrayDeque(listOf(stalled, healthy))
        val factory = mockk<ConnectionFactory> {
            every { create() } returns Mono.fromCallable { connections.removeFirst() }
            every { metadata } returns ConnectionFactoryMetadata { "test" }
        }
        every { ConnectionFactories.find(any<ConnectionFactoryOptions>()) } returns factory
        val pool = PoolProperties(initialSize = 0, maxSize = 1)
        Database(DatabaseProperties("r2dbc:postgresql://db/app", pool = pool, commitTimeout = 10.milliseconds)).use { database ->
            val client = DatabaseClient(database)
            client.call()
            repeat(2) {
                client.withConnection { assertSame(healthy, (it as Wrapped<*>).unwrap()) }
            }
        }
        verify(exactly = 1) { stalled.close() }
        verify(exactly = 0) { stalled.rollbackTransaction() }
    }

    private fun physicalConnection(configure: Connection.() -> Unit = {}) = mockk<Connection> {
        every { validate(any()) } returns Mono.just(true)
        every { isAutoCommit } returns true
        every { beginTransaction(any<TransactionDefinition>()) } returns Mono.empty()
        every { close() } returns Mono.empty()
        configure()
    }

    @Test
    fun `when the commit timeout is not positive and finite then the properties reject it`() {
        val url = "r2dbc:postgresql://db/app"
        for (timeout in listOf(Duration.ZERO, (-1).seconds, Duration.INFINITE)) {
            assertFailsWith<IllegalArgumentException> { DatabaseProperties(url, commitTimeout = timeout) }
        }
        assertNull(DatabaseProperties(url).commitTimeout)
    }

    @Test
    fun `when a URL carries H2 settings then the display URL keeps the protocol and omits credentials`() {
        database("r2dbc:h2:mem:///app;PASSWORD=secret").use { assertEquals("r2dbc:h2:mem:///app", it.displayUrl) }
        database("r2dbc:postgresql://user:secret@db:5432/app").use { assertEquals("r2dbc:postgresql://db:5432/app", it.displayUrl) }
    }

    @Test
    fun `when a driver has an alias then it selects the same dialect`() {
        assertEquals(Dialect.SQLSERVER, Dialect.fromDriver("mssql"))
        assertEquals(Dialect.SQLSERVER, Dialect.fromDriver("sqlserver"))
        assertFailsWith<IllegalArgumentException> { Dialect.fromDriver("sqlite") }
    }
}
