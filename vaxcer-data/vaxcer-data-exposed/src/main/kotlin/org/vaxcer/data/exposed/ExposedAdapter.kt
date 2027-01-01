package org.vaxcer.data.exposed

import org.vaxcer.core.PendingEvents
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.Dialect
import org.vaxcer.data.r2dbc.r2dbcConnectionFactory
import org.vaxcer.data.r2dbc.withR2dbcTransaction
import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.MariaDBDialect
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.OracleDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLServerDialect
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabaseConfig
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.statements.SuspendStatementInterceptor
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.currentOrNull
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.transactions.transactionManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext

/** Exposed on the application's R2DBC pool. Use [transaction] to include Vaxcer queries. */
public class ExposedAdapter(
    private val client: DatabaseClient,
    configure: R2dbcDatabaseConfig.Builder.() -> Unit = {},
) : AutoCloseable {
    public val database: R2dbcDatabase = R2dbcDatabase.connect(
        connectionFactory = client.database.r2dbcConnectionFactory,
        databaseConfig = R2dbcDatabaseConfig {
            explicitDialect = when (client.dialect) {
                Dialect.POSTGRESQL -> PostgreSQLDialect()
                Dialect.MYSQL -> MysqlDialect()
                Dialect.MARIADB -> MariaDBDialect()
                Dialect.H2 -> H2Dialect()
                Dialect.SQLSERVER -> SQLServerDialect()
                Dialect.ORACLE -> OracleDialect()
            }
            defaultMaxAttempts = 1
            configure()
        },
    )

    /**
     * Starts an Exposed transaction and binds its active driver connection to the client.
     *
     * `AFTER_COMMIT` event listeners run after the outermost Exposed commit, and this call waits for them.
     * Events published with the writes that a rollback undoes, including a rollback to a savepoint, are discarded.
     * Events covered by an explicit `commit()` run even if the block then fails.
     * After an explicit `commit()` or `rollback()` of the outermost transaction, Exposed commits each later write on its own,
     * so the events published after it also run if the block then fails.
     */
    public suspend fun <T> transaction(block: suspend R2dbcTransaction.() -> T): T {
        check(!client.isInTransaction() || database.transactionManager.currentOrNull() != null) {
            "Start ExposedAdapter.transaction before opening a transaction with another owner"
        }
        val outer = database.transactionManager.currentOrNull()
        // Created before Exposed installs its context, so listeners cannot join this transaction.
        val events = PendingEvents(currentCoroutineContext())
        val committed = PendingEvents(currentCoroutineContext())
        val outcome = runCatching {
            suspendTransaction(db = database) {
                // Preparing a statement exposes the active driver connection without executing SQL or subscribing to the pool again.
                val connection = connection().prepareStatement("SELECT 1", returnKeys = false).connection
                // A savepoint or a reused outer transaction joins the binding and records into its events.
                withContext(if (outer == null) events else EmptyCoroutineContext) {
                    client.withR2dbcTransaction(connection) {
                        val bound = currentCoroutineContext()[PendingEvents]
                        if (this@suspendTransaction !== outer && bound != null) track(this@suspendTransaction, bound, committed)
                        block(this@suspendTransaction)
                    }
                }
            }
        }
        val listeners = committed.start()
        outcome.onSuccess { listeners.join() }
        return outcome.getOrThrow()
    }

    /** Exposed reports commits and rollbacks per transaction object, so each object discards only the events published in it. */
    private fun track(transaction: R2dbcTransaction, events: PendingEvents, committed: PendingEvents) {
        val mark = events.mark()
        transaction.registerInterceptor(object : SuspendStatementInterceptor {
            // Exposed begins the driver transaction only once. After a top-level commit or rollback, the driver
            // auto-commits each statement, so a later rollback undoes nothing.
            private var autoCommit = false

            // A nested commit only releases a savepoint, so its events wait for the outer commit.
            override suspend fun afterCommit(transaction: R2dbcTransaction) {
                if (transaction.outerTransaction != null) return
                events.moveTo(committed)
                autoCommit = true
            }

            override suspend fun afterRollback(transaction: R2dbcTransaction) {
                if (autoCommit) events.moveTo(committed) else events.discard(mark)
                autoCommit = transaction.outerTransaction == null
            }
        })
    }

    override fun close() {
        TransactionManager.closeAndUnregister(database)
    }
}
