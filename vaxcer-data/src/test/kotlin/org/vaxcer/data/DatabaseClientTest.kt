package org.vaxcer.data

import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifySequence
import io.r2dbc.spi.ColumnMetadata
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.IsolationLevel
import io.r2dbc.spi.R2dbcNonTransientException
import io.r2dbc.spi.R2dbcTimeoutException
import io.r2dbc.spi.Result
import io.r2dbc.spi.RowMetadata
import io.r2dbc.spi.Statement
import io.r2dbc.spi.TransactionDefinition
import io.r2dbc.spi.ValidationDepth
import io.r2dbc.spi.Wrapped
import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPhase
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.data.r2dbc.currentR2dbcConnection
import org.vaxcer.data.r2dbc.withR2dbcTransaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.reactive.asPublisher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.publisher.MonoSink
import java.sql.SQLException
import java.util.Collections
import java.util.function.BiFunction
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

data class Created(val id: Int)

class SignupListener(private val calls: MutableList<String>, private val clients: List<DatabaseClient>) {
    @EventListener(phase = EventPhase.AFTER_COMMIT)
    suspend fun created(event: Created) {
        val bound = clients.any { it.isInTransaction() }
        calls += "listener:${event.id}" + if (bound) " bound" else ""
    }
}

@Suppress("DEPRECATION") // Covers the R2DBC functions until their removal.
class DatabaseClientTest {
    private val connection = mockk<Connection>()
    private val factory = mockk<ConnectionFactory>()
    private val database = mockk<Database> {
        every { connections } returns factory
        every { dialect } returns Dialect.POSTGRESQL
        every { commitTimeout } returns null
        every { cleanupTimeout } returns 5.seconds
    }
    private val client = DatabaseClient(database)

    @Nested
    @DisplayName("When the client borrows a connection")
    inner class PooledConnection {
        private val closeFailure = SQLException("Close failed", "08003")

        init {
            every { factory.create() } returns flowOf(connection).asPublisher()
            every { connection.close() } returns flow<Void> { throw closeFailure }.asPublisher()
        }

        @Test
        fun `it reports a close failure after the block succeeds`() = runBlocking {
            val thrown = assertFailsWith<SQLException> {
                client.withConnection { assertSame(connection, it) }
            }

            assertSame(closeFailure, thrown)
            verify(exactly = 1) { connection.close() }
        }

        @Test
        fun `it preserves the block failure and suppresses a close failure`() = runBlocking {
            val blockFailure = IllegalStateException("Work failed")

            val thrown = assertFailsWith<IllegalStateException> {
                client.withConnection { throw blockFailure }
            }

            assertSame(blockFailure, thrown)
            assertEquals(listOf(closeFailure), thrown.suppressed.toList())
            verify(exactly = 1) { connection.close() }
        }
    }

