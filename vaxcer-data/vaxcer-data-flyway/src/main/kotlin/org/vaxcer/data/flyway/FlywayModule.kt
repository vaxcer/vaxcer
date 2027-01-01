package org.vaxcer.data.flyway

import io.r2dbc.spi.ConnectionFactoryOptions
import io.r2dbc.spi.Option
import org.vaxcer.core.VaxcerModule
import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.core.container.VaxelDefinition
import org.vaxcer.data.DatabaseProperties
import org.flywaydb.core.Flyway
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder

/** Applies Flyway migrations during container startup when `vaxcer.data.flyway.enabled` is true. */
public class FlywayModule : VaxcerModule {
    override val name: String = "data-flyway"

    override fun configure(container: VaxelContainer) {
        val environment = container.environment
        if (environment.property<Boolean>("vaxcer.data.flyway.enabled") != true) return
        container.register(VaxelDefinition("flyway", Flyway::class, source = "vaxcer-data-flyway") {
            val settings = environment.bind<FlywayProperties>("vaxcer.data.flyway")
            val datasource = environment["vaxcer.data.datasource.url"]?.let {
                environment.bind<DatabaseProperties>("vaxcer.data.datasource")
            }
            val options = datasource?.driverOptions()
            Flyway.configure().apply {
                dataSource(
                    settings.resolveJdbcUrl(datasource?.url, options),
                    settings.username ?: options?.getValue(ConnectionFactoryOptions.USER)?.toString(),
                    settings.password ?: options?.getValue(ConnectionFactoryOptions.PASSWORD)?.toString(),
                )
                settings.defaultSchema?.let { defaultSchema(it) }
                settings.locations?.let {
                    require(it.isNotEmpty() && it.none(String::isBlank)) { "Specify at least one nonblank Flyway location" }
                    locations(*it.toTypedArray())
                }
            }.load().also { it.migrate() }
        })
    }
}

/** Parses the datasource URL and applies the configured username and password over URL credentials. */
internal fun DatabaseProperties.driverOptions(): ConnectionFactoryOptions {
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

internal class FlywayProperties(
    val jdbcUrl: String? = null,
    val username: String? = null,
    val password: String? = null,
    val defaultSchema: String? = null,
    val locations: List<String>? = null,
) {
    fun resolveJdbcUrl(datasourceUrl: String?, options: ConnectionFactoryOptions?): String {
        if (jdbcUrl != null) {
            require(jdbcUrl.startsWith("jdbc:")) { "vaxcer.data.flyway.jdbc-url must be a JDBC URL" }
            return jdbcUrl
        }
        require(datasourceUrl != null && options != null) { "Set vaxcer.data.datasource.url or vaxcer.data.flyway.jdbc-url to run Flyway" }
        if (H2_URL.matches(datasourceUrl)) return h2JdbcUrl(options)
        // JDBC drivers have their own TLS, failover, and query options. Translate only a plain network URL.
        val target = try {
            URI(datasourceUrl.substringAfter(':'))
        } catch (_: URISyntaxException) {
            null
        }
        require((datasourceUrl.startsWith("r2dbc:") || datasourceUrl.startsWith("jdbc:")) && target != null &&
            target.scheme in setOf("postgresql", "mysql", "mariadb", "sqlserver", "mssql", "oracle") && target.host != null &&
            target.rawQuery == null && target.rawFragment == null) {
            "Set vaxcer.data.flyway.jdbc-url explicitly for datasource URLs with driver-specific syntax or options"
        }
        val database = options.getValue(ConnectionFactoryOptions.DATABASE)?.toString()
            ?: if (target.scheme == "postgresql") options.getValue(ConnectionFactoryOptions.USER)?.toString().orEmpty() else ""
        val server = target.rawAuthority.substringAfterLast('@')
        return when (target.scheme) {
            "sqlserver", "mssql" -> {
                val sameLogin = username == null || username == options.getValue(ConnectionFactoryOptions.USER)?.toString()
                require(database.isNotEmpty() || sameLogin) {
                    "Add the database name to the datasource URL or set vaxcer.data.flyway.jdbc-url. SQL Server logins can have different default databases"
                }
                // The JDBC driver accepts an IPv6 address only as a property.
                val address = target.host.removeSurrounding("[", "]")
                val location = when {
                    address == target.host -> server
                    target.port < 0 -> ";serverName=$address"
                    else -> ";serverName=$address;portNumber=${target.port}"
                }
                "jdbc:sqlserver://$location" + if (database.isEmpty()) "" else ";databaseName={${database.replace("}", "}}")}}"
            }
            "oracle" -> "jdbc:oracle:thin:@//$server/$database"
            "mariadb" -> {
                // MariaDB Connector/J reads the database name verbatim, up to the first '?'.
                require('?' !in database) { "Set vaxcer.data.flyway.jdbc-url explicitly for a MariaDB database name containing '?'" }
                "jdbc:mariadb://$server/$database"
            }
            // PostgreSQL and MySQL JDBC drivers decode the path with form URL encoding.
            else -> "jdbc:${target.scheme}://$server/${URLEncoder.encode(database, Charsets.UTF_8).replace("+", "%20")}"
        }
    }

    /** The H2 JDBC and R2DBC drivers run the same engine, so its settings apply to both. */
    private fun h2JdbcUrl(options: ConnectionFactoryOptions): String {
        val protocol = options.getRequiredValue(ConnectionFactoryOptions.PROTOCOL)
        val settings = options.getValue(Option.valueOf<String>("options"))?.let { ";$it" }.orEmpty()
        val url = "jdbc:h2:$protocol:${options.getRequiredValue(ConnectionFactoryOptions.DATABASE)}$settings"
        require(protocol != "mem" || url.split(';').any { it.equals("DB_CLOSE_DELAY=-1", ignoreCase = true) }) {
            "Set DB_CLOSE_DELAY=-1 in the options of the H2 datasource URL. Otherwise, H2 can delete the in-memory database after the migration connection closes"
        }
        return url
    }

    private companion object {
        val H2_URL = Regex("r2dbc:h2:(mem|file):///[^?#]+(\\?options=[^&#]*)?")
    }
}
