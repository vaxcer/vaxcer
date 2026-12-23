package org.vaxcer.data.komapper

import io.r2dbc.spi.Wrapped
import org.vaxcer.core.PendingEvents
import org.vaxcer.data.DatabaseClient
import org.komapper.r2dbc.DefaultR2dbcDatabaseConfig
import org.komapper.r2dbc.R2dbcDatabase
import org.komapper.r2dbc.R2dbcDatabaseConfig
import org.komapper.r2dbc.R2dbcDialects
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext

/** Komapper on the application's R2DBC pool. Use [transaction] to include Vaxcer queries. */
public class KomapperAdapter(
    private val client: DatabaseClient,
    config: R2dbcDatabaseConfig = DefaultR2dbcDatabaseConfig(
        client.database.connectionFactory,
        R2dbcDialects.get(client.dialect.driver),
    ),
) {
    public val database: R2dbcDatabase = R2dbcDatabase(config)

    /**
     * Starts a Komapper transaction and binds its active driver connection to the client.
     *
     * `AFTER_COMMIT` event listeners run after the outermost Komapper commit, and this call waits for them.
     * A transaction marked rollback-only discards its events.
     */
    public suspend fun <T> transaction(block: suspend R2dbcDatabase.() -> T): T {
        val session = database.config.session
        val pool = client.database.connectionFactory
        val factory = session.connectionFactory
        check(factory === pool || (factory as? Wrapped<*>)?.unwrap(pool.javaClass) === pool) {
            "A shared Komapper transaction requires a session backed by the Vaxcer connection pool"
        }
        check(client.currentTransactionConnection() == null || session.coroutineTransactionOperator.isActive()) {
            "Start KomapperAdapter.transaction before opening a transaction with another owner"
        }
        // A joined call records into the events of the transaction that will commit.
        val events = if (session.coroutineTransactionOperator.isActive()) null else PendingEvents(currentCoroutineContext())
        val result = database.withTransaction { transaction ->
            val result = withContext(events ?: EmptyCoroutineContext) {
                session.useConnection { connection ->
                    client.withTransactionConnection(connection) { database.block() }
                }
            }
            // Komapper rolls back a rollback-only transaction and still returns the result.
            if (transaction.isRollbackOnly()) events?.discard()
            result
        }
        events?.start()?.join()
        return result
    }
}
