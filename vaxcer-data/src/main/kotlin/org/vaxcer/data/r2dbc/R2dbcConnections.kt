package org.vaxcer.data.r2dbc

import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import kotlinx.coroutines.CoroutineScope
import org.vaxcer.core.PendingEvents
import org.vaxcer.data.Database
import org.vaxcer.data.DatabaseClient

/**
 * Connection pool for another R2DBC library. A connection from it does not join a transaction of [DatabaseClient].
 * Whoever opens the connection must close it.
 */
public val Database.r2dbcConnectionFactory: ConnectionFactory get() = connections

/**
 * Returns the connection of the active transaction on this database in the current coroutine, or `null` without a transaction.
 * Pass it to another R2DBC library to include its work. That library must not commit, roll back, or close the connection.
 */
public suspend fun DatabaseClient.currentR2dbcConnection(): Connection? = boundConnection()

/**
 * Includes the queries of [block] in a transaction that another R2DBC library already started on [connection].
 * That library must commit or roll back, and release [connection].
 * Calls that join the transaction record `AFTER_COMMIT` events into the [PendingEvents] of the context that binds it.
 */
public suspend fun <T> DatabaseClient.withR2dbcTransaction(connection: Connection, block: suspend CoroutineScope.() -> T): T =
    bindTransaction(connection, block)
