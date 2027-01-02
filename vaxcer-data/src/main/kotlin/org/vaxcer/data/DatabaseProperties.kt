package org.vaxcer.data

import io.r2dbc.spi.ConnectionFactoryOptions
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Configuration under `vaxcer.data.datasource.*`.
 * ```toml
 * [vaxcer.data.datasource]
 * url = "r2dbc:postgresql://localhost:5432/app"   # A jdbc: URL also works.
 * username = "app"
 * password = "${DB_PASSWORD}"
 *
 * [vaxcer.data.datasource.pool]
 * max-size = 20
 * ```
 */
public data class DatabaseProperties(
    val url: String,
    val username: String? = null,
    val password: String? = null,
    val pool: PoolProperties = PoolProperties(),
    /** Checks the connection on startup and aborts startup if the check fails. */
    val failFast: Boolean = true,
    /** Maximum time [DatabaseClient] waits for a commit acknowledgment. If omitted, the wait has no limit. */
    val commitTimeout: Duration? = null,
) {
    init {
        require(commitTimeout == null || commitTimeout.isPositive() && commitTimeout.isFinite()) {
            "vaxcer.data.datasource.commit-timeout must be positive and finite"
        }
    }

    /** Parses the datasource URL and applies the configured username and password over URL credentials. */
    // TODO: Remove in 1.8.0 or later (#251).
    @Deprecated(
        message = "connectionOptions has no replacement. It is scheduled for removal in vaxcer 1.8.0 or later.",
        level = DeprecationLevel.WARNING,
    )
    public fun connectionOptions(): ConnectionFactoryOptions = parseUrl()

    internal fun parseUrl(): ConnectionFactoryOptions {
        val normalized = if (url.startsWith("jdbc:")) "r2dbc:" + url.removePrefix("jdbc:") else url
        return try {
            ConnectionFactoryOptions.parse(normalized).mutate().apply {
                username?.let { option(ConnectionFactoryOptions.USER, it) }
                password?.let { option(ConnectionFactoryOptions.PASSWORD, it) }
            }.build()
        } catch (_: IllegalArgumentException) {
            // Parser exceptions can include URL credentials.
            throw IllegalArgumentException("Invalid vaxcer.data.datasource.url (example: r2dbc:postgresql://localhost:5432/app)")
        }
    }
}

public data class PoolProperties(
    val initialSize: Int = 2,
    val maxSize: Int = 10,
    val maxIdleTime: Duration = 30.minutes,
    /** Maximum time to wait for a connection from the pool. */
    val maxAcquireTime: Duration = 5.seconds,
    /** Query to run when acquiring a connection. If omitted, the pool uses driver validation. */
    val validationQuery: String? = null,
)
