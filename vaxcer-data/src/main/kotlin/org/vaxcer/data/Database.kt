package org.vaxcer.data

import io.r2dbc.pool.ConnectionPool
import io.r2dbc.pool.ConnectionPoolConfiguration
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactories
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.ConnectionFactoryOptions
import io.r2dbc.spi.ValidationDepth
import io.r2dbc.spi.Wrapped
import org.vaxcer.core.ConnectionPoolObserver
import kotlinx.coroutines.reactive.awaitSingle
import kotlinx.coroutines.reactor.ReactorContext
import kotlinx.coroutines.suspendCancellableCoroutine
import org.slf4j.LoggerFactory
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.util.context.Context
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/** Connection pool. The application closes it on shutdown. */
public class Database internal constructor(properties: DatabaseProperties, observer: ConnectionPoolObserver?) : AutoCloseable {
    public constructor(properties: DatabaseProperties) : this(properties, null)

    public val dialect: Dialect

    // TODO: Remove in 1.8.0 or later (#251).
    @Deprecated(
        message = "Use r2dbcConnectionFactory from org.vaxcer.data.r2dbc instead. connectionFactory is scheduled for removal in vaxcer 1.8.0 or later.",
        replaceWith = ReplaceWith("r2dbcConnectionFactory", "org.vaxcer.data.r2dbc.r2dbcConnectionFactory"),
        level = DeprecationLevel.WARNING,
    )
    public val connectionFactory: ConnectionFactory get() = connections

    /** The pool, or a wrapper that reports its use. */
    internal val connections: ConnectionFactory
    private val pool: ConnectionPool
    internal val commitTimeout = properties.commitTimeout

    /** Time for a connection to answer after a failure or cancellation. After that, the pool discards it. */
    internal val cleanupTimeout = 5.seconds

    /** URL for logs that identifies only the connection target. */
    public val displayUrl: String

    init {
        val options = properties.parseUrl()
        val driver = options.getRequiredValue(ConnectionFactoryOptions.DRIVER).toString()
        dialect = Dialect.fromDriver(driver)
        displayUrl = buildString {
            append("r2dbc:$driver:")
            options.getValue(ConnectionFactoryOptions.PROTOCOL)?.let { append(it).append(':') }
            append("//")
            options.getValue(ConnectionFactoryOptions.HOST)?.let { append(it) }
            options.getValue(ConnectionFactoryOptions.PORT)?.let { append(':').append(it) }
            // H2 accepts settings, including credentials, after a semicolon in the database name.
            options.getValue(ConnectionFactoryOptions.DATABASE)?.let { append('/').append(it.toString().substringBefore(';')) }
        }

        val factory = ConnectionFactories.find(options)
            ?: error("No ${dialect.name} R2DBC driver on the classpath. Add the ${DRIVERS[dialect]} dependency")
        val pool = properties.pool
        val configuration = ConnectionPoolConfiguration.builder(factory)
            .name("vaxcer")
            .initialSize(pool.initialSize)
            .maxSize(pool.maxSize)
            .maxIdleTime(pool.maxIdleTime.toJavaDuration())
            .maxAcquireTime(pool.maxAcquireTime.toJavaDuration())
            .apply { pool.validationQuery?.let { validationQuery(it) } }
            // The pool destroys the connection if this function throws. An error signal would let it continue with the release.
            .preRelease { check(!it.isAbandoned()) { "The connection did not answer in time" }; Mono.empty() }
            .apply {
                // The Oracle driver leaves auto-commit off after a transaction ends. A later single write would stay uncommitted.
                // Restore it on allocation because preRelease runs before the pool rolls back an open transaction.
                if (dialect == Dialect.ORACLE) postAllocate { it.setAutoCommit(true) }
            }
            .build()
        this.pool = ConnectionPool(configuration)
        connections = if (observer == null) this.pool else ObservedConnectionFactory(this.pool, observer)
        log.info("Database pool created: {} ({}, max {})", displayUrl, dialect, pool.maxSize)
    }