    @Nested
    @DisplayName("When the client opens the transaction")
    inner class ClientOwned {
        private val completed = emptyFlow<Void>().asPublisher()

        init {
            every { factory.create() } returns flowOf(connection).asPublisher()
            every { connection.beginTransaction(any<TransactionDefinition>()) } returns completed
            every { connection.commitTransaction() } returns completed
            every { connection.rollbackTransaction() } returns completed
            every { connection.close() } returns completed
        }

        @Test
        fun `it names an Oracle isolation level because the driver rejects an empty definition`() = runBlocking {
            val definitions = mutableListOf<TransactionDefinition>()
            every { connection.transactionIsolationLevel } returns IsolationLevel.READ_COMMITTED
            every { connection.beginTransaction(capture(definitions)) } returns completed
            client.transactional { }
            every { database.dialect } returns Dialect.ORACLE
            client.transactional { }
            client.transactional(readOnly = true) { }
            client.transactional(IsolationLevel.SERIALIZABLE, readOnly = true) { }

            val expected = listOf(null, IsolationLevel.READ_COMMITTED, null, null)
            assertEquals(expected, definitions.map { it.getAttribute(TransactionDefinition.ISOLATION_LEVEL) })
            assertEquals(listOf(null, null, true, true), definitions.map { it.getAttribute(TransactionDefinition.READ_ONLY) })
        }

        @Test
        fun `it sets the H2 session isolation level and restores it after commit and rollback`() = runBlocking {
            val events = mutableListOf<String>()
            val definitions = mutableListOf<TransactionDefinition>()
            val result = mockk<Result> {
                every { rowsUpdated } returns flowOf(0L).asPublisher()
                every { map(any<BiFunction<io.r2dbc.spi.Row, RowMetadata, String>>()) } returns flowOf("READ COMMITTED").asPublisher()
            }
            val statement = mockk<Statement> { every { execute() } returns flowOf(result).asPublisher() }
            every { database.dialect } returns Dialect.H2
            every { connection.createStatement(any()) } answers {
                events += firstArg<String>().substringAfter("ISOLATION LEVEL ")
                statement
            }
            every { connection.beginTransaction(capture(definitions)) } answers { events += "begin"; completed }
            every { connection.commitTransaction() } answers { events += "commit"; completed }
            every { connection.rollbackTransaction() } answers { events += "rollback"; completed }

            client.transactional(IsolationLevel.SERIALIZABLE) { }
            assertFailsWith<IllegalStateException> { client.transactional(IsolationLevel.SERIALIZABLE) { error("Work failed") } }
            client.transactional(IsolationLevel.READ_COMMITTED) { }

            assertEquals(
                listOf("SERIALIZABLE", "begin", "commit", "READ COMMITTED", "SERIALIZABLE", "begin", "rollback", "READ COMMITTED", "begin", "commit"),
                events.filterNot { it.startsWith("SELECT ") },
            )
            assertTrue(definitions.all { it.getAttribute(TransactionDefinition.ISOLATION_LEVEL) == null })
        }

        @Test
        fun `it commits and closes only once after nested work succeeds`() = runBlocking {
            val result = client.transactional {
                client.transactional {
                    client.withConnection {
                        assertSame(connection, it)
                        "saved"
                    }
                }
            }

            assertEquals("saved", result)
            assertFalse(client.isInTransaction())
            verifySequence {
                factory.create()
                connection.beginTransaction(any<TransactionDefinition>())
                connection.commitTransaction()
                connection.close()
            }
        }

        @Test
        fun `it rolls back before closing when the block fails`() = runBlocking {
            val failure = IllegalStateException("Write failed")

            val thrown = assertFailsWith<IllegalStateException> { client.transactional { throw failure } }

            assertEquals(failure.message, thrown.message)
            verifySequence {
                connection.beginTransaction(any<TransactionDefinition>())
                connection.rollbackTransaction()
                connection.close()
            }
        }

        @Test
        fun `it rolls back and releases the connection on cancellation`() = runBlocking {
            every { connection.validate(ValidationDepth.REMOTE) } returns Mono.just(true)
            val job = launch {
                client.transactional {
                    cancel()
                    awaitCancellation()
                }
            }

            job.join()
            assertTrue(job.isCancelled)
            verifySequence {
                connection.beginTransaction(any<TransactionDefinition>())
                connection.rollbackTransaction()
                connection.validate(ValidationDepth.REMOTE)
                connection.rollbackTransaction()
                connection.close()
            }
        }

        @Test
        fun `it completes an in-flight commit without a rollback on cancellation`() = runBlocking {
            val committing = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            var committed = false
            every { connection.commitTransaction() } returns flow<Void> {
                committing.complete(Unit)
                finish.await()
                committed = true
            }.asPublisher()

            val job = launch { client.transactional { } }
            committing.await()
            job.cancel()
            finish.complete(Unit)
            job.join()

            assertTrue(committed)
            verifySequence {
                connection.beginTransaction(any<TransactionDefinition>())
                connection.commitTransaction()
                connection.close()
            }
        }

        @Test
        @Timeout(10)
        fun `it reports an unknown outcome and only discards the connection when the commit times out`() = runBlocking {
            lateinit var acknowledgment: MonoSink<Void>
            var runs = 0
            val result = mockk<Result> {
                every { rowsUpdated } returns flowOf(0L).asPublisher()
                every { map(any<BiFunction<io.r2dbc.spi.Row, RowMetadata, String>>()) } returns flowOf("READ COMMITTED").asPublisher()
            }
            every { connection.createStatement(any()) } returns mockk { every { execute() } returns flowOf(result).asPublisher() }
            every { database.dialect } returns Dialect.H2
            every { database.commitTimeout } returns 10.milliseconds
            every { connection.commitTransaction() } returns Mono.create { acknowledgment = it }
            every { connection.close() } returns Mono.never()

            assertFailsWith<UnknownCommitOutcomeException> { client.transactional(IsolationLevel.SERIALIZABLE) { runs++ } }
            acknowledgment.success()

            assertEquals(1, runs)
            verifySequence {
                connection.createStatement(match { it.startsWith("SELECT ISOLATION_LEVEL") })
                connection.createStatement(match { it.endsWith("SERIALIZABLE") })
                connection.beginTransaction(any<TransactionDefinition>())
                connection.commitTransaction()
                connection.close()
            }
        }

        @Test
        fun `it keeps the commit result and the driver failure when the database answers before the timeout`() = runBlocking {
            every { database.commitTimeout } returns 1.minutes
            assertEquals("saved", client.transactional { "saved" })

            val commitFailure = SQLException("Commit failed", "40001")
            every { connection.commitTransaction() } returns Mono.error(commitFailure)
            assertSame(commitFailure, assertFailsWith<SQLException> { client.transactional { } })
            verify(exactly = 1) { connection.rollbackTransaction() }
        }

        @Test
        fun `it still rolls back when the block reports an unknown commit on another database`() = runBlocking {
            assertFailsWith<UnknownCommitOutcomeException> {
                client.transactional { throw UnknownCommitOutcomeException(10.milliseconds) }
            }

            verifySequence {
                connection.beginTransaction(any<TransactionDefinition>())
                connection.rollbackTransaction()
                connection.close()
            }
        }

        @Test
        fun `it reports both failures when commit and rollback fail`() = runBlocking {
            val commitFailure = SQLException("Commit failed", "40001")
            val rollbackFailure = SQLException("Rollback failed", "08003")
            every { connection.commitTransaction() } returns flow<Void> { throw commitFailure }.asPublisher()
            every { connection.rollbackTransaction() } returns flow<Void> { throw rollbackFailure }.asPublisher()

            val thrown = assertFailsWith<SQLException> { client.transactional { Unit } }

            assertSame(commitFailure, thrown)
            assertEquals(listOf(rollbackFailure), thrown.suppressed.toList())
            verifySequence {
                connection.beginTransaction(any<TransactionDefinition>())
                connection.commitTransaction()
                connection.rollbackTransaction()
                connection.close()
            }
        }

        @Nested
        @DisplayName("When the caller keeps the connection")
        inner class BorrowedConnection {
            @Test
            fun `it runs successive transactions on the same session and restores auto-commit`() = runBlocking {
                every { connection.isAutoCommit } returnsMany listOf(true, false, true, false)
                every { connection.setAutoCommit(true) } returns completed

                repeat(2) {
                    val result = client.transactional(connection) {
                        client.transactional(connection) {
                            client.withConnection { session ->
                                assertSame(connection, session)
                                "saved"
                            }
                        }
                    }
                    assertEquals("saved", result)
                    assertFalse(client.isInTransaction())
                }

                verify { factory wasNot Called }
                verifySequence {
                    repeat(2) {
                        connection.isAutoCommit
                        connection.beginTransaction(any<TransactionDefinition>())
                        connection.commitTransaction()
                        connection.isAutoCommit
                        connection.setAutoCommit(true)
                    }
                }
            }

            @Test
            fun `it rolls back on cancellation and keeps the connection open`() = runBlocking {
                every { connection.isAutoCommit } returns true
                val job = launch {
                    client.transactional(connection) {
                        cancel()
                        awaitCancellation()
                    }
                }
                job.join()

                assertTrue(job.isCancelled)
                verifySequence {
                    connection.isAutoCommit
                    connection.beginTransaction(any<TransactionDefinition>())
                    connection.rollbackTransaction()
                    connection.isAutoCommit
                }
            }

            @Test
            fun `it completes an in-flight commit before returning the connection on cancellation`() = runBlocking {
                every { connection.isAutoCommit } returns true
                val committing = CompletableDeferred<Unit>()
                val finish = CompletableDeferred<Unit>()
                var committed = false
                every { connection.commitTransaction() } returns flow<Void> {
                    committing.complete(Unit)
                    finish.await()
                    committed = true
                }.asPublisher()

                val job = launch { client.transactional(connection) {} }
                committing.await()
                job.cancel()
                finish.complete(Unit)
                job.join()

                assertTrue(committed)
                verifySequence {
                    connection.isAutoCommit
                    connection.beginTransaction(any<TransactionDefinition>())
                    connection.commitTransaction()
                    connection.isAutoCommit
                }
            }

            @Test
            @Timeout(10)
            fun `it leaves the connection untouched after a commit timeout`() = runBlocking {
                every { connection.isAutoCommit } returns true
                every { database.commitTimeout } returns 10.milliseconds
                every { connection.commitTransaction() } returns Mono.never()

                assertFailsWith<UnknownCommitOutcomeException> { client.transactional(connection) { } }

                verifySequence {
                    connection.isAutoCommit
                    connection.beginTransaction(any<TransactionDefinition>())
                    connection.commitTransaction()
                }
            }

            @Test
            fun `it leaves an unbound connection in manual commit mode to its owner`() = runBlocking {
                every { connection.isAutoCommit } returns false

                assertFailsWith<IllegalStateException> {
                    client.transactional(connection) { fail("Unexpected transaction on a busy connection") }
                }
                verifySequence { connection.isAutoCommit }
            }
        }
    }

