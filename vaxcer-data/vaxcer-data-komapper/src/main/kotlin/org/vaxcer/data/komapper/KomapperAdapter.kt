package org.vaxcer.data.komapper

import io.r2dbc.spi.Wrapped
import org.vaxcer.core.PendingEvents
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.r2dbc.r2dbcConnectionFactory
import org.vaxcer.data.r2dbc.withR2dbcTransaction
import org.komapper.r2dbc.DefaultR2dbcDatabaseConfig
import org.komapper.r2dbc.R2dbcDatabase
import org.komapper.r2dbc.R2dbcDatabaseConfig
import org.komapper.r2dbc.R2dbcDialects
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext

/** Komapper on the application's R2DBC pool. Use [transaction] to include Vaxcer queries. */
public class KomapperAdapter(
    private val client: DatabaseClient,
    config: R2dbcDatabaseConfig = DefaultR2dbcDatabaseConfig(
        client.database.r2dbcConnectionFactory,
        R2dbcDialects.get(client.dialect.driver),
    ),
) {
    public val database: R2dbcDatabase = R2dbcDatabase(config)

    /**
     * Starts a Komapper transaction and binds its active driver connection to the client.
     *
     * `AFTER_COMMIT` event listeners run after the outermost Komapper commit, and this call waits for them.
     * A transaction marked rollback-only discards its events.
     *
     * Cancellation before [block] starts ends the call right away, and the connection returns to the pool in the background.
     * Cancellation in [block] rolls back. It does not interrupt a commit or a rollback, and the call waits for them.
     * After a successful commit, the listeners run even if the caller is cancelled. A cancelled caller does not wait for them.
     */
    public suspend fun <T> transaction(block: suspend R2dbcDatabase.() -> T): T {
        val session = database.config.session
        val pool = client.database.r2dbcConnectionFactory
        val factory = session.connectionFactory
        check(factory === pool || (factory as? Wrapped<*>)?.unwrap(pool.javaClass) === pool) {
            "A shared Komapper transaction requires a session backed by the Vaxcer connection pool"
        }
        check(!client.isInTransaction() || session.coroutineTransactionOperator.isActive()) {
            "Start KomapperAdapter.transaction before opening a transaction with another owner"
        }
        val caller = currentCoroutineContext()
        caller.ensureActive()
        // A joined call records into the events of the transaction that will commit.
        val events = if (session.coroutineTransactionOperator.isActive()) null else PendingEvents(caller)
        val blockStarted = AtomicBoolean()
        // Komapper cannot release its connection in a cancelled coroutine, so only the block follows the caller's cancellation.
        val transaction = CoroutineScope(caller + Job()).async(start = CoroutineStart.UNDISPATCHED) {
            val result = database.withTransaction { transaction ->
                val result = withContext((caller[Job] ?: EmptyCoroutineContext) + (events ?: EmptyCoroutineContext)) {
                    blockStarted.set(true)
                    session.useConnection { connection ->
                        client.withR2dbcTransaction(connection) { database.block() }
                    }
                }
                // Komapper rolls back a rollback-only transaction and still returns the result.
                if (transaction.isRollbackOnly()) events?.discard()
                result
            }
            result to events?.start()
        }
        val (result, listeners) = try {
            transaction.await()
        } catch (cancelled: CancellationException) {
            // Before the block starts, there is nothing to undo, so do not wait for the pool or BEGIN.
            // The transaction coroutine still releases the connection, and the block does not run.
            if (blockStarted.get()) withContext(NonCancellable) { transaction.join() }
            throw cancelled
        }
        listeners?.join()
        return result
    }
}
