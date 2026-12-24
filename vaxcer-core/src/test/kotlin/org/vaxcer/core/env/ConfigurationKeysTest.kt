package org.vaxcer.core.env

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConfigurationKeysTest {
    private val keys = ConfigurationKeys(listOf(
        "vaxcer.health.enabled", "vaxcer.data.datasource.url", "vaxcer.server.max-content-length",
        "payment.labels", "payment.tags", "payment.regions.*.servers[].host-name",
    ))

    @Test
    fun `a typo identifies the source and suggests the closest sibling`() {
        assertEquals(
            "Unknown property 'vaxcer.health.enabld' in classpath:application.toml. Did you mean 'vaxcer.health.enabled'?",
            keys.warning("vaxcer.health.enabld", "classpath:application.toml"),
        )
        assertEquals(
            "Unknown property 'vaxcer.data.datasource.urll' in system properties. Did you mean 'vaxcer.data.datasource.url'?",
            keys.warning("vaxcer.data.datasource.urll", "system properties"),
        )
    }

    @Test
    fun `a group correction requires a unique match and a complete declared path`() {
        val groups = ConfigurationKeys(listOf(
            "app.server.access-log.enabled", "app.server.host.name", "app.server.post.name",
        ))
        assertEquals(
            "Unknown property 'app.server.acess-log.enabled' in file. Did you mean 'app.server.access-log.enabled'?",
            groups.warning("app.server.acess-log.enabled", "file"),
        )
        assertNull(groups.warning("app.server.acess-log.enabld", "file"))
        assertNull(groups.warning("app.server.lost.name", "file"))
        assertNull(groups.warning("app.sever.access-log", "file"))
        assertNull(groups.warning("app.server.acess-log.enabled.extra", "file"))
    }

    @Test
    fun `a flattened list reports one warning per source for the declared name`() {
        val health = ConfigurationKeys(listOf("vaxcer.health.readiness-include"))
        val key = "vaxcer.health.readiness-includ"
        assertEquals(
            "Unknown property '$key' in app.toml. Did you mean 'vaxcer.health.readiness-include'?",
            health.warning("$key[0]", "app.toml"),
        )
        assertNull(health.warning("$key[1]", "app.toml"))
        assertEquals(
            "Unknown property '$key' in dev.toml. Did you mean 'vaxcer.health.readiness-include'?",
            health.warning("$key[2]", "dev.toml"),
        )
        assertNull(health.warning("vaxcer.health.readiness-include[0]", "app.toml"))
    }

    @Test
    fun `canonical names and arbitrary keys in scalar collections are accepted`() {
        for (name in listOf(
            "vaxcer.server.MAX_CONTENT_LENGTH", "vaxcer.server.maxContentLength",
            "payment.tags[20]", "payment.labels.[compression.type]", "payment.labels.app.region",
            "payment.regions[us.east].servers[0].hostName", "payment.regions[23].servers[4].HOST_NAME",
        )) assertNull(keys.warning(name, "overrides"), name)
    }

    @Test
    fun `a suggestion keeps the original map key and list index`() {
        assertEquals(
            "Unknown property 'payment.regions[servrs].servrs[3].hostName' in overrides. " +
                "Did you mean 'payment.regions[servrs].servers[3].hostName'?",
            keys.warning("payment.regions[servrs].servrs[3].hostName", "overrides"),
        )
        assertEquals(
            "Unknown property 'payment.regions[us.east].servers[3].hostNme' in overrides. " +
                "Did you mean 'payment.regions[us.east].servers[3].host-name'?",
            keys.warning("payment.regions[us.east].servers[3].hostNme", "overrides"),
        )
    }

    @Test
    fun `unknown namespaces and prefixes with no declared members stay unchecked`() {
        assertNull(keys.warning("app.cache.enabled", "overrides"))
        assertNull(keys.warning("payment.custom.timeout", "overrides"))
        assertNull(keys.warning("vaxcer.data.custom.timeout", "overrides"))
        assertNull(keys.warning("JAVA_HOME", "environment variables"))
    }

    @Test
    fun `ambiguous and distant matches report the key without a guess`() {
        val candidates = ConfigurationKeys(listOf("app.post", "app.host", "app.cost"))
        assertEquals("Unknown property 'app.lost' in file.", candidates.warning("app.lost", "file"))
        assertEquals("Unknown property 'app.timeout' in file.", candidates.warning("app.timeout", "file"))
    }

    @Test
    fun `metadata names come from supported entries only regardless of field order`() {
        val input = """
            {"properties":[
              {"type":"kotlin.String","extra":{"name":"hidden"},"name":"foo.bar"},
              {"name":42},
              {"name":"foo.mode","enumValues":["one","two"]}
            ],"version":1}
        """.trimIndent()
        assertEquals(listOf("foo.bar", "foo.mode"), ConfigurationMetadata.read(input.byteInputStream()))
        assertEquals(emptyList(), ConfigurationMetadata.read(input.replace(":1}", ":2}").byteInputStream()))
        assertEquals(emptyList(), ConfigurationMetadata.read(input.replace(":1}", ":\"1\"}").byteInputStream()))
    }
}