    @Nested
    @DisplayName("When the caller supplies an active connection")
    inner class CallerOwned {
        @Test
        fun `it reuses the connection and leaves commit and close to the caller`() = runBlocking {
            client.withR2dbcTransaction(connection) {
                client.transactional(connection) {
                    client.transactional { assertSame(connection, client.currentR2dbcConnection()) }
                }
            }

            assertFalse(client.isInTransaction())
            verify { listOf(factory, connection) wasNot Called }
        }

        @Test
        fun `it rejects a different connection and preserves the original binding`() = runBlocking {
            val other = mockk<Connection>()
            client.withR2dbcTransaction(connection) {
                assertFailsWith<IllegalStateException> {
                    client.withR2dbcTransaction(other) { fail("Unexpected transaction replacement") }
                }
                assertFailsWith<IllegalStateException> {
                    client.transactional(other) { fail("Unexpected transaction on a second connection") }
                }
                assertSame(connection, client.currentR2dbcConnection())
            }
            verify { other wasNot Called }
        }
    }

    @Nested
    @DisplayName("When the database stops answering")
    inner class Unresponsive {
        private val closed = CompletableDeferred<Unit>()

        init {
            every { factory.create() } returns flowOf(connection).asPublisher()
            every { connection.beginTransaction(any<TransactionDefinition>()) } returns Mono.empty()
            every { connection.close() } answers { closed.complete(Unit); Mono.empty() }
        }

        @Test
        fun `it keeps the connection out of the pool until an interrupted query finishes`() = runBlocking {
            lateinit var answer: MonoSink<Boolean>
            every { connection.validate(ValidationDepth.REMOTE) } returns Mono.create { answer = it }

            assertFailsWith<TimeoutCancellationException> { client.withConnection { withTimeout(10) { awaitCancellation() } } }
            verify(exactly = 0) { connection.close() }
            answer.success(true)

            verify(exactly = 1) { connection.close() }
            assertFalse(connection.isAbandoned())
        }

        @Test
        fun `it keeps a supplied connection out of the pool when the callback handles the query timeout`() = runBlocking {
            lateinit var answer: MonoSink<Boolean>
            every { connection.createStatement("SELECT 1") } returns mockk { every { execute() } returns Mono.never<Result>() }
            every { connection.validate(ValidationDepth.REMOTE) } returns Mono.create { answer = it }

            client.withConnection { withTimeoutOrNull(10) { client.sql(it, "SELECT 1").execute() } }
            verify(exactly = 0) { connection.close() }
            answer.success(true)

            verify(exactly = 1) { connection.close() }
        }

        @Test
        fun `it keeps the connection out of the pool when the callback runs the query on the unwrapped connection`() = runBlocking {
            val pooled = object : Connection by connection, Wrapped<Connection> {
                override fun unwrap(): Connection = connection
            }
            every { factory.create() } returns flowOf<Connection>(pooled).asPublisher()
            every { connection.createStatement("SELECT 1") } returns mockk { every { execute() } returns Mono.never<Result>() }
            every { connection.validate(ValidationDepth.REMOTE) } returns Mono.never()

            client.withConnection { withTimeoutOrNull(10) { client.sql(connection, "SELECT 1").execute() } }

            verify(exactly = 0) { connection.close() }
        }

        @Test
        fun `it validates an interrupted connection only once when the pool lends it again`() = runBlocking {
            // The pool wraps the same physical connection anew for each caller.
            every { factory.create() } answers {
                val pooled = object : Connection by connection, Wrapped<Connection> {
                    override fun unwrap(): Connection = connection
                }
                flowOf<Connection>(pooled).asPublisher()
            }
            every { connection.createStatement("SELECT 1") } returns mockk { every { execute() } returns Mono.never<Result>() }
            every { connection.validate(ValidationDepth.REMOTE) } returns Mono.just(true)

            client.withConnection { withTimeoutOrNull(10) { client.sql(connection, "SELECT 1").execute() } }
            client.withConnection { }

            verify(exactly = 1) { connection.validate(ValidationDepth.REMOTE) }
            verify(exactly = 2) { connection.close() }
        }

        @Test
        @Timeout(10)
        fun `it discards the connection when the rollback after a failed callback gets no answer`() = runBlocking {
            every { database.cleanupTimeout } returns 10.milliseconds
            every { connection.rollbackTransaction() } returns Mono.never()
            // The pool waits for its own rollback here, so the connection must be abandoned before the release.
            var abandonedAtRelease = false
            every { connection.close() } answers { abandonedAtRelease = connection.isAbandoned(); closed.complete(Unit); Mono.empty() }

            // Coroutine stack trace recovery cannot copy an anonymous exception.
            val blockFailure = object : IllegalStateException("Work failed") {}

            val thrown = assertFailsWith<IllegalStateException> { client.withConnection { throw blockFailure } }

            assertIs<R2dbcTimeoutException>(thrown.suppressed.single())
            closed.await()
            assertTrue(abandonedAtRelease)
        }

        @Test
        @Timeout(10)
        fun `it reports the timeout when the rollback after a successful callback gets no answer`() = runBlocking {
            every { database.cleanupTimeout } returns 10.milliseconds
            every { connection.rollbackTransaction() } returns Mono.never()

            assertFailsWith<R2dbcTimeoutException> { client.withConnection { } }

            closed.await()
            assertTrue(connection.isAbandoned())
        }

        @Test
        @Timeout(10)
        fun `it discards the connection when the rollback after a cancelled callback gets no answer`() = runBlocking {
            every { database.cleanupTimeout } returns 10.milliseconds
            every { connection.validate(ValidationDepth.REMOTE) } returns Mono.just(true)
            every { connection.rollbackTransaction() } returns Mono.never()
            // The pool waits for its own rollback here, so the connection must be abandoned before the release.
            var abandonedAtRelease = false
            every { connection.close() } answers { abandonedAtRelease = connection.isAbandoned(); closed.complete(Unit); Mono.empty() }

            assertFailsWith<TimeoutCancellationException> { client.withConnection { withTimeout(10) { awaitCancellation() } } }

            closed.await()
            assertTrue(abandonedAtRelease)
        }

        @Test
        fun `it releases the connection when the caller is cancelled during the rollback`() = runBlocking {
            val started = CompletableDeferred<Unit>()
            lateinit var rollback: MonoSink<Void>
            every { connection.rollbackTransaction() } returns Mono.create { rollback = it; started.complete(Unit) }

            val caller = launch { client.withConnection { } }
            started.await()
            caller.cancel()
            rollback.success()
            caller.join()

            verify(exactly = 1) { connection.close() }
        }

        @Test
        fun `it keeps the connection out of the pool when a collector fails before the last row`() = runBlocking {
            // The collector can fail with a driver exception from another query.
            val failure = object : R2dbcNonTransientException("Insert failed") {}
            stubRows(Flux.concat(Mono.just(1L), Mono.never()))

            assertSame(failure, runCatching { client.sql("SELECT 1").mapTo<Long>().flow().collect { throw failure } }.exceptionOrNull())

            verify(exactly = 0) { connection.close() }
        }

        @Test
        fun `it keeps the connection out of the pool when a second row ends the read`() = runBlocking {
            stubRows(Flux.concat(Flux.just(1L, 2L), Mono.never()))

            assertFailsWith<IllegalStateException> { client.sql("SELECT 1").mapTo<Long>().one() }

            verify(exactly = 0) { connection.close() }
        }

        @Test
        fun `it keeps the connection out of the pool when a row cannot be mapped`() = runBlocking {
            stubRows(Flux.error(IllegalStateException("Cannot map")))

            assertFailsWith<IllegalStateException> { client.sql("SELECT 1").mapTo<Long>().list() }

            verify(exactly = 0) { connection.close() }
        }

        @Test
        fun `it keeps the connection out of the pool when reading a row throws a driver exception`() = runBlocking {
            val failure = object : R2dbcNonTransientException("Cannot decode") {}
            val row = mockk<io.r2dbc.spi.Row> { every { get(any<Int>()) } throws failure }
            val column = mockk<ColumnMetadata> { every { name } returns "id" }
            val metadata = mockk<RowMetadata> { every { columnMetadatas } returns listOf(column) }
            val result = mockk<Result> {
                every { map(any<BiFunction<io.r2dbc.spi.Row, RowMetadata, Any>>()) } answers {
                    val mapping = firstArg<BiFunction<io.r2dbc.spi.Row, RowMetadata, Any>>()
                    Flux.concat(Mono.fromCallable { mapping.apply(row, metadata) }, Mono.never())
                }
            }
            val statement = mockk<Statement> { every { execute() } returns Mono.just(result) }
            every { statement.returnGeneratedValues("id") } returns statement
            every { connection.createStatement("SELECT 1") } returns statement
            every { connection.validate(ValidationDepth.REMOTE) } returns Mono.never()
            val query = client.sql("SELECT 1")
            val calls = listOf<suspend () -> Any>({ query.mapTo<Long>().list() }, { query.executeReturningKey<Long>() })

            for (call in calls) assertSame(failure, runCatching { call() }.exceptionOrNull())

            verify(exactly = 0) { connection.close() }
        }

        @Test
        fun `it releases the connection without a validation when the database rejects the query`() = runBlocking {
            stubRows(Flux.error(object : R2dbcNonTransientException("Syntax error") {}))

            assertFailsWith<R2dbcNonTransientException> { client.sql("SELECT 1").mapTo<Long>().list() }

            verify(exactly = 0) { connection.validate(any()) }
            verify(exactly = 1) { connection.close() }
        }

        private fun stubRows(rows: Flux<Any>) {
            val result = mockk<Result> { every { map(any<BiFunction<io.r2dbc.spi.Row, RowMetadata, Any>>()) } returns rows }
            every { connection.createStatement("SELECT 1") } returns mockk { every { execute() } returns Mono.just(result) }
            every { connection.validate(ValidationDepth.REMOTE) } returns Mono.never()
        }

        @Test
        fun `it discards the connection of a cancelled caller when no answer arrives in time`() = runBlocking {
            every { database.cleanupTimeout } returns 10.milliseconds
            every { connection.validate(ValidationDepth.REMOTE) } returns Mono.never()

            launch { client.withConnection { cancel(); awaitCancellation() } }.join()
            withTimeout(5.seconds) { closed.await() }

            assertTrue(connection.isAbandoned())
        }

        @Test
        @Timeout(10)
        fun `it keeps the block failure and discards the connection when the rollback gets no answer`() = runBlocking {
            every { database.cleanupTimeout } returns 10.milliseconds
            every { connection.rollbackTransaction() } returns Mono.never()
            // Coroutine stack trace recovery cannot copy an anonymous exception.
            val blockFailure = object : IllegalStateException("Work failed") {}

            val thrown = assertFailsWith<IllegalStateException> { client.transactional { throw blockFailure } }

            assertSame(blockFailure, thrown)
            assertIs<R2dbcTimeoutException>(thrown.suppressed.single())
            assertTrue(connection.isAbandoned())
            verify(exactly = 1) { connection.close() }
        }
    }

