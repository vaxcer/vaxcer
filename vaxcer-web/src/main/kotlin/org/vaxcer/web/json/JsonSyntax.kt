package org.vaxcer.web.json

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonConfiguration

/**
 * The streaming decoder skips unknown fields without checking their syntax.
 * Check the original tokens so duplicate keys cannot hide invalid values and DTO errors keep their full paths.
 */
internal class JsonSyntax(private val input: String, private val config: JsonConfiguration) {
    private var index = 0

    fun validate() {
        value(0)
        require(next() == null)
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun value(depth: Int) {
        when (val token = next()) {
            '"' -> string()
            '{', '[' -> {
                require(depth < config.maxNestingDepth)
                val end = if (token == '{') '}' else ']'
                index++
                if (next() != end) {
                    while (true) {
                        if (token == '{') {
                            if (next() == '"') string() else unquoted()
                            require(next() == ':')
                            index++
                        }
                        value(depth + 1)
                        if (next() != ',') break
                        index++
                        if (config.allowTrailingComma && next() == end) break
                    }
                }
                require(next() == end)
                index++
            }
            else -> {
                if (config.isLenient) return unquoted()
                val start = index
                while (index < input.length && input[index] !in " \t\r\n,]}/") index++
                when (val literal = input.substring(start, index)) {
                    "null", "true", "false" -> Unit
                    "NaN", "Infinity", "-Infinity" -> require(config.allowSpecialFloatingPointValues)
                    else -> require(jsonNumber.matches(literal))
                }
            }
        }
    }

    private fun unquoted() {
        require(config.isLenient)
        val start = index
        while (index < input.length && input[index] > ' ' && input[index] !in ",:[]{}\"\\") index++
        require(index > start)
    }

    private fun string() {
        index++
        while (index < input.length) {
            when (input[index++]) {
                '"' -> return
                '\\' -> index++ // The decoder validates the escape sequence.
                in '\u0000'..'\u001f' -> throw IllegalArgumentException("Unescaped JSON control character")
            }
        }
        throw IllegalArgumentException("Unterminated JSON string")
    }

    private fun next(): Char? {
        while (index < input.length) {
            when (val char = input[index]) {
                ' ', '\n', '\r', '\t' -> index++
                '/' -> {
                    if (!config.allowComments) return char
                    index = when (input.getOrNull(index + 1)) {
                        '/' -> input.indexOf('\n', index + 2).let { if (it < 0) input.length else it + 1 }
                        '*' -> input.indexOf("*/", index + 2).also { require(it >= 0) } + 2
                        else -> throw IllegalArgumentException("Invalid JSON comment")
                    }
                }
                else -> return char
            }
        }
        return null
    }
}
