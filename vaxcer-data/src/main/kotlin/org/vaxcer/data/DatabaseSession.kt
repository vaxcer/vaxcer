package org.vaxcer.data

import io.r2dbc.spi.Connection
import kotlinx.coroutines.CoroutineScope

/**
 * One database connection for several queries and transactions, for example while you hold a session lock.
 * Get a session from [DatabaseClient.withSession] and use it sequentially. It fails after that block returns.
 */
public class DatabaseSession internal constructor(private val client: DatabaseClient, private val connection: Connection) {
    @Volatile
    private var closed = false

    /** Runs SQL on the connection of this session. Consume results before the session ends. */
    public fun sql(sql: String): Query = Query(client, sql, this)

    /**
     * Runs a transaction on the connection of this session. Like [DatabaseClient.transactional], it commits or rolls back,
     * and it joins a transaction that is already active on this connection. You can use the session again afterwards.
     * `AFTER_COMMIT` event listeners run after the commit while the session still holds the connection.
     *
     * If the database does not answer the commit in time, does not finish the rollback within 5 seconds, or has not started
     * the transaction when the call is cancelled, the session fails from then on. The client discards its connection.
     */
    public suspend fun <T> transactional(
        isolation: TransactionIsolation? = null,
        readOnly: Boolean = false,
        block: suspend CoroutineScope.() -> T,
    ): T = client.transactionOn(connection(), isolation?.toR2dbc(), readOnly, ConnectionOwner.SESSION, block)

    /** Returns the connection for one query or transaction. */
    internal fun connection(): Connection {
        check(!closed) { "The session has ended. Use it only inside the withSession block" }
        // A command can still run on this connection, so the next one could become part of an unfinished transaction.
        check(!connection.isAbandoned()) { "The session cannot continue because the state of its connection is unknown. Open a new session" }
        return connection
    }

    internal fun close() {
        closed = true
    }
}