    @Nested
    @DisplayName("When a transaction publishes after-commit events")
    inner class AfterCommit {
        private val completed = emptyFlow<Void>().asPublisher()
        private val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val otherConnection = mockk<Connection>()
        private val otherFactory = mockk<ConnectionFactory>()
        private val other = DatabaseClient(mockk<Database> {
            every { connections } returns otherFactory
            every { dialect } returns Dialect.POSTGRESQL
            every { commitTimeout } returns null
            every { cleanupTimeout } returns 5.seconds
        })
        private val container = VaxelContainer().apply {
            registerInstance("signupListener", SignupListener(calls, listOf(client, other)))
            refresh()
        }
        private val events = container.get<EventPublisher>()

        init {
            every { factory.create() } returns flowOf(connection).asPublisher()
            every { otherFactory.create() } returns flowOf(otherConnection).asPublisher()
            for ((name, target) in listOf("" to connection, "other " to otherConnection)) {
                every { target.beginTransaction(any<TransactionDefinition>()) } answers { calls += "${name}begin"; completed }
                every { target.commitTransaction() } answers { calls += "${name}commit"; completed }
                every { target.rollbackTransaction() } answers { calls += "${name}rollback"; completed }
                every { target.close() } answers { calls += "${name}close"; completed }
            }
        }

        @AfterEach
        fun closeContainer() = container.close()

        private suspend fun awaitListener(id: Int) = withTimeout(5.seconds) {
            while (calls.none { it.startsWith("listener:$id") }) yield()
        }

        @Test
        fun `it runs listeners from joined calls after the commit and the release, and waits for them`() = runBlocking {
            client.transactional {
                events.publish(Created(1))
                client.transactional { events.publish(Created(2)) }
            }

            assertEquals(listOf("begin", "commit", "close", "listener:1", "listener:2"), calls)
        }

        @Test
        fun `it runs no listener after a rollback, a failed commit, or a raw transaction binding`() = runBlocking {
            assertFailsWith<IllegalStateException> {
                client.transactional {
                    events.publish(Created(1))
                    error("Write failed")
                }
            }
            every { connection.commitTransaction() } returns flow<Void> { throw SQLException("Commit failed", "40001") }.asPublisher()
            assertFailsWith<SQLException> { client.transactional { events.publish(Created(2)) } }
            client.withR2dbcTransaction(connection) { events.publish(Created(3)) }

            assertTrue(calls.none { it.startsWith("listener") })
        }

        @Test
        @Timeout(10)
        fun `it runs no listener when the commit times out, even after a late acknowledgment`() = runBlocking {
            lateinit var acknowledgment: MonoSink<Void>
            every { database.commitTimeout } returns 10.milliseconds
            every { connection.commitTransaction() } answers { calls += "commit"; Mono.create { acknowledgment = it } }

            assertFailsWith<UnknownCommitOutcomeException> {
                client.transactional {
                    events.publish(Created(1))
                    client.transactional { events.publish(Created(2)) }
                }
            }
            acknowledgment.success()
            // Closing waits for running listeners. Block another thread so that a listener could still run on this one.
            withContext(Dispatchers.IO) { container.close() }

            assertEquals(listOf("begin", "commit", "close"), calls)
        }

        @Test
        fun `it still runs listeners when the release fails after the commit`() = runBlocking {
            every { connection.close() } returns flow<Void> { throw SQLException("Close failed", "08003") }.asPublisher()

            assertFailsWith<SQLException> { client.transactional { events.publish(Created(1)) } }
            awaitListener(1)

            assertEquals(listOf("begin", "commit", "listener:1"), calls)
        }

        @Test
        fun `it still runs listeners when the caller is cancelled during the release`() = runBlocking {
            val releasing = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            every { connection.close() } returns flow<Void> {
                releasing.complete(Unit)
                release.await()
            }.asPublisher()

            val caller = launch { client.transactional { events.publish(Created(1)) } }
            releasing.await()
            caller.cancel()
            release.complete(Unit)
            caller.join()
            awaitListener(1)

            assertEquals(listOf("begin", "commit", "listener:1"), calls)
        }

        @Test
        fun `it runs events of a nested transaction on another database at the inner commit without either connection`() = runBlocking {
            client.transactional {
                other.transactional { events.publish(Created(1)) }
                calls += "outer work"
            }

            assertEquals(
                listOf("begin", "other begin", "other commit", "other close", "listener:1", "outer work", "commit", "close"),
                calls,
            )
        }

        @Test
        fun `it records events of a call that rejoins the outer transaction from another database into the outer transaction`() = runBlocking {
            assertFailsWith<IllegalStateException> {
                client.transactional {
                    other.transactional { client.transactional { events.publish(Created(1)) } }
                    error("Outer work failed")
                }
            }

            assertEquals(listOf("begin", "other begin", "other commit", "other close", "rollback", "close"), calls)
        }
    }
}
