package org.vaxcer.data.komapper

import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.Wrapped
import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPhase
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.data.Database
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.DatabaseProperties
import org.vaxcer.data.PoolProperties
import org.vaxcer.data.r2dbc.r2dbcConnectionFactory
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.komapper.r2dbc.DefaultR2dbcDatabaseConfig
import org.komapper.r2dbc.R2dbcDialects
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

data class Saved(val name: String)

class SavedListener(val names: MutableList<String>) {
    @EventListener(phase = EventPhase.AFTER_COMMIT)
    fun saved(event: Saved) {
        names += event.name
    }
}

/** Calls [onStep] when the driver acknowledges a commit and when Komapper releases the connection. */
private class ObservedPool(private val pool: ConnectionFactory, private val onStep: (String) -> Unit) :
    ConnectionFactory by pool, Wrapped<ConnectionFactory> {
    override fun unwrap(): ConnectionFactory = pool

    override fun create(): Publisher<out Connection> = Mono.from(pool.create()).map { connection ->
        object : Connection by connection {
            override fun commitTransaction(): Publisher<Void> =
                Mono.from(connection.commitTransaction()).doOnSuccess { onStep("commit") }

            override fun close(): Publisher<Void> = Mono.defer {
                onStep("release")
                Mono.from(connection.close())
            }
        }
    }
}

class KomapperAdapterTest {
    // One connection, so a transaction that keeps it makes the next query fail.
    private val database = Database(
        DatabaseProperties(
            "r2dbc:h2:mem:///${UUID.randomUUID()};DB_CLOSE_DELAY=-1",
            pool = PoolProperties(initialSize = 1, maxSize = 1, maxAcquireTime = 1.seconds),
        ),
    )
    private val client = DatabaseClient(database)
    private val komapper = KomapperAdapter(client)
    private val listener = SavedListener(Collections.synchronizedList(mutableListOf()))
    private val container = VaxelContainer().apply {
        registerInstance("savedListener", listener)
        refresh()
    }
    private val events = container.get<EventPublisher>()

    init {
        runBlocking { client.sql("create table saved (id int auto_increment primary key, name varchar(50))").execute() }
    }

    @AfterEach
    fun close() {
        container.close()
        database.close()
    }

    private suspend fun save(name: String) {
        client.sql("insert into saved (name) values (:name)").bind("name", name).execute()
        events.publish(Saved(name))
    }

    private suspend fun rows(): List<String> = client.sql("select name from saved order by id").mapTo<String>().list()

    @Test
    fun `when the outer transaction commits then events from joined calls run once after it`() = runBlocking {
        komapper.transaction {
            save("outer")
            komapper.transaction { save("joined") }
            assertEquals(emptyList(), listener.names)
        }

        assertEquals(listOf("outer", "joined"), rows())
        assertEquals(listOf("outer", "joined"), listener.names)
    }

    @Test
    fun `when the block fails then no listener runs`() = runBlocking {
        assertFailsWith<IllegalStateException> {
            komapper.transaction {
                save("failed")
                error("Work failed")
            }
        }

        assertEquals(emptyList(), rows())
        assertEquals(emptyList(), listener.names)
    }

    @Test
    fun `when a joined call marks the transaction rollback-only then its events are discarded`() = runBlocking {
        val result = komapper.transaction {
            save("outer")
            komapper.transaction {
                save("joined")
                withTransaction { it.setRollbackOnly() }
            }
            "returned"
        }

        assertEquals("returned", result)
        assertEquals(emptyList(), rows())
        assertEquals(emptyList(), listener.names)
    }

    @ParameterizedTest
    @CsvSource("block, ''", "commit, saved", "release, saved")
    fun `when the caller is cancelled then the connection returns to the pool and listeners match the saved row`(
        step: String,
        expected: String,
    ) = runBlocking {
        lateinit var caller: Job
        val pool = ObservedPool(database.r2dbcConnectionFactory) { if (it == step) caller.cancel() }
        val observed = KomapperAdapter(client, DefaultR2dbcDatabaseConfig(pool, R2dbcDialects.get(client.dialect.driver)))
        caller = launch(start = CoroutineStart.LAZY) {
            observed.transaction {
                save("saved")
                if (step == "block") caller.cancel()
            }
        }
        caller.join()
        container.awaitAfterCommitListeners()

        assertTrue(caller.isCancelled)
        val saved = listOf(expected).filter { it.isNotEmpty() }
        assertEquals(saved, rows())
        assertEquals(saved, listener.names)
    }

    @Test
    fun `when the caller is cancelled while it waits for a connection then it returns before the pool gives up`() = runBlocking {
        client.withConnection {
            // A call that waits for the pool throws R2dbcTimeoutException instead.
            assertNull(withTimeoutOrNull(100.milliseconds) { komapper.transaction { save("late") } })
        }

        assertEquals(emptyList(), rows())
        assertEquals(emptyList(), listener.names)
    }

    @Test
    fun `when the caller has no Job then the transaction still commits`() = runBlocking {
        // A suspend main function also starts without a Job.
        val finished = CompletableFuture<Result<Unit>>()
        val call: suspend () -> Unit = { komapper.transaction { save("saved") } }
        call.startCoroutine(Continuation(EmptyCoroutineContext) { finished.complete(it) })
        finished.get(5, TimeUnit.SECONDS).getOrThrow()

        assertEquals(listOf("saved"), rows())
        assertEquals(listOf("saved"), listener.names)
    }
}
