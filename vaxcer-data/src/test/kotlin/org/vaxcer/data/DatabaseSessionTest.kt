package org.vaxcer.data

import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifySequence
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.IsolationLevel
import io.r2dbc.spi.R2dbcNonTransientException
import io.r2dbc.spi.Result
import io.r2dbc.spi.TransactionDefinition
import io.r2dbc.spi.ValidationDepth
import org.vaxcer.data.r2dbc.withR2dbcTransaction
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import reactor.core.publisher.Mono
import reactor.core.publisher.MonoSink
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

class DatabaseSessionTest {
    private val connection = mockk<Connection> {
        every { isAutoCommit } returns true
        every { beginTransaction(any<TransactionDefinition>()) } returns Mono.empty()
        every { commitTransaction() } returns Mono.empty()
        every { rollbackTransaction() } returns Mono.empty()
        every { close() } returns Mono.empty()
    }
    private val factory = mockk<ConnectionFactory> { every { create() } returns Mono.just(connection) }
    private val client = DatabaseClient(mockk<Database> {
        every { connections } returns factory
        every { dialect } returns Dialect.POSTGRESQL
        every { commitTimeout } returns null
        every { cleanupTimeout } returns 5.seconds
    })

    @Test
    fun `when a session runs successive and nested transactions then only each outermost call commits on the shared connection`() = runBlocking {
        client.withSession { session ->
            repeat(2) {
                session.transactional {
                    assertTrue(client.isInTransaction())
                    session.transactional { client.transactional { client.withSession { it.transactional { } } } }
                }
                assertFalse(client.isInTransaction())
            }
        }

        verifySequence {
            factory.create()
            repeat(2) {
                connection.isAutoCommit
                connection.beginTransaction(any<TransactionDefinition>())
                connection.commitTransaction()
                connection.isAutoCommit
            }
            connection.rollbackTransaction()
            connection.close()
        }
    }

    @Test
    fun `when the block handles a query timeout then the connection stays out of the pool until the database answers`() = runBlocking {
        lateinit var answer: MonoSink<Boolean>
        every { connection.createStatement("SELECT 1") } returns mockk { every { execute() } returns Mono.never<Result>() }
        every { connection.validate(ValidationDepth.REMOTE) } returns Mono.create { answer = it }

        client.withSession { session -> withTimeoutOrNull(10) { session.sql("SELECT 1").execute() } }
        verify(exactly = 0) { connection.close() }
        answer.success(true)

        verify(exactly = 1) { connection.close() }
    }

    @Test
    @Timeout(10)
    fun `when a call is cancelled before BEGIN gets an answer then the session fails and its connection is discarded`() = runBlocking {
        every { connection.beginTransaction(any<TransactionDefinition>()) } returns Mono.never()
        var abandonedAtRelease = false
        every { connection.close() } answers { abandonedAtRelease = connection.isAbandoned(); Mono.empty() }

        client.withSession { session ->
            assertNull(withTimeoutOrNull(10) { session.transactional { "started" } })
            // A late BEGIN would put these calls into a transaction that nobody commits.
            assertFailsWith<IllegalStateException> { session.sql("SELECT 1").execute() }
            assertFailsWith<IllegalStateException> { session.transactional { } }
        }

        assertTrue(abandonedAtRelease)
        verify(exactly = 0) { connection.createStatement(any()) }
        verify(exactly = 0) { connection.rollbackTransaction() }
    }

    @Test
    fun `when BEGIN, a transaction, or the block fails then the session rolls back and returns its connection`() = runBlocking {
        val rejected = object : R2dbcNonTransientException("BEGIN rejected") {}
        // Coroutine stack trace recovery cannot copy an anonymous exception.
        val failure = object : IllegalStateException("Work failed") {}
        every { connection.beginTransaction(any<TransactionDefinition>()) } returnsMany listOf(Mono.error(rejected), Mono.empty(), Mono.empty())

        val thrown = assertFailsWith<IllegalStateException> {
            client.withSession { session ->
                assertSame(rejected, runCatching { session.transactional { } }.exceptionOrNull())
                assertSame(failure, runCatching { session.transactional { throw failure } }.exceptionOrNull())
                session.transactional { }
                throw failure
            }
        }

        assertSame(failure, thrown)
        assertFalse(connection.isAbandoned())
        verify(exactly = 1) { connection.commitTransaction() }
        // Two failed transactions, and the release that ends a transaction that SQL can leave open.
        verify(exactly = 3) { connection.rollbackTransaction() }
        verify(exactly = 1) { connection.close() }
    }

    @Test
    fun `when the block has ended then the session and its queries fail before they reach the driver`() = runBlocking {
        lateinit var ended: DatabaseSession
        val rows = client.withSession { ended = it; it.sql("SELECT 1").mapTo<Long>().flow() }

        assertFailsWith<IllegalStateException> { rows.toList() }
        assertFailsWith<IllegalStateException> { ended.transactional { } }
        client.transactional {
            // The transaction keeps this connection open, so only the session can reject the query.
            client.withSession { ended = it }
            assertFailsWith<IllegalStateException> { ended.sql("SELECT 1").execute() }
        }

        verify(exactly = 0) { connection.createStatement(any()) }
    }

    @Test
    fun `when another transaction is active then the session rejects a query and a transaction`() = runBlocking {
        val other = mockk<Connection>()
        client.withSession { session ->
            client.withR2dbcTransaction(other) {
                assertFailsWith<IllegalStateException> { session.sql("SELECT 1").execute() }
                assertFailsWith<IllegalStateException> { session.transactional { fail("Unexpected transaction on a second connection") } }
            }
            // SQL such as BEGIN turns auto-commit off.
            every { connection.isAutoCommit } returns false
            assertFailsWith<IllegalStateException> { session.transactional { fail("Unexpected transaction inside the SQL transaction") } }
        }

        verify { other wasNot Called }
        verify(exactly = 0) { connection.beginTransaction(any<TransactionDefinition>()) }
    }

    @Test
    fun `when a transaction sets an isolation level then the driver receives the matching R2DBC level`() = runBlocking {
        val definitions = mutableListOf<TransactionDefinition>()
        every { connection.beginTransaction(capture(definitions)) } returns Mono.empty()

        for (level in TransactionIsolation.entries) {
            client.transactional(level) { }
            client.withSession { it.transactional(level, readOnly = true) { } }
        }

        val levels = listOf(IsolationLevel.READ_UNCOMMITTED, IsolationLevel.READ_COMMITTED, IsolationLevel.REPEATABLE_READ, IsolationLevel.SERIALIZABLE)
        assertEquals(levels.flatMap { listOf(it, it) }, definitions.map { it.getAttribute(TransactionDefinition.ISOLATION_LEVEL) })
        assertEquals(levels.flatMap { listOf(null, true) }, definitions.map { it.getAttribute(TransactionDefinition.READ_ONLY) })
    }
}
