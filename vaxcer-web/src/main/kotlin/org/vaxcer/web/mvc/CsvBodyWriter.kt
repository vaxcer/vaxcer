package org.vaxcer.web.mvc

import org.vaxcer.core.json.defaultJson
import org.vaxcer.web.http.MediaType
import org.vaxcer.web.http.MediaTypes
import org.vaxcer.web.json.isConcrete
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.getContextualDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import kotlinx.serialization.serializerOrNull
import kotlin.reflect.KType

/**
 * Writes a serializable object or a collection of objects as CSV with a header.
 * Nested property names use dots. A semicolon separates plain values in a list.
 * Enable [escapeFormulas] to prefix spreadsheet formulas in text cells with an apostrophe.
 */
@OptIn(ExperimentalSerializationApi::class)
public class CsvBodyWriter(private val escapeFormulas: Boolean = false) : MessageBodyWriter {
    private var json = defaultJson()

    internal fun withJson(json: Json): CsvBodyWriter {
        if (this.json === json) return this
        return CsvBodyWriter(escapeFormulas).also {
            it.json = if (json.configuration.encodeDefaults && json.configuration.explicitNulls) json else Json(json) {
                encodeDefaults = true
                explicitNulls = true
            }
        }
    }

    override val mediaTypes: List<String> = listOf(MediaType.TEXT_CSV)

    override fun supports(type: KType): Boolean = columns(type) != null

    override fun write(value: Any, type: KType, contentType: String): ByteArray {
        val columns = checkNotNull(columns(type)) { "Cannot write $type as CSV. $SUPPORTED_ROWS" }
        val tree = json.encodeToJsonElement(json.serializersModule.serializer(type), value)
        val rows = if (tree is JsonArray) tree else listOf(tree)
        return buildString {
            append(columns.joinToString(",") { quote(escape(it.name)) }).append('\n')
            for (row in rows) {
                val record = columns.joinToString(",") { quote(cell(row, it)) }
                // Readers can skip a blank line, so quote a single empty field.
                append(record.ifEmpty { "\"\"" }).append('\n')
            }
        }.toByteArray(MediaTypes.charset(contentType))
    }

    private class Column(val path: List<String>) {
        val name = path.joinToString(".")
    }

    private fun cell(row: JsonElement, column: Column): String {
        var value = row
        for (key in column.path) {
            if (value is JsonNull) return ""
            value = checkNotNull((value as? JsonObject)?.get(key)) {
                "Cannot write CSV column '${column.name}' because the serializer omitted a field"
            }
        }
        if (value is JsonArray) return escape(value.joinToString(";") { it.jsonPrimitive.contentOrNull.orEmpty() })
        val scalar = value.jsonPrimitive
        return if (scalar.isString) escape(scalar.content) else scalar.contentOrNull.orEmpty()
    }

    private fun escape(text: String) = if (escapeFormulas && text.isNotEmpty() && text[0] in "=+-@\t\r") "'$text" else text

    private fun quote(text: String): String =
        if (text.any { it in ",\"\r\n" }) "\"" + text.replace("\"", "\"\"") + "\"" else text

    private fun columns(type: KType): List<Column>? {
        if (!type.isConcrete()) return null
        val descriptor = json.serializersModule.serializerOrNull(type)?.descriptor ?: return null
        val row = if (descriptor.kind == StructureKind.LIST) descriptor.element(0) else descriptor
        if (row.kind != StructureKind.CLASS || row.isInline) return null
        return columns(row, emptyList(), emptySet())?.takeIf { it.isNotEmpty() && it.distinctBy(Column::name).size == it.size }
    }

    private fun SerialDescriptor.element(index: Int): SerialDescriptor {
        val element = getElementDescriptor(index)
        if (element.kind != SerialKind.CONTEXTUAL) return element
        return json.serializersModule.getContextualDescriptor(element) ?: element
    }

    private fun columns(type: SerialDescriptor, path: List<String>, parents: Set<SerialDescriptor>): List<Column>? = when {
        type.isInline -> columns(type.element(0), path, parents)
        type.kind is PrimitiveKind || type.kind == SerialKind.ENUM -> listOf(Column(path))
        type.kind == StructureKind.LIST -> {
            var item = type.element(0)
            while (item.isInline) item = item.element(0)
            if (item.kind is PrimitiveKind || item.kind == SerialKind.ENUM) listOf(Column(path)) else null
        }
        type.kind == StructureKind.CLASS && type !in parents -> (0 until type.elementsCount).flatMap { index ->
            val serialName = type.getElementName(index)
            val key = json.configuration.namingStrategy?.serialNameForJson(type, index, serialName) ?: serialName
            columns(type.element(index), path + key, parents + type) ?: return null
        }
        else -> null
    }

    internal companion object {
        const val SUPPORTED_ROWS = "A CSV row can contain plain values, lists of plain values, and nested objects made of them"
    }
}
