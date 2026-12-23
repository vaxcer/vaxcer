package org.vaxcer.data.exposed

import io.r2dbc.spi.R2dbcTransientResourceException
import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPhase
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.data.Database
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.DatabaseProperties
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.util.Collections
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

data class Saved(val name: String)

class SavedListener(val names: MutableList<String>) {
    @EventListener(phase = EventPhase.AFTER_COMMIT)
    fun saved(event: Saved) {
        names += event.name
    }
}

class ExposedAdapterTest {
    private val database = Database(DatabaseProperties("r2dbc:h2:mem:///${UUID.randomUUID()};DB_CLOSE_DELAY=-1"))
    private val client = DatabaseClient(database)
    private val listener = SavedListener(Collections.synchronizedList(mutableListOf()))
    private val container = VaxelContainer().apply {
        registerInstance("savedListener", listener)
        refresh()
    }
    private val events = container.get<EventPublisher>()

    @AfterEach
    fun close() {
        container.close()
        database.close()
    }

    private fun adapter(nested: Boolean = false, attempts: Int = 1) = ExposedAdapter(client) {
        useNestedTransactions = nested
        defaultMaxAttempts = attempts
    }

    private suspend fun save(name: String) {
        client.sql("insert into saved (name) values (:name)").bind("name", name).execute()
        events.publish(Saved(name))
    }

    private suspend fun rows(): List<String> = client.sql("select name from saved order by id").mapTo<String>().list()

    private fun createTable() = runBlocking {
        client.sql("create table saved (id int auto_increment primary key, name varchar(50))").execute()
    }

    @ParameterizedTest(name = "nested={0}, inner block {1}")
    @CsvSource(
        "true, rollback, 'outer-before,outer-after'",
        "true, r2dbc, 'outer-before,outer-after'",
        "true, other, 'outer-before,outer-after'",
        "false, rollback, 'outer-after'",
        "false, r2dbc, 'outer-after'",
        "false, other, 'outer-before,inner,outer-after'",
    )
    fun `when an inner block rolls back or fails then listeners match the surviving rows`(nested: Boolean, ending: String, expected: String) = runBlocking {
        createTable()
        val exposed = adapter(nested)
        exposed.transaction {
            save("outer-before")
            runCatching {
                exposed.transaction {
                    save("inner")
                    when (ending) {
                        "rollback" -> rollback()
                        "r2dbc" -> throw R2dbcTransientResourceException("Lost connection")
                        else -> throw IllegalStateException("Inner work failed")
                    }
                }
            }
            save("outer-after")
        }

        assertEquals(expected.split(','), rows())
        assertEquals(expected.split(','), listener.names)
    }

    @Test
    fun `when the outer block rolls back and continues then only later events run`() = runBlocking {
        createTable()
        adapter().transaction {
            save("discarded")
            rollback()
            save("kept")
        }

        assertEquals(listOf("kept"), rows())
        assertEquals(listOf("kept"), listener.names)
    }

    @ParameterizedTest(name = "explicit {0}")
    @CsvSource("commit, 'before,after'", "rollback, 'after'")
    fun `when the block fails after an explicit commit or rollback then listeners match the auto-committed rows`(call: String, expected: String) = runBlocking {
        createTable()
        assertFailsWith<IllegalStateException> {
            adapter().transaction {
                save("before")
                if (call == "commit") commit() else rollback()
                save("after")
                error("Work failed")
            }
        }

        // A failed block does not wait for the listeners.
        withTimeout(5.seconds) { while (listener.names.size < expected.split(',').size) yield() }
        assertEquals(expected.split(','), rows())
        assertEquals(expected.split(','), listener.names)
    }

    @Test
    fun `when Exposed retries the block then committed and final attempt events run once`() = runBlocking {
        createTable()
        var attempt = 0
        adapter(attempts = 2).transaction {
            attempt++
            save("attempt-$attempt")
            if (attempt == 1) {
                commit()
                throw R2dbcTransientResourceException("Deadlock")
            }
        }

        assertEquals(listOf("attempt-1", "attempt-2"), rows())
        assertEquals(listOf("attempt-1", "attempt-2"), listener.names)
    }
}
