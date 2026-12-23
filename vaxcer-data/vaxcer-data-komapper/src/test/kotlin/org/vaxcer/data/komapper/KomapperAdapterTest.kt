package org.vaxcer.data.komapper

import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPhase
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.data.Database
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.DatabaseProperties
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

data class Saved(val name: String)

class SavedListener(val names: MutableList<String>) {
    @EventListener(phase = EventPhase.AFTER_COMMIT)
    fun saved(event: Saved) {
        names += event.name
    }
}

class KomapperAdapterTest {
    private val database = Database(DatabaseProperties("r2dbc:h2:mem:///${UUID.randomUUID()};DB_CLOSE_DELAY=-1"))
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
}
