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
import kotlin.time.toJavaDuration

/** Connection pool. The application closes it on shutdown. */
public class Database internal constructor(properties: DatabaseProperties, observer: ConnectionPoolObserver?) : AutoCloseable {
    public constructor(properties: DatabaseProperties) : this(properties, null)

    public val dialect: Dialect
    public val connectionFactory: ConnectionFactory
    private val pool: ConnectionPool
    internal val commitTimeout = properties.commitTimeout

    /** URL for logs that identifies only the connection target. */
    public val displayUrl: String

    init {
        val options = properties.connectionOptions()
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
            .preRelease { check(!it.isAbandoned()) { "The commit outcome is unknown" }; Mono.empty() }
            .apply {
                // The Oracle driver leaves auto-commit off after a transaction ends. A later single write would stay uncommitted.
                // Restore it on allocation because preRelease runs before the pool rolls back an open transaction.
                if (dialect == Dialect.ORACLE) postAllocate { it.setAutoCommit(true) }
            }
            .build()
        this.pool = ConnectionPool(configuration)
        connectionFactory = if (observer == null) this.pool else ObservedConnectionFactory(this.pool, observer)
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
    Mono.usingWhen(connectionFactory.create(), { Mono.from(it.validate(ValidationDepth.REMOTE)) }, Connection::close).awaitSingle()

/** Connections with an unacknowledged commit. Includes wrapped connections because the pool releases the physical one. */
private val abandonedConnections = CopyOnWriteArrayList<WeakReference<Any>>()

/** Keeps this connection out of the pool after its owner releases it. */
internal fun Connection.abandon() {
    abandonedConnections.removeIf { it.get() == null }
    generateSequence<Any>(this) { (it as? Wrapped<*>)?.unwrap() }.forEach { abandonedConnections += WeakReference(it) }
}

internal fun Connection.isAbandoned(): Boolean = abandonedConnections.any { it.get() === this }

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
