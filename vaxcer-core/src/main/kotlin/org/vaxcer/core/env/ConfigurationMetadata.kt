package org.vaxcer.core.env

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.InputStream

/** Read only key names from framework and application metadata. No application classes need to load. */
internal object ConfigurationMetadata {
    private const val PATH = "META-INF/vaxcer/configuration-metadata.json"
    private val log = LoggerFactory.getLogger(ConfigurationMetadata::class.java)

    fun load(loader: ClassLoader): ConfigurationKeys {
        val names = mutableSetOf<String>()
        try {
            for (url in loader.getResources(PATH)) {
                try {
                    names.addAll(url.openStream().use(::read))
                } catch (_: Exception) {
                    // Parser messages and resource URLs can include sensitive text.
                    log.warn("Skipping an unreadable {} resource", PATH)
                }
            }
        } catch (_: IOException) {
            log.warn("Could not locate {} resources", PATH)
        }
        return ConfigurationKeys(names)
    }

    @OptIn(ExperimentalSerializationApi::class)
    internal fun read(input: InputStream): List<String> {
        val metadata = Json.decodeFromStream(JsonObject.serializer(), input)
        if (metadata["version"] != JsonPrimitive(1)) return emptyList()
        val properties = metadata["properties"] as? JsonArray ?: return emptyList()
        return properties.mapNotNull { property ->
            val name = property.jsonObject["name"] as? JsonPrimitive
            name?.takeIf { it.isString }?.content
        }
    }
}
