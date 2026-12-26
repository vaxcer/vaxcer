package org.vaxcer.core.env

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnvironmentLoaderTest {
    @TempDir
    lateinit var directory: Path

    data class Endpoint(val port: Int)

    @Test
    fun `when TOML contains tables and arrays then binding preserves structure and quoted keys`() {
        val warnings = mutableListOf<String>()
        val env = load("profile.toml" to """
            [vaxcer.data.kafka.producer-properties]
            "compression.type" = "lz4"
            [pools."eu.west"]
            port = 9092
            [[endpoints]]
            port = 80
            [[endpoints]]
            port = 443
            [app]
            greeting = "port=${'$'}{endpoints[1].port}"
        """, warnings = warnings)

        assertTrue(warnings.isEmpty())
        assertEquals(mapOf("compression.type" to "lz4"), env.property<Map<String, String>>("vaxcer.data.kafka.producer-properties"))
        assertEquals(mapOf("eu.west" to Endpoint(9092)), env.property<Map<String, Endpoint>>("pools"))
        assertEquals(listOf(Endpoint(80), Endpoint(443)), env.property<List<Endpoint>>("endpoints"))
        assertEquals("port=443", env["app.greeting"])
    }

    @Test
    fun `when several profiles define a property then the later profile wins even for an empty list`() {
        val warnings = mutableListOf<String>()
        val env = load(
            "profile.toml" to """
                names = ["base"]
                endpoints = [{ port = 80 }]
                vaxcer.profiles.active = ["prod", "local"]
            """,
            "profile-prod.toml" to "stage = 'production'",
            "profile-local.toml" to """
                names = []
                endpoints = []
                stage = "local"
            """,
            warnings = warnings,
        )

        assertTrue(warnings.isEmpty())
        assertEquals(listOf("prod", "local"), env.activeProfiles)
        assertEquals(
            listOf("classpath:profile.toml", "classpath:profile-prod.toml", "classpath:profile-local.toml"),
            env.configurationFiles,
        )
        assertEquals("local", env["stage"])
        assertEquals(emptyList(), env.property<List<String>>("names"))
        assertEquals(emptyList(), env.property<List<Endpoint>>("endpoints"))
    }

    @Test
    fun `when a TOML key occurs twice then the error identifies the file and line`() {
        val error = assertFailsWith<ConfigurationException> {
            load("profile.toml" to "port = 80\nport = 81")
        }
        assertContains(error.message.orEmpty(), "classpath:profile.toml")
        assertContains(error.message.orEmpty(), "line 2")
    }

    @Test
    fun `when a TOML map key contains brackets then representable keys survive and invalid keys report their location`() {
        val env = load("profile.toml" to """
            [labels]
            "" = "empty"
            "a[b" = "opening"
            "a]b" = "closing"
        """)
        assertEquals(
            mapOf("" to "empty", "a[b" to "opening", "a]b" to "closing"),
            env.property<Map<String, String>>("labels"),
        )
        val error = assertFailsWith<ConfigurationException> {
            load("profile.toml" to "[labels]\n\"items[0]\" = \"literal\"")
        }
        assertContains(error.message.orEmpty(), "classpath:profile.toml")
        assertContains(error.message.orEmpty(), "items[0]")
        assertContains(error.message.orEmpty(), "line 2")
    }

    @Test
    fun `when an override is literal then direct and embedded reads preserve its value`() {
        val literal = "prefix-\${other}-\${"
        val key = "client.options.sasl.config"
        val env = load(
            "profile.toml" to """alias = 'header=${'$'}{client.options.sasl.config}'""",
            overrides = mapOf(key to literal, "other" to "expanded"),
            literalOverrideKeys = setOf(key),
        )

        assertEquals(literal, env[key])
        assertEquals(literal, env.property<String>(key))
        assertEquals(listOf(literal), env.property<List<String>>(key))
        assertEquals(mapOf("sasl.config" to literal), env.property<Map<String, String>>("client.options"))
        assertEquals("header=$literal", env["alias"])
    }

    @Test
    fun `a binding can preserve or expand the same environment value`() {
        val raw = "x\${example}y"
        val env = load("profile.toml" to """
            example = "resolved"
            embedded = 'value=${'$'}{app.secret}'
            ordinary = '${'$'}{EXTERNAL}'
            [vaxcer.env]
            "app.secret" = { name = "EXTERNAL", literal = true }
            "app.message" = { name = "EXTERNAL" }
        """, environmentVariables = mapOf("EXTERNAL" to raw))

        assertEquals(raw, env.require("app.secret"))
        assertEquals(raw, env.property<String>("app.secret"))
        assertEquals("value=$raw", env["embedded"])
        assertEquals("xresolvedy", env["app.message"])
        assertEquals("xresolvedy", env["ordinary"])
        assertFalse(env.containsKey("vaxcer.env"))
    }

    @Test
    fun `ignored blank bindings fall back to file values or required property checks`() {
        val config = "profile.toml" to """
            app.port = 8080
            fallback = '${'$'}{TOKEN:fallback}'
            [vaxcer.env]
            "app.port" = { name = "APP_PORT", ignore-blank = true }
            "app.token" = { name = "EMPTY", ignore-blank = true }
            "app.raw" = { name = "EMPTY" }
            "app.spaces" = { name = "APP_PORT" }
            "token" = { name = "TOKEN", ignore-blank = true }
        """
        val env = load(config, environmentVariables = mapOf("APP_PORT" to " \t", "EMPTY" to "", "TOKEN" to " "))
        assertEquals(8080, env.property<Int>("app.port"))
        assertEquals("", env.require("app.raw"))
        assertEquals(" \t", env.require("app.spaces"))
        assertEquals("fallback", env.require("fallback"))
        assertFailsWith<ConfigurationException> { env.require("app.token") }
    }

    @Test
    fun `profile binding replaces the base binding at environment variable priority`() {
        val base = "profile.toml" to """
            vaxcer.profiles.active = "prod"
            [vaxcer.env]
            "app.api-key" = { name = "BASE_KEY", literal = true }
        """
        val prod = "profile-prod.toml" to """
            app.api-key = "file"
            [vaxcer.env]
            "app.apiKey" = { name = "PROD_KEY" }
        """
        val variables = mapOf("BASE_KEY" to "base", "APP_APIKEY" to "conventional")
        assertEquals("file", load(base, prod, environmentVariables = variables)["app.api-key"])
        val present = variables + ("PROD_KEY" to "profile")
        assertEquals("profile", load(base, prod, environmentVariables = present)["app.api-key"])
        val system = mapOf("app.apiKey" to "system")
        assertEquals("system", load(base, prod, environmentVariables = present, systemProperties = system)["app.api-key"])
        val overridden = load(
            base, prod, overrides = mapOf("app.api-key" to "code"), environmentVariables = present, systemProperties = system,
        )
        assertEquals("code", overridden["app.api-key"])
    }

    @Test
    fun `invalid environment bindings identify the configuration file`() {
        for (entry in listOf(
            "key = \"VAR\"",
            """key = { name = "" }""",
            """key = { name = "VAR", literal = "true" }""",
            """key = { name = "VAR", ignore-blanks = true }""",
            """api-key = { name = "A" }""" + "\n" + """apiKey = { name = "B" }""",
        )) {
            val error = assertFailsWith<ConfigurationException> { load("profile.toml" to "[vaxcer.env]\n$entry") }
            assertContains(error.message.orEmpty(), "classpath:profile.toml")
        }
    }

    @Test
    fun `legacy application files remain supported and emit one startup warning without values`() {
        val warnings = mutableListOf<String>()
        val env = load(
            "application.toml" to """
                vaxcer.profiles.active = "dev"
                secret = "top-secret-value"
                port = 8080
            """,
            "application-dev.toml" to """
                port = 9090
            """,
            warnings = warnings,
        )

        assertEquals(listOf("classpath:application.toml", "classpath:application-dev.toml"), env.configurationFiles)
        assertEquals("9090", env["port"])
        assertEquals("top-secret-value", env["secret"])
        val warning = warnings.single()
        assertContains(warning, "classpath:application.toml")
        assertContains(warning, "classpath:application-dev.toml")
        assertContains(warning, "profile.toml")
        assertContains(warning, "1.6.0")
        assertFalse("Conflicting" in warning)
        assertFalse("top-secret-value" in warning)
        assertFalse("9090" in warning)
    }

    @Test
    fun `mixed legacy and profile names preserve location and profile precedence and warn once`() {
        val configDir = Files.createDirectories(directory.resolve("config"))
        val mountedLegacy = configDir.resolve("application.toml")
        Files.writeString(mountedLegacy, """
            mounted = "external-legacy"
            secret = "mounted-secret"
        """.trimIndent())
        val workingDev = directory.resolve("profile-dev.toml")
        Files.writeString(workingDev, """
            stage = "dev"
            shared = "from-dev"
        """.trimIndent())

        val warnings = mutableListOf<String>()
        val env = load(
            "application.toml" to """
                vaxcer.profiles.active = ["dev", "prod"]
                sameLocation = "from-legacy"
                legacyOnly = "kept-from-legacy"
                mounted = "classpath-legacy"
                secret = "classpath-secret"
            """,
            "profile.toml" to """
                sameLocation = "from-profile"
                mounted = "classpath-profile"
            """,
            "application-prod.toml" to """
                stage = "legacy-prod"
                prodLegacyOnly = "kept-prod"
            """,
            "profile-prod.toml" to """
                stage = "prod"
                shared = "from-prod"
            """,
            warnings = warnings,
            traceSources = true,
        )

        assertEquals("from-profile", env["sameLocation"])
        assertEquals("kept-from-legacy", env["legacyOnly"])
        assertEquals("external-legacy", env["mounted"])
        assertEquals("prod", env["stage"])
        assertEquals("from-prod", env["shared"])
        assertEquals("kept-prod", env["prodLegacyOnly"])
        assertEquals(
            listOf(
                "classpath:application.toml",
                "classpath:profile.toml",
                mountedLegacy.toString(),
                workingDev.toString(),
                "classpath:application-prod.toml",
                "classpath:profile-prod.toml",
            ),
            env.configurationFiles,
        )
        assertEquals(
            listOf(mountedLegacy.toString(), "classpath:profile.toml", "classpath:application.toml"),
            env.sourcesOf("mounted"),
        )

        val warning = warnings.single()
        assertContains(warning, "1.6.0")
        assertContains(warning, "classpath:application.toml < classpath:profile.toml")
        assertContains(warning, "classpath:application-prod.toml < classpath:profile-prod.toml")
        assertContains(warning, "override only the keys they define")
        assertFalse("$mountedLegacy <" in warning)
        for (secret in listOf("classpath-secret", "mounted-secret", "external-legacy", "from-profile")) {
            assertFalse(secret in warning)
        }
    }

    @Test
    fun `formats resolve in toml yaml json xml priority order at the same location`() {
        val env = load(
            "profile.xml" to """
                <profile>
                    <rank>xml</rank>
                    <fromJson>xml</fromJson>
                    <fromYml>xml</fromYml>
                    <fromYaml>xml</fromYaml>
                    <onlyXml>xml</onlyXml>
                </profile>
            """,
            "profile.json" to """
                {
                  "rank": "json",
                  "fromJson": "json",
                  "fromYml": "json",
                  "fromYaml": "json"
                }
            """,
            "profile.yml" to """
                rank: yml
                fromYml: yml
                fromYaml: yml
            """,
            "profile.yaml" to """
                rank: yaml
                fromYaml: yaml
            """,
            "profile.toml" to """
                rank = "toml"
            """,
        )

        assertEquals(
            listOf(
                "classpath:profile.xml",
                "classpath:profile.json",
                "classpath:profile.yml",
                "classpath:profile.yaml",
                "classpath:profile.toml",
            ),
            env.configurationFiles,
        )
        assertEquals("toml", env["rank"])
        assertEquals("yaml", env["fromYaml"])
        assertEquals("yml", env["fromYml"])
        assertEquals("json", env["fromJson"])
        assertEquals("xml", env["onlyXml"])
    }

    @Test
    fun `toml takes precedence over json at the same location while later locations still win`() {
        val configDir = Files.createDirectories(directory.resolve("config"))
        Files.writeString(configDir.resolve("profile.json"), """{"external": "config-json"}""")

        val env = load(
            "profile.json" to """{"port": 9090, "external": "classpath-json", "jsonOnly": "kept"}""",
            "profile.toml" to """
                port = 8080
                external = "classpath-toml"
            """,
        )

        assertEquals("8080", env["port"])
        assertEquals("kept", env["jsonOnly"])
        assertEquals("config-json", env["external"])
    }

    @Test
    fun `YAML JSON and XML files bind nested values lists dotted keys and environment bindings`() {
        val env = load(
            "profile.yaml" to """
                vaxcer:
                  profiles:
                    active:
                      - dev
                      - prod
                  data:
                    kafka:
                      producer-properties:
                        compression.type: lz4
                  env:
                    app.yaml-secret:
                      name: YAML_SECRET
                      literal: true
                pools:
                  eu.west:
                    port: 9092
                optionalValue: null
                items:
                  - a
                  - b
            """,
            "profile-dev.json" to """
                {
                  "items": [],
                  "endpoints": [{ "port": 80 }, { "port": 443 }],
                  "nullableJson": null,
                  "vaxcer": {
                    "env": {
                      "app.json-token": { "name": "JSON_TOKEN", "ignore-blank": true }
                    }
                  },
                  "app": {
                    "json-token": "fallback-json"
                  }
                }
            """,
            "profile-prod.xml" to """
                <profile>
                    <vaxcer>
                        <server>
                            <port>8081</port>
                        </server>
                        <env>
                            <entry key="app.xml-key" name="XML_KEY" literal="true"/>
                        </env>
                    </vaxcer>
                    <labels>
                        <entry key="region.id">ap-northeast-2</entry>
                    </labels>
                    <tags>alpha</tags>
                    <tags>beta</tags>
                    <singleEndpoint list="true">
                        <port>7000</port>
                    </singleEndpoint>
                </profile>
            """,
            environmentVariables = mapOf(
                "YAML_SECRET" to "raw-\${unexpanded}",
                "JSON_TOKEN" to "   ",
                "XML_KEY" to "xml-\${literal}",
            ),
        )

        assertEquals(mapOf("compression.type" to "lz4"), env.property<Map<String, String>>("vaxcer.data.kafka.producer-properties"))
        assertEquals(mapOf("eu.west" to Endpoint(9092)), env.property<Map<String, Endpoint>>("pools"))
        assertNull(env["optionalValue"])
        assertNull(env["nullableJson"])
        assertEquals(emptyList(), env.property<List<String>>("items"))
        assertEquals(listOf(Endpoint(80), Endpoint(443)), env.property<List<Endpoint>>("endpoints"))
        assertEquals("raw-\${unexpanded}", env["app.yaml-secret"])
        assertEquals("fallback-json", env["app.json-token"])
        assertEquals(8081, env.property<Int>("vaxcer.server.port"))
        assertEquals("xml-\${literal}", env["app.xml-key"])
        assertEquals(mapOf("region.id" to "ap-northeast-2"), env.property<Map<String, String>>("labels"))
        assertEquals(listOf("alpha", "beta"), env.property<List<String>>("tags"))
        assertEquals(listOf(Endpoint(7000)), env.property<List<Endpoint>>("singleEndpoint"))
    }

    @Test
    fun `malformed YAML JSON and XML files and XML DOCTYPE declarations fail with the file name`() {
        assertEquals("8080", load("profile.yaml" to "---\nport: 8080\n...")["port"])
        assertEquals(emptyList(), load("profile.yaml" to "")["port"]?.let { listOf(it) } ?: emptyList())
        for ((name, content, detail) in listOf(
            Triple("profile.toml", "endpoints = [{}, { port = 443 }]", "endpoints[0]"),
            Triple("profile.yaml", "port: 80\nport: 81", ""),
            Triple("profile.yaml", "ports: [80, 443]\n---\nports: [9090]", ""),
            Triple("profile.yaml", "ports: [null]", "ports[0]"),
            Triple("profile.yaml", "endpoints:\n  - port: null\n  - port: 443", "endpoints[0]"),
            Triple("profile.json", """{"ports": [80, null, 443]}""", "ports[1]"),
            Triple("profile.json", """{"endpoints": [{}, {"port": 443}]}""", "endpoints[0]"),
            Triple("profile.json", "[1, 2, 3]", ""),
            Triple("profile.xml", "<profile>mixed<port>80</port></profile>", ""),
            Triple("profile.xml", "<!DOCTYPE profile [<!ENTITY xxe \"secret\">]><profile><port>&xxe;</port></profile>", ""),
        )) {
            val error = assertFailsWith<ConfigurationException> { load(name to content) }
            assertContains(error.message.orEmpty(), "classpath:$name")
            if (detail.isNotEmpty()) assertContains(error.message.orEmpty(), detail)
        }
    }

    private fun load(
        vararg files: Pair<String, String>,
        overrides: Map<String, String> = emptyMap(),
        literalOverrideKeys: Set<String> = emptySet(),
        systemProperties: Map<String, String> = emptyMap(),
        environmentVariables: Map<String, String> = emptyMap(),
        warnings: MutableList<String> = mutableListOf(),
        traceSources: Boolean = false,
    ): Environment {
        val resources = files.toMap()
        val loader = object : ClassLoader(null) {
            override fun getResourceAsStream(name: String): InputStream? = resources[name]?.trimIndent()?.byteInputStream()
        }
        return EnvironmentLoader(
            overrides = overrides,
            classLoader = loader,
            workingDirectory = directory,
            systemProperties = systemProperties,
            environmentVariables = environmentVariables,
        ).load(literalOverrideKeys, warnings::add) { traceSources }
    }
}
