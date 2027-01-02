package org.vaxcer.data

import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifySequence
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.Result
import io.r2dbc.spi.RowMetadata
import io.r2dbc.spi.Statement
import io.r2dbc.spi.ValidationDepth
import org.vaxcer.data.r2dbc.withR2dbcTransaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.reactive.asPublisher
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.function.BiFunction
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class QueryTest {
    private val client = DatabaseClient(mockk<Database>())

    @Test
    fun `a repository flow uses the connection in scope at each collection`() = runBlocking {
        val statement = mockk<Statement> {
            every { bind(0, 42L) } returns this
            every { execute() } returns emptyFlow<Result>().asPublisher()
        }
        val pooled = mockk<Connection> {
            every { createStatement("SELECT $1") } returns statement
            every { close() } returns emptyFlow<Void>().asPublisher()
        }
        val transaction = mockk<Connection> { every { createStatement("SELECT $1") } returns statement }
        val factory = mockk<ConnectionFactory> { every { create() } returns flowOf(pooled).asPublisher() }
        val db = DatabaseClient(mockk<Database> {
            every { dialect } returns Dialect.POSTGRESQL
            every { connections } returns factory
        })
        val query = RepositoryQuery(db, "SELECT :id", "Orders.ids", "id")
        val ids = query.newQuery().bind("id", 42L).mapTo<Long>().flow()
        verify { factory wasNot Called }

        db.withR2dbcTransaction(transaction) { assertEquals(emptyList(), ids.toList()) }
        assertEquals(emptyList(), ids.toList())
        verifySequence {
            transaction.createStatement("SELECT $1")
            statement.bind(0, 42L)
            statement.execute()
            factory.create()
            pooled.createStatement("SELECT $1")
            statement.bind(0, 42L)
            statement.execute()
            pooled.close()
        }
    }

    @Test
    fun `when a repository method and its SQL parameters differ then the diagnostic names the method`() {
        val db = DatabaseClient(mockk<Database> { every { dialect } returns Dialect.POSTGRESQL })
        val owner = "AccountRoles.find"
        val valid = RepositoryQuery(db, "SELECT ':ignored' WHERE x::int = :id OR y = :id", owner, "id")
        check(valid.newQuery() !== valid.newQuery())
        val missing = assertFailsWith<IllegalArgumentException> { RepositoryQuery(db, "SELECT :id", owner) }
        assertContains(missing.message.orEmpty(), owner)
        assertContains(missing.message.orEmpty(), ":id")
        val extra = assertFailsWith<IllegalArgumentException> { RepositoryQuery(db, "SELECT 'unbound'", owner, "unused") }
        assertContains(extra.message.orEmpty(), owner)
        assertContains(extra.message.orEmpty(), ":unused")
    }

    @Test
    fun `list and oneOrNull request their rows once, so no later request can get lost in the driver`() = runBlocking {
        val requests = mutableListOf<Long>()
        val result = mockk<Result> {
            every { map(any<BiFunction<io.r2dbc.spi.Row, RowMetadata, Any>>()) } returns Flux.range(1, 200).cast(Any::class.java).doOnRequest(requests::add)
        }
        val connection = mockk<Connection> { every { createStatement("SELECT 1") } returns mockk { every { execute() } returns Mono.just(result) } }
        val db = DatabaseClient(mockk<Database> { every { dialect } returns Dialect.POSTGRESQL })

        db.withR2dbcTransaction(connection) {
            assertEquals((1..200).toList(), db.sql("SELECT 1").mapTo<Int>().list())
            assertFailsWith<IllegalStateException> { db.sql("SELECT 1").mapTo<Int>().oneOrNull() }
        }

        assertEquals(listOf(Long.MAX_VALUE, 2L), requests)
    }

    @Test
    fun `cancelling a repository flow before the first result releases the borrowed connection`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val statement = mockk<Statement> {
            every { execute() } returns flow<Result> {
                started.complete(Unit)
                awaitCancellation()
            }.asPublisher()
        }
        val connection = mockk<Connection> {
            every { createStatement("SELECT 1") } returns statement
            every { validate(ValidationDepth.REMOTE) } returns Mono.just(true)
            every { close() } returns emptyFlow<Void>().asPublisher()
        }
        val factory = mockk<ConnectionFactory> { every { create() } returns flowOf(connection).asPublisher() }
        val db = DatabaseClient(mockk<Database> {
            every { dialect } returns Dialect.POSTGRESQL
            every { connections } returns factory
            every { cleanupTimeout } returns 5.seconds
        })
        val ids = RepositoryQuery(db, "SELECT 1", "Orders.ids").newQuery().mapTo<Long>().flow()
        val job = launch { ids.toList() }
        started.await()
        job.cancelAndJoin()
        verify(exactly = 1) { connection.close() }
    }

    @Test
    @Suppress("DEPRECATION") // Covers the R2DBC functions until their removal.
    fun `when a session is supplied then reads and writes use it without changing its lifecycle`() = runBlocking {
        val db = DatabaseClient(mockk<Database> { every { dialect } returns Dialect.POSTGRESQL })
        val statement = mockk<Statement> {
            every { bind(0, 42L) } returns this
            every { execute() } returns emptyFlow<Result>().asPublisher()
        }
        val session = mockk<Connection> { every { createStatement("SELECT $1") } returns statement }
        val query = db.sql(session, "SELECT :id").bind("id", 42L)
        assertEquals(emptyList(), query.mapTo<Long>().list())
        assertEquals(0L, query.execute())
        verifySequence {
            repeat(2) {
                session.createStatement("SELECT $1")
                statement.bind(0, 42L)
                statement.execute()
            }
        }

        val other = mockk<Connection>()
        db.withR2dbcTransaction(other) {
            assertFailsWith<IllegalStateException> { query.mapTo<Long>().list() }
        }
        verify { other wasNot Called }
    }

    @Test
    fun `when native markers are bound by index then the driver receives unchanged SQL and individual values`() = runBlocking {
        val sql = "select items[lower_bound:upper_bound], \$1, \$1, \$2, \$3::jsonb, \$4::jsonb, \$5, \$6 from t"
        val tags = arrayOf("one", "two")
        val statement = mockk<Statement> {
            every { bind(any<Int>(), any()) } returns this
            every { bindNull(any<Int>(), any()) } returns this
            every { execute() } returns emptyFlow<Result>().asPublisher()
        }
        val connection = mockk<Connection> { every { createStatement(sql) } returns statement }

        client.withR2dbcTransaction(connection) {
            client.sql(sql)
                .bindNullable<Dialect>(5, null)
                .bindNullable<Int>(4, null)
                .bindNull(3, SqlJson::class)
                .bind(2, SqlJson("null"))
                .bind(1, tags)
                .bindNullable(0, Dialect.POSTGRESQL)
                .execute()
        }

        verifySequence {
            connection.createStatement(sql)
            statement.bindNull(5, String::class.java)
            statement.bindNull(4, Int::class.javaObjectType)
            statement.bindNull(3, String::class.java)
            statement.bind(2, "null")
            statement.bind(1, tags)
            statement.bind(0, "POSTGRESQL")
            statement.execute()
        }
    }

    @Test
    fun `when a query uses both binding styles or a negative index then binding fails`() {
        assertFailsWith<IllegalArgumentException> { client.sql("select :x").bind("x", 1).bindNull(0, Int::class) }
        assertFailsWith<IllegalArgumentException> { client.sql("select ?").bindNullable<Int>(0, null).bind("x", 1) }
        assertFailsWith<IllegalArgumentException> { client.sql("select ?").bind(-1, 1) }
    }
}
