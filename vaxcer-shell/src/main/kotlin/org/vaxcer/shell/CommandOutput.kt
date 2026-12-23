package org.vaxcer.shell

import org.vaxcer.web.json.JsonCodec
import kotlinx.coroutines.flow.Flow
import java.io.IOException
import java.io.PrintStream
import kotlin.reflect.KType

internal enum class OutputFormat { TEXT, TABLE, JSON, NDJSON }

/** Emits each stream element immediately. A table keeps only the current column names. */
internal class CommandOutput(private val codec: JsonCodec, private val out: PrintStream) {
    suspend fun write(result: Any?, requested: OutputFormat?, returnType: KType? = null) {
        if (result === Unit) return
        val format = requested ?: when (result) {
            is Flow<*> -> OutputFormat.NDJSON
            is Iterable<*> -> OutputFormat.TABLE
            else -> OutputFormat.TEXT
        }
        val rowType = if (result !is Flow<*> && result !is Iterable<*>) returnType else when (returnType?.classifier) {
            Flow::class -> returnType.arguments.singleOrNull()?.type
            Iterable::class, Collection::class, List::class, Set::class,
            ArrayList::class, HashSet::class, LinkedHashSet::class ->
                if (format == OutputFormat.JSON) returnType else returnType.arguments.singleOrNull()?.type
            else -> null
        }
        fun encode(row: Any?) = if (rowType == null) codec.write(row) else codec.write(row, rowType)

        val array = result is Flow<*> && format == OutputFormat.JSON
        if (array) out.print("[")
        var first = true
        var header: Set<String>? = null
        fun emitRow(row: Any?) {
            when (format) {
                OutputFormat.TEXT -> out.println(row)
                OutputFormat.TABLE -> {
                    val fields = columns(encode(row))
                    if (fields.keys != header) {
                        header = fields.keys.toSet()
                        out.println(fields.keys.joinToString("\t", transform = ::cell))
                    }
                    out.println(header.joinToString("\t") { cell(fields[it]) })
                }
                OutputFormat.JSON, OutputFormat.NDJSON -> {
                    if (array && !first) out.print(",")
                    out.write(encode(row))
                    if (!array) out.println()
                }
            }
            first = false
            // PrintStream swallows write failures. Stop collecting if the downstream reader closed its pipe.
            if (out.checkError()) throw IOException("Cannot write command output")
        }
        when {
            result is Flow<*> -> result.collect { emitRow(it) }
            result is Iterable<*> && format != OutputFormat.JSON -> result.forEach(::emitRow)
            else -> emitRow(result)
        }
        if (array) {
            out.println("]")
            if (out.checkError()) throw IOException("Cannot write command output")
        }
    }

    private fun columns(bytes: ByteArray): Map<String, Any?> {
        val value = codec.read(bytes, Any::class.java)
        return if (value is Map<*, *>) value.entries.associate { it.key.toString() to it.value }
        else mapOf("value" to value)
    }

    private fun cell(value: Any?): String =
        value.toString().replace("\t", "\\t").replace("\r", "\\r").replace("\n", "\\n")
}
