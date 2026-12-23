package org.vaxcer.web.http

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.ByteArrayOutputStream

internal fun isNdjson(contentType: String): Boolean =
    baseType(contentType) in NDJSON_TYPES

internal val NDJSON_TYPES = setOf("application/x-ndjson", "application/jsonl", "application/json-lines")

/** Splits UTF-8 byte chunks before decoding. Accepts LF, CRLF, and a final unterminated line. */
internal fun Flow<ByteArray>.bodyLines(limit: Long, tooLarge: () -> Exception): Flow<ByteArray> = flow {
    val line = ByteArrayOutputStream()

    fun append(chunk: ByteArray, start: Int, end: Int) {
        val size = end - start
        if (size == 0) return
        val total = line.size().toLong() + size
        // A CR immediately before LF is part of the delimiter, including when LF arrives in the next chunk.
        val contentBytes = if (chunk[end - 1] == '\r'.code.toByte()) total - 1 else total
        if (contentBytes > limit) throw tooLarge()
        line.write(chunk, start, size)
    }

    suspend fun flush() {
        val bytes = line.toByteArray()
        line.reset()
        val size = if (bytes.lastOrNull() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
        if ((0 until size).any { bytes[it] != ' '.code.toByte() && bytes[it] != '\t'.code.toByte() }) {
            emit(if (size == bytes.size) bytes else bytes.copyOf(size))
        }
    }

    collect { chunk ->
        var start = 0
        for (i in chunk.indices) {
            if (chunk[i] == '\n'.code.toByte()) {
                append(chunk, start, i)
                flush()
                start = i + 1
            }
        }
        append(chunk, start, chunk.size)
    }
    flush()
}
