package org.vaxcer.core.env

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.tomlj.Toml
import org.tomlj.TomlArray
import org.tomlj.TomlTable
import org.w3c.dom.CharacterData
import org.w3c.dom.Comment
import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Loads an [Environment] from these sources, in descending order of priority:
 *
 * 1. [overrides] supplied by the application
 * 2. System properties (`-Dvaxcer.server.port=9090`)
 * 3. Environment variables (`VAXCER_SERVER_PORT=9090`)
 * 4. Profile files `profile-{profile}.{toml,yaml,yml,json,xml}` (later profiles take precedence)
 * 5. Base files `profile.{toml,yaml,yml,json,xml}`
 *
 * Each stage reads from the classpath, then `./`, then `./config/`. Later locations take precedence.
 * Within the same location, formats take precedence in the order `toml`, `yaml` (`.yaml`, `.yml`), `json`, `xml`.
 * Legacy `application.toml` and `application-{profile}.toml` files remain supported through vaxcer 1.6.0 and load
 * before `profile` files at the same location.
 * Active profiles combine [profiles] with `vaxcer.profiles.active`, supplied as an array or a comma-separated string.
 */
public class EnvironmentLoader(
    private val overrides: Map<String, String> = emptyMap(),
    private val profiles: List<String> = emptyList(),
    private val classLoader: ClassLoader = Thread.currentThread().contextClassLoader ?: EnvironmentLoader::class.java.classLoader,
    private val workingDirectory: Path = Path.of("").toAbsolutePath(),
    private val systemProperties: Map<String, String> = System.getProperties().stringPropertyNames().associateWith { System.getProperty(it) },
    private val environmentVariables: Map<String, String> = System.getenv(),
) {
    public fun load(): Environment = load(emptySet())

    /** Uses the values of these exact [overrides] keys verbatim, including when other properties reference them. */
    public fun load(literalOverrideKeys: Set<String>): Environment = load(literalOverrideKeys) { false }

    /** Keep configuration source names only when the final environment enables diagnostics. */
    public fun load(literalOverrideKeys: Set<String>, traceSources: (Environment) -> Boolean): Environment =
        load(literalOverrideKeys, log::warn, traceSources)

    internal fun load(
        literalOverrideKeys: Set<String>,
        warn: (String) -> Unit,
        traceSources: (Environment) -> Boolean = { false },
    ): Environment {
        val high = listOf(
            PropertySource("overrides", overrides, literalOverrideKeys),
            PropertySource("system properties", systemProperties),
        )
        val base = stageFiles(profile = null)

        fun environment(files: List<ConfigFile>, active: List<String>, final: Boolean = false): Environment {
            val bindings = buildMap { files.forEach { putAll(it.bindings) } }
            val keys = if (final) ConfigurationMetadata.load(classLoader) else null
            val sources = high + mapEnvironment(bindings, keys, warn) + files.asReversed().map { it.source }
            if (keys != null) {
                for (source in high) keys.check(source, warn)
                for (file in files) {
                    keys.check(file.source, warn)
                    for (binding in file.bindings.values) keys.warnIfUnknown(binding.key, file.source.name, warn)
                }
            }
            // A placeholder must not revive a missing binding through an exact environment name.
            val fallback = if (bindings.isEmpty()) environmentVariables else {
                environmentVariables.filterKeys { PropertyKeys.canonical(it) !in bindings }
            }
            return Environment(sources, active, fallback, files.map { it.source.name }).also {
                if (final && traceSources(it)) it.recordOrigins(sources)
            }
        }
        val probe = environment(base.files, emptyList())
        val configured = probe.property<List<String>>(PROFILES_KEY).orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        val active = (profiles + configured).distinct()

        val stages = listOf(base) + active.map { stageFiles(it) }
        warnLegacyFiles(stages, warn)
        val files = stages.flatMap { it.files }
        return environment(files, active, final = true)
    }

    private data class EnvBinding(val key: String, val name: String, val literal: Boolean, val ignoreBlank: Boolean)
    private data class ConfigFile(val source: PropertySource, val bindings: Map<String, EnvBinding>)
    private data class StageFiles(
        val files: List<ConfigFile>,
        val legacyFiles: List<String>,
        val conflicts: List<Pair<String, List<String>>>,
    )

    private fun warnLegacyFiles(stages: List<StageFiles>, warn: (String) -> Unit) {
        val legacyFiles = stages.flatMap { it.legacyFiles }
        if (legacyFiles.isEmpty()) return
        val conflicts = stages.flatMap { it.conflicts }
        warn(buildString {
            append("Deprecated configuration file(s): ")
            append(legacyFiles.joinToString())
            append(". Rename 'application' files to 'profile' (such as 'profile.toml' or 'profile-{profile}.toml'); support continues through vaxcer 1.6.0.")
            if (conflicts.isNotEmpty()) {
                append(" Conflicting files at the same location: ")
                append(conflicts.joinToString("; ") { (legacy, current) -> "$legacy < ${current.joinToString()}" })
                append(" ('profile' files override only the keys they define).")
            }
        })
    }

    private fun ConfigurationKeys.check(source: PropertySource, warn: (String) -> Unit) {
        for (key in source.properties.keys) warnIfUnknown(key, source.name, warn)
    }

    private fun ConfigurationKeys.warnIfUnknown(key: String, source: String, warn: (String) -> Unit) {
        warning(key, source)?.let(warn)
    }

    private fun mapEnvironment(
        bindings: Map<String, EnvBinding>,
        keys: ConfigurationKeys?,
        warn: (String) -> Unit,
    ): PropertySource {
        val result = LinkedHashMap<String, String>()
        val literalKeys = mutableSetOf<String>()
        val explicitNames = bindings.values.mapTo(mutableSetOf()) { it.name }
        for ((name, value) in environmentVariables) {
            val key = PropertyKeys.fromEnvironmentVariable(name) ?: continue
            if (PropertyKeys.canonical(key) !in bindings) {
                // An explicitly bound variable can have an unrelated inferred name. Check its target in the file.
                if (name !in explicitNames) keys?.warnIfUnknown(key, "environment variable $name", warn)
                result[key] = value
            }
        }
        for (binding in bindings.values) {
            val value = environmentVariables[binding.name] ?: continue
            if (binding.ignoreBlank && value.isBlank()) continue
            result[binding.key] = value
            if (binding.literal) literalKeys += binding.key
        }
        return PropertySource("environment variables", result, literalKeys)
    }

    /** Returns sources for one stage in ascending order of priority across classpath, `./`, and `./config/`. */
    private fun stageFiles(profile: String?): StageFiles {
        val files = ArrayList<ConfigFile>()
        val legacyFiles = ArrayList<String>()
        val conflicts = ArrayList<Pair<String, List<String>>>()
        // TODO: Remove legacy application.toml lookup after 1.6.0.
        @Suppress("DEPRECATION")
        val legacyName = legacyConfigFileName(profile)
        val baseName = if (profile == null) BASE_NAME else "$BASE_NAME-$profile"

        fun collect(read: (String) -> ConfigFile?) {
            val legacy = read(legacyName)
            val current = PROFILE_EXTENSIONS.mapNotNull { ext -> read("$baseName.$ext") }
            if (legacy != null) {
                files += legacy
                legacyFiles += legacy.source.name
                if (current.isNotEmpty()) {
                    conflicts += legacy.source.name to current.map { it.source.name }
                }
            }
            files += current
        }

        collect { name ->
            classLoader.getResourceAsStream(name)?.use { parse("classpath:$name", name.substringAfterLast('.'), it) }
        }
        for (directory in listOf(workingDirectory, workingDirectory.resolve("config"))) {
            collect { name ->
                val file = directory.resolve(name)
                if (Files.isRegularFile(file)) {
                    Files.newInputStream(file).use { parse(file.toString(), name.substringAfterLast('.'), it) }
                } else null
            }
        }
        return StageFiles(files, legacyFiles, conflicts)
    }

    private fun parse(name: String, extension: String, input: InputStream): ConfigFile {
        try {
            val (properties, bindings) = when (extension) {
                "toml" -> parseToml(input)
                "yaml", "yml" -> parseYaml(name, input)
                "json" -> parseJson(input)
                "xml" -> parseXml(input)
                else -> error("Unsupported configuration extension '$extension'")
            }
            return ConfigFile(PropertySource(name, properties), bindings)
        } catch (e: Exception) {
            throw ConfigurationException("Cannot read configuration file '$name': ${e.message}", e)
        }
    }

    private fun parseToml(input: InputStream): Pair<Map<String, String>, Map<String, EnvBinding>> {
        val properties = LinkedHashMap<String, String>()
        val document = Toml.parse(input)
        require(!document.hasErrors()) { document.errors().joinToString("\n") }
        flattenToml("", document, properties)
        val bindings = parseBindingsMap(document.get(ENV_BINDINGS)?.let(::tomlValue))
        return properties to bindings
    }

    private fun tomlValue(value: Any?): Any? = when (value) {
        is TomlTable -> value.entrySet().associate { (k, v) -> k to tomlValue(v) }
        else -> value
    }

    private fun flattenToml(prefix: String, value: Any, into: MutableMap<String, String>) {
        if (prefix == ENV_BINDINGS) return
        when (value) {
            is TomlTable -> for ((key, item) in value.entrySet()) {
                val seg = segment(key) { value.inputPositionOf(listOf(key)).toString() }
                flattenToml(if (prefix.isEmpty()) seg else "$prefix.$seg", item, into)
            }
            is TomlArray -> {
                if (value.isEmpty) into[prefix] = ""
                for (index in 0 until value.size()) {
                    val itemPath = "$prefix[$index]"
                    val sizeBefore = into.size
                    flattenToml(itemPath, value[index], into)
                    require(into.size > sizeBefore) { "List item '$itemPath' must define at least one property" }
                }
            }
            else -> into[prefix] = value.toString()
        }
    }

    private fun parseYaml(name: String, input: InputStream): Pair<Map<String, String>, Map<String, EnvBinding>> {
        val text = input.readBytes().toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val loader = Load(LoadSettings.builder().setLabel(name).setAllowDuplicateKeys(false).build())
        val documents = loader.loadAllFromString(text).toList()
        require(documents.size <= 1) { "Multiple YAML documents in one file are not supported" }
        val properties = LinkedHashMap<String, String>()
        val bindings = LinkedHashMap<String, EnvBinding>()
        val document = documents.singleOrNull() ?: return properties to bindings
        require(document is Map<*, *>) { "Expected a YAML mapping at the root" }
        extractMapBindings(document, bindings)
        flattenMap("", document, properties)
        return properties to bindings
    }

    private fun parseJson(input: InputStream): Pair<Map<String, String>, Map<String, EnvBinding>> {
        val text = input.readBytes().toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val root = Json.parseToJsonElement(text)
        require(root is JsonObject) { "Expected a JSON object at the root" }
        val map = root.toValue() as Map<*, *>
        val properties = LinkedHashMap<String, String>()
        val bindings = LinkedHashMap<String, EnvBinding>()
        extractMapBindings(map, bindings)
        flattenMap("", map, properties)
        return properties to bindings
    }

    private fun JsonElement.toValue(): Any? = when (this) {
        is JsonNull -> null
        is JsonPrimitive -> if (isString) content else content.toBooleanStrictOrNull() ?: content
        is JsonObject -> mapValues { (_, v) -> v.toValue() }
        is JsonArray -> map { it.toValue() }
    }

    private fun extractMapBindings(root: Map<*, *>, into: MutableMap<String, EnvBinding>) {
        val vaxcer = root["vaxcer"]
        if (vaxcer is Map<*, *> && "env" in vaxcer) {
            mergeBindings(into, parseBindingsMap(vaxcer["env"]))
        }
    }

    private fun mergeBindings(into: MutableMap<String, EnvBinding>, parsed: Map<String, EnvBinding>) {
        for ((canonical, binding) in parsed) {
            require(into.put(canonical, binding) == null) { "Duplicate environment binding for property '${binding.key}'" }
        }
    }

    private fun flattenMap(prefix: String, value: Any?, into: MutableMap<String, String>) {
        if (prefix == ENV_BINDINGS) return
        when (value) {
            null -> Unit
            is Map<*, *> -> for ((rawKey, item) in value) {
                val key = rawKey?.toString() ?: continue
                val seg = segment(key)
                flattenMap(if (prefix.isEmpty()) seg else "$prefix.$seg", item, into)
            }
            is List<*> -> {
                if (value.isEmpty()) into[prefix] = ""
                value.forEachIndexed { index, item ->
                    val itemPath = "$prefix[$index]"
                    require(item != null) { "List item '$itemPath' cannot be null" }
                    val sizeBefore = into.size
                    flattenMap(itemPath, item, into)
                    require(into.size > sizeBefore) { "List item '$itemPath' must define at least one non-null property" }
                }
            }
            else -> if (prefix.isNotEmpty()) into[prefix] = value.toString()
        }
    }

    private fun parseXml(input: InputStream): Pair<Map<String, String>, Map<String, EnvBinding>> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val builder = factory.newDocumentBuilder().apply { setErrorHandler(SilentSaxErrorHandler) }
        val root = builder.parse(input).documentElement
        val properties = LinkedHashMap<String, String>()
        val bindings = LinkedHashMap<String, EnvBinding>()
        flattenXml("", root, properties, bindings, isRoot = true)
        return properties to bindings
    }

    private fun flattenXml(
        prefix: String,
        element: Element,
        into: MutableMap<String, String>,
        bindings: MutableMap<String, EnvBinding>,
        isRoot: Boolean = false,
    ) {
        val children = ArrayList<Element>()
        val directText = StringBuilder()
        val nodes = element.childNodes
        for (i in 0 until nodes.length) {
            when (val node = nodes.item(i)) {
                is Element -> children += node
                is CharacterData -> if (node !is Comment) directText.append(node.data)
            }
        }
        if (prefix == ENV_BINDINGS) {
            require(directText.isBlank()) { "Element '${element.tagName}' under $ENV_BINDINGS cannot contain text" }
            mergeBindings(bindings, parseXmlBindings(children))
            return
        }
        if (children.isEmpty()) {
            if (isRoot) {
                require(directText.isBlank()) { "Expected child elements under root element '${element.tagName}'" }
            } else {
                into[prefix] = directText.toString()
            }
            return
        }
        require(directText.isBlank()) { "Element '${element.tagName}' cannot mix text and child elements" }
        val grouped = LinkedHashMap<String, MutableList<Element>>()
        for (child in children) {
            val rawKey = if (child.tagName == "entry" && child.hasAttribute("key")) child.getAttribute("key") else child.tagName
            grouped.getOrPut(segment(rawKey)) { ArrayList() }.add(child)
        }
        for ((seg, items) in grouped) {
            val path = if (prefix.isEmpty()) seg else "$prefix.$seg"
            if (items.size > 1 || items.any { it.getAttribute("list") == "true" }) {
                items.forEachIndexed { index, child -> flattenXml("$path[$index]", child, into, bindings) }
            } else {
                flattenXml(path, items[0], into, bindings)
            }
        }
    }

    private fun parseXmlBindings(children: List<Element>): Map<String, EnvBinding> {
        val raw = LinkedHashMap<String, Any?>()
        val seen = HashSet<String>()
        for (child in children) {
            val key = if (child.hasAttribute("key")) child.getAttribute("key") else child.tagName
            require(seen.add(PropertyKeys.canonical(key))) { "Duplicate environment binding for property '$key'" }
            val opts = LinkedHashMap<String, Any?>()
            val attrs = child.attributes
            for (i in 0 until attrs.length) {
                val attr = attrs.item(i)
                if (attr.nodeName != "key") opts[attr.nodeName] = xmlOptionValue(attr.nodeName, attr.nodeValue)
            }
            val subNodes = child.childNodes
            var hasSubElements = false
            for (i in 0 until subNodes.length) {
                val sub = subNodes.item(i)
                if (sub is Element) {
                    hasSubElements = true
                    val grandChildren = sub.childNodes
                    for (j in 0 until grandChildren.length) {
                        require(grandChildren.item(j) !is Element) {
                            "Option '${sub.tagName}' for property '$key' under $ENV_BINDINGS must be a scalar"
                        }
                    }
                    opts[sub.tagName] = xmlOptionValue(sub.tagName, sub.textContent)
                }
            }
            raw[key] = if (opts.isEmpty() && !hasSubElements && child.textContent.isNotBlank()) child.textContent else opts
        }
        return parseBindingsMap(raw)
    }

    private fun xmlOptionValue(option: String, text: String): Any =
        if (option in BOOLEAN_BINDING_OPTIONS) text.toBooleanStrictOrNull() ?: text else text

    private fun parseBindingsMap(raw: Any?): Map<String, EnvBinding> {
        if (raw == null) return emptyMap()
        require(raw is Map<*, *>) { "Expected a binding table under $ENV_BINDINGS" }
        return buildMap {
            for ((rawKey, options) in raw) {
                val key = rawKey?.toString().orEmpty()
                require(key.isNotBlank() && options is Map<*, *>) {
                    "Expected a binding table for property '$key' under $ENV_BINDINGS"
                }
                val optionKeys = options.keys.map { it?.toString().orEmpty() }.toSet()
                val unknown = optionKeys - BINDING_OPTIONS
                require(unknown.isEmpty()) {
                    "Unknown environment binding options for property '$key': ${unknown.joinToString()}"
                }
                val name = options["name"]
                require(name is String && name.isNotBlank()) {
                    "Environment binding for property '$key' requires a variable name"
                }
                val literal = booleanOption(key, "literal", options["literal"])
                val ignoreBlank = booleanOption(key, "ignore-blank", options["ignore-blank"])
                val binding = EnvBinding(key, name, literal, ignoreBlank)
                require(put(PropertyKeys.canonical(key), binding) == null) {
                    "Duplicate environment binding for property '$key'"
                }
            }
        }
    }

    private fun booleanOption(property: String, option: String, value: Any?): Boolean = when (value) {
        null -> false
        is Boolean -> value
        else -> throw IllegalArgumentException("Option '$option' for property '$property' under $ENV_BINDINGS must be a boolean")
    }

    /** Preserve configuration keys containing path separators as single map keys. */
    private fun segment(key: String, position: (() -> String)? = null): String =
        if (key.isEmpty() || '.' in key || '[' in key) {
            require(']' !in key) {
                val where = position?.invoke()?.let { " ($it)" }.orEmpty()
                "Configuration key '$key' cannot be represented as one configuration path segment$where"
            }
            "[$key]"
        } else key

    private object SilentSaxErrorHandler : ErrorHandler {
        override fun warning(exception: SAXParseException) = Unit
        override fun error(exception: SAXParseException) = throw exception
        override fun fatalError(exception: SAXParseException) = throw exception
    }

    public companion object {
        public const val PROFILES_KEY: String = "vaxcer.profiles.active"
        private const val BASE_NAME = "profile"
        private const val ENV_BINDINGS = "vaxcer.env"
        // Ascending priority order: xml < json < yml < yaml < toml.
        private val PROFILE_EXTENSIONS = listOf("xml", "json", "yml", "yaml", "toml")
        private val BINDING_OPTIONS = setOf("name", "literal", "ignore-blank")
        private val BOOLEAN_BINDING_OPTIONS = setOf("literal", "ignore-blank")
        private val log = LoggerFactory.getLogger(EnvironmentLoader::class.java)

        @Deprecated(
            message = "Use 'profile' configuration files instead. Support for application.toml and application-{profile}.toml continues through vaxcer 1.6.0.",
        )
        internal fun legacyConfigFileName(profile: String?): String =
            if (profile == null) "application.toml" else "application-$profile.toml"
    }
}