    override fun close() {
        pool.dispose()
        log.info("Database pool closed: {}", displayUrl)
    }

    private companion object {
        private val log = LoggerFactory.getLogger(Database::class.java)

        private val DRIVERS = mapOf(
            Dialect.POSTGRESQL to "org.postgresql:r2dbc-postgresql",
            Dialect.MYSQL to "io.asyncer:r2dbc-mysql",
            Dialect.MARIADB to "org.mariadb:r2dbc-mariadb",
            Dialect.H2 to "io.r2dbc:r2dbc-h2",
            Dialect.SQLSERVER to "io.r2dbc:r2dbc-mssql",
            Dialect.ORACLE to "com.oracle.database.r2dbc:oracle-r2dbc",
        )
    }
}

/**
 * Validates one pooled connection. Reactor releases it once on success, failure, or cancellation,
 * even when cancellation arrives while the pool hands it over. A cancelled caller does not wait for the release.
 */
internal suspend fun Database.validateConnection(): Boolean =
    Mono.usingWhen(connections.create(), { Mono.from(it.validate(ValidationDepth.REMOTE)) }, Connection::close).awaitSingle()

/** Connections that may still wait for the database. Includes wrapped connections because the pool releases the physical one. */
private val abandonedConnections = ConnectionMarks()

/** Connections with a query that stopped before its end. The caller can handle that failure before the release. */
private val interruptedConnections = ConnectionMarks()

private fun Any.withWrapped() = generateSequence(this) { (it as? Wrapped<*>)?.unwrap() }

/** Keeps this connection out of the pool after its owner releases it. */
internal fun Connection.abandon() {
    withWrapped().forEach(abandonedConnections::add)
}

internal fun Connection.isAbandoned(): Boolean = this in abandonedConnections

/** Makes the release wait until this connection answers. */
internal fun Connection.markInterrupted() = interruptedConnections.add(this)

internal fun Connection.isInterrupted(): Boolean = this in interruptedConnections

/** Call this before the release because the pool lends the same physical connection again. */
internal fun Connection.clearInterruption() = interruptedConnections.remove(this)

/** Marks connections by identity without keeping them in memory. */
private class ConnectionMarks {
    private val entries = CopyOnWriteArrayList<WeakReference<Any>>()

    fun add(connection: Any) {
        if (connection !in this) entries += WeakReference(connection)
    }

    fun remove(connection: Any) {
        entries.removeIf { entry -> connection.withWrapped().any { it === entry.get() } }
    }

    /** Also checks the wrapped connections because a caller can work on an unwrapped one. */
    operator fun contains(connection: Any): Boolean {
        // Every transaction and pool release runs this lookup, so drop collected entries here.
        entries.removeIf { it.get() == null }
        return entries.any { entry -> connection.withWrapped().any { it === entry.get() } }
    }
}

/** Transfers a pooled connection to the caller, or returns it to the pool if cancellation wins the handoff. */
internal suspend fun ConnectionFactory.borrowConnection(): Connection = suspendCancellableCoroutine { waiting ->
    val reactorContext = waiting.context[ReactorContext]?.context ?: Context.empty()
    fun release(connection: Connection) {
        Mono.defer { Mono.from(connection.close()) }.contextWrite(reactorContext).subscribe({}, { failure ->
            LoggerFactory.getLogger(Database::class.java).warn("Failed to return an undelivered connection", failure)
        })
    }
    val subscriber = object : BaseSubscriber<Connection>() {
        override fun currentContext(): Context = reactorContext

        override fun hookOnNext(value: Connection) {
            waiting.resume(value) { _, unused, _ -> release(unused) }
        }

        override fun hookOnError(throwable: Throwable) = waiting.resumeWithException(throwable)
    }
    waiting.invokeOnCancellation { subscriber.cancel() }
    // single holds the connection until the factory completes. It can also discard it before delivery.
    Flux.from(create()).single().doOnDiscard(Connection::class.java, ::release).subscribe(subscriber)
}
