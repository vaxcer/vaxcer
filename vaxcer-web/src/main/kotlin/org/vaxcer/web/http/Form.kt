package org.vaxcer.web.http

import org.vaxcer.runtime.BlockingDispatcher
import org.vaxcer.runtime.currentRequestContextOrNull
import org.vaxcer.web.error.ResponseStatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * A file uploaded in a `multipart/form-data` request.
 * A small file stays in memory. A file larger than [MultipartConfig.fileSizeThreshold] is written to a temporary file,
 * which the server deletes after the handler returns. Call [transferTo] to keep it.
 */
public class FilePart internal constructor(
    /** The form field name. */
    public val name: String,
    /** The file name that the client sent. Do not use it as a path without validation. */
    public val filename: String,
    /** The part's `Content-Type`, or `application/octet-stream` if the client did not send one. */
    public val contentType: String,
    /** The content size in bytes. */
    public val size: Long,
    private val content: ByteArray?,
    @Volatile private var file: Path?,
) {
    /** Creates a part held in memory, for example in a test. */
    public constructor(name: String, filename: String, contentType: String, content: ByteArray) :
        this(name, filename, contentType, content.size.toLong(), content, null)

    /** Reads the whole content. For a large file, prefer [inputStream] or [transferTo]. */
    public suspend fun bytes(): ByteArray =
        content ?: withContext(BlockingDispatcher.dispatcher) { Files.readAllBytes(checkNotNull(file)) }

    /** Opens the content for reading. The caller closes the stream. Reading a spooled file blocks, so read it off the event loop. */
    public fun inputStream(): InputStream = content?.let(::ByteArrayInputStream) ?: Files.newInputStream(checkNotNull(file))

    /** Writes the content to [target] and replaces an existing file. Moves a temporary file instead of copying it when possible. */
    public suspend fun transferTo(target: Path) {
        withContext(BlockingDispatcher.dispatcher) {
            if (content != null) {
                Files.write(target, content)
            } else {
                file = Files.move(checkNotNull(file), target, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    override fun toString(): String = "FilePart($name, $filename, $contentType, $size bytes)"
}

/**
 * Limits for form bodies. [WebHandler][org.vaxcer.web.WebHandler] applies them to each request.
 *
 * - [maxFileSize] limits each file part.
 * - [maxRequestSize] limits the whole multipart or URL-encoded body.
 * - A file larger than [fileSizeThreshold] is written to a temporary file in [location], or in `java.io.tmpdir` if [location] is null.
 *   Only streaming routes write temporary files. A buffered body is already in memory.
 */
public class MultipartConfig(
    public val maxFileSize: Long = 10L * 1024 * 1024,
    public val maxRequestSize: Long = 10L * 1024 * 1024,
    public val fileSizeThreshold: Long = 256L * 1024,
    public val location: Path? = null,
) {
    init {
        require(maxFileSize > 0) { "maxFileSize must be positive: $maxFileSize" }
        require(maxRequestSize > 0) { "maxRequestSize must be positive: $maxRequestSize" }
        require(fileSizeThreshold >= 0) { "fileSizeThreshold must be nonnegative: $fileSizeThreshold" }
    }

    override fun toString(): String =
        "MultipartConfig(maxFileSize=$maxFileSize, maxRequestSize=$maxRequestSize, fileSizeThreshold=$fileSizeThreshold, location=$location)"
}

/**
 * Fields and files of an `application/x-www-form-urlencoded` or `multipart/form-data` request body.
 * Read it with [HttpRequest.form] or bind single values with `@FormField`.
 */
public class Form(
    public val fields: Map<String, List<String>>,
    public val files: Map<String, List<FilePart>> = emptyMap(),
) {
    /** Temporary files written while parsing. The server deletes them after the handler returns. */
    internal var temporaryFiles: List<Path> = emptyList()

    public fun field(name: String): String? = fields[name]?.firstOrNull()
    public fun file(name: String): FilePart? = files[name]?.firstOrNull()

    override fun toString(): String = "Form(fields=${fields.keys}, files=${files.keys})"

    public companion object {
        public val EMPTY: Form = Form(emptyMap())
        internal const val ATTRIBUTE = "org.vaxcer.web.form"
        internal const val CONFIG_ATTRIBUTE = "org.vaxcer.web.multipart"
        private val DEFAULT_CONFIG = MultipartConfig()

        /** Parses [body] by its [contentType]. Throws a 415 response exception for other media types, 413 when a limit is exceeded, and 400 for a malformed body. */
        public suspend fun parse(contentType: String?, body: ByteArray, config: MultipartConfig = DEFAULT_CONFIG): Form {
            if (body.size > config.maxRequestSize) throw tooLarge("The form body exceeds ${config.maxRequestSize} bytes")
            return when (mediaType(contentType)) {
                URLENCODED -> parseUrlEncoded(body)
                else -> MultipartParser(boundary(contentType), config, spool = false).run {
                    feed(body)
                    finish()
                }
            }
        }

        /** Parses a streaming body. Writes large files to temporary files when [spool] is true. */
        internal suspend fun parse(contentType: String?, body: RequestBodyStream, config: MultipartConfig, spool: Boolean): Form {
            body.contentLength?.let { if (it > config.maxRequestSize) throw tooLarge("The form body exceeds ${config.maxRequestSize} bytes") }
            return when (mediaType(contentType)) {
                URLENCODED -> parseUrlEncoded(body.readAll(config.maxRequestSize))
                else -> {
                    val parser = MultipartParser(boundary(contentType), config, spool)
                    try {
                        body.collect { parser.feed(it) }
                        parser.finish()
                    } catch (e: Throwable) {
                        parser.abort()
                        throw e
                    }
                }
            }
        }

        private fun mediaType(contentType: String?): String = when (val type = contentType?.let(::baseType)) {
            URLENCODED, MULTIPART -> type
            else -> throw ResponseStatusException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "Expected application/x-www-form-urlencoded or multipart/form-data, got ${contentType ?: "no Content-Type"}",
            )
        }

        private fun boundary(contentType: String?): String = MediaTypes.parameter(contentType!!, "boundary")
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "The multipart Content-Type has no boundary")

        internal fun tooLarge(message: String) = ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, message)

        internal fun parseUrlEncoded(body: ByteArray): Form {
            if (body.isEmpty()) return EMPTY
            val fields = LinkedHashMap<String, MutableList<String>>()
            var count = 0
            for (pair in String(body, StandardCharsets.ISO_8859_1).split('&')) {
                if (pair.isEmpty()) continue
                if (++count > MAX_FIELDS) throw ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "The form has more than $MAX_FIELDS fields")
                val eq = pair.indexOf('=')
                val name = decode(if (eq < 0) pair else pair.substring(0, eq))
                val value = if (eq < 0) "" else decode(pair.substring(eq + 1))
                fields.getOrPut(name) { mutableListOf() }.add(value)
            }
            return Form(fields)
        }

        private fun decode(text: String): String = try {
            // The body was read as ISO-8859-1, so convert the raw bytes back before percent-decoding them as UTF-8.
            URLDecoder.decode(String(text.toByteArray(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8), StandardCharsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed form encoding")
        }

        internal suspend fun cached(request: HttpRequest): Form {
            val context = currentRequestContextOrNull()
            (context?.get(ATTRIBUTE) as? Form)?.let { return it }
            val config = context?.get(CONFIG_ATTRIBUTE) as? MultipartConfig ?: DEFAULT_CONFIG
            val contentType = request.headers[HttpHeaders.CONTENT_TYPE]
            val stream = request.bodyStream
            // Without a request context nothing deletes temporary files, so keep every part in memory.
            val form = if (stream != null) parse(contentType, stream, config, spool = context != null) else parse(contentType, request.body, config)
            context?.set(ATTRIBUTE, form)
            return form
        }

        /** Deletes the temporary files of the form parsed in the current request. */
        internal suspend fun deleteTemporaryFiles() {
            val form = currentRequestContextOrNull()?.get(ATTRIBUTE) as? Form ?: return
            if (form.temporaryFiles.isEmpty()) return
            withContext(NonCancellable + Dispatchers.IO) { form.temporaryFiles.forEach { runCatching { Files.deleteIfExists(it) } } }
        }

        internal const val MAX_FIELDS = 1000
        private const val URLENCODED = "application/x-www-form-urlencoded"
        private const val MULTIPART = "multipart/form-data"
    }
}

/**
 * Parses the request body as a form. Within a request, repeated calls reuse the first result.
 * A controller method with a `Form` or `@FormField` parameter reads the body as a stream, so large files go to temporary files.
 * In a functional route, register the route with `streamingBody = true` to get the same behavior. Otherwise the body is buffered
 * and limited by `vaxcer.server.max-content-length`.
 */
public suspend fun HttpRequest.form(): Form = Form.cached(this)

/** Returns the lowercase media type without parameters. */
internal fun baseType(contentType: String): String = contentType.substringBefore(';').trim().lowercase()

internal object MediaTypes {
    /** Use UTF-8 when the content type omits the charset. Reject invalid or unsupported names. */
    fun charset(contentType: String?): Charset =
        parameter(contentType.orEmpty(), "charset")?.let(Charset::forName) ?: Charsets.UTF_8

    /**
     * Returns a parameter of a header value such as `multipart/form-data; boundary="abc"` or `form-data; filename="a;b.txt"`.
     * A quoted value can contain `;` and backslash escapes (RFC 9110 5.6.4).
     */
    fun parameter(header: String, name: String): String? {
        forEachParameter(header) { key, value -> if (key.equals(name, ignoreCase = true)) return value }
        return null
    }

    fun parameters(header: String): Map<String, String> = buildMap {
        forEachParameter(header) { key, value -> putIfAbsent(key.lowercase(), value) }
    }

    private inline fun forEachParameter(header: String, consume: (String, String) -> Unit) {
        var i = header.indexOf(';')
        while (i in header.indices) {
            var eq = i + 1
            while (eq < header.length && header[eq] != '=' && header[eq] != ';') eq++
            if (eq == header.length) return
            if (header[eq] == ';') {
                i = eq
                continue
            }
            val key = header.substring(i + 1, eq).trim()
            val value = StringBuilder()
            var quoted = false
            var j = eq + 1
            while (j < header.length && (header[j] == ' ' || header[j] == '\t')) j++
            if (j < header.length && header[j] == '"') {
                quoted = true
                j++
                while (j < header.length && header[j] != '"') {
                    if (header[j] == '\\' && j + 1 < header.length) j++
                    value.append(header[j++])
                }
                j = header.indexOf(';', j).let { if (it < 0) header.length else it }
            } else {
                val end = header.indexOf(';', j).let { if (it < 0) header.length else it }
                value.append(header, j, end)
                j = end
            }
            consume(key, if (quoted) value.toString() else value.toString().trim())
            i = j
        }
    }
}

/**
 * Parses a `multipart/form-data` body (RFC 7578) incrementally, one chunk at a time. Searches for delimiters in linear time.
 *
 * Text fields and small files stay in memory up to [MEMORY_LIMIT] in total. When [spool] is true, a file larger than
 * the threshold, or one that would exceed the memory limit, goes to a temporary file. Call [abort] if parsing fails.
 */
internal class MultipartParser(boundary: String, private val config: MultipartConfig, private val spool: Boolean) {
    private val delimiter = "\r\n--$boundary".toByteArray(StandardCharsets.ISO_8859_1)
    private val failure = KmpTable(delimiter)

    // Unprocessed input is buffer[offset, offset + length). Indexes in this class are relative to offset.
    // It starts with CRLF so that a delimiter at the start of the body matches like any other.
    private var buffer = ByteArray(4096).also { it[0] = '\r'.code.toByte(); it[1] = '\n'.code.toByte() }
    private var offset = 0
    private var length = 2
    private var state = State.PREAMBLE
    private var received = 0L
    private var memory = 0L
    private var parts = 0
    private var part: Part? = null
    private val fields = LinkedHashMap<String, MutableList<String>>()
    private val files = LinkedHashMap<String, MutableList<FilePart>>()
    private val temporaryFiles = ArrayList<Path>()

    init {
        if (boundary.isEmpty() || boundary.length > 200) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid multipart boundary")
    }

    suspend fun feed(chunk: ByteArray) {
        received += chunk.size
        if (received > config.maxRequestSize) throw Form.tooLarge("The form body exceeds ${config.maxRequestSize} bytes")
        if (state == State.END) return // Ignore the epilogue.
        append(chunk)
        process()
    }

    fun finish(): Form {
        if (state != State.END) malformed("the closing boundary is missing")
        return Form(fields, files).also { it.temporaryFiles = temporaryFiles }
    }

    /** Closes and deletes temporary files after a failure. */
    suspend fun abort() {
        val open = part
        part = null
        if (temporaryFiles.isEmpty() && open?.channel == null) return
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { open?.channel?.close() }
            temporaryFiles.forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private suspend fun process() {
        while (true) {
            when (state) {
                State.PREAMBLE -> {
                    val index = findDelimiter(0) ?: return discard(length - delimiter.size - 1)
                    if (index < 0) return
                    consume(index + delimiter.size)
                    state = if (startsWith(0, DASH_DASH)) State.END else State.HEADERS
                }
                State.HEADERS -> {
                    // The buffer starts with the CRLF that ends the delimiter line, so an empty header block also matches.
                    val end = indexOf(HEADER_END)
                    if (end < 0) {
                        if (length > MAX_HEADER_BLOCK) malformed("part headers exceed $MAX_HEADER_BLOCK bytes")
                        return
                    }
                    startPart(String(buffer, offset + 2, maxOf(0, end - 2), StandardCharsets.UTF_8))
                    consume(end + HEADER_END.size)
                    state = State.BODY
                }
                State.BODY -> {
                    val index = findDelimiter(0)
                    if (index == null) {
                        // Keep a tail that may be the start of a delimiter and its two-byte suffix.
                        val safe = length - delimiter.size - 1
                        if (safe > 0) write(safe)
                        return
                    }
                    if (index < 0) {
                        if (-index - 1 > 0) write(-index - 1)
                        return
                    }
                    write(index)
                    endPart()
                    consume(delimiter.size)
                    state = if (startsWith(0, DASH_DASH)) State.END else State.HEADERS
                }
                State.END -> return
            }
        }
    }

    /**
     * Finds the next delimiter followed by `--` or CRLF. Returns its index, null if there is none,
     * or `-(index + 1)` if a delimiter matches but its suffix has not arrived yet.
     */
    private fun findDelimiter(from: Int): Int? {
        var start = from
        while (true) {
            val index = find(start)
            if (index < 0) return null
            val after = index + delimiter.size
            if (after + 2 > length) return -(index + 1)
            if (startsWith(after, DASH_DASH) || startsWith(after, CRLF)) return index
            start = index + 1
        }
    }

    private fun startPart(block: String) {
        if (++parts > Form.MAX_FIELDS) throw Form.tooLarge("The form has more than ${Form.MAX_FIELDS} parts")
        val headers = HashMap<String, String>()
        for (line in block.split("\r\n")) {
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val disposition = headers["content-disposition"] ?: malformed("a part has no Content-Disposition")
        // Skip parts other than form-data, but still read their content.
        val formData = disposition.substringBefore(';').trim().equals("form-data", ignoreCase = true)
        val name = if (formData) MediaTypes.parameter(disposition, "name") ?: malformed("a part has no name") else ""
        part = Part(name, if (formData) filename(disposition) else null, headers["content-type"] ?: "application/octet-stream", skip = !formData)
    }

    private suspend fun write(count: Int) {
        part?.write(buffer, offset, count)
        consume(count)
    }

    private suspend fun endPart() {
        val current = part ?: return
        part = null
        if (current.skip) return
        if (current.filename == null) {
            fields.getOrPut(current.name) { mutableListOf() }.add(current.memory!!.toString(StandardCharsets.UTF_8))
        } else {
            files.getOrPut(current.name) { mutableListOf() }.add(current.close())
        }
    }

    /** Prefers the RFC 5987 `filename*` parameter, then `filename`. */
    private fun filename(disposition: String): String? {
        MediaTypes.parameter(disposition, "filename*")?.let { encoded ->
            val quote = encoded.indexOf("''")
            if (quote > 0 && encoded.substring(0, quote).equals("UTF-8", ignoreCase = true)) {
                runCatching { return URLDecoder.decode(encoded.substring(quote + 2).replace("+", "%2B"), StandardCharsets.UTF_8) }
            }
        }
        return MediaTypes.parameter(disposition, "filename")
    }

    private inner class Part(val name: String, val filename: String?, val contentType: String, val skip: Boolean) {
        var memory: ByteArrayOutputStream? = ByteArrayOutputStream()
        var channel: FileChannel? = null
        private var path: Path? = null
        private var size = 0L
        private val pending = ByteArrayOutputStream()

        suspend fun write(bytes: ByteArray, from: Int, count: Int) {
            if (skip || count == 0) return
            size += count
            if (filename == null) {
                reserve(count, "Form fields exceed $MEMORY_LIMIT bytes in total")
                memory!!.write(bytes, from, count)
                return
            }
            if (size > config.maxFileSize) throw Form.tooLarge("File '$filename' exceeds ${config.maxFileSize} bytes")
            val buffered = memory
            if (buffered != null) {
                if (!spool || (size <= config.fileSizeThreshold && this@MultipartParser.memory + count <= MEMORY_LIMIT)) {
                    reserve(count, "Uploaded files exceed $MEMORY_LIMIT bytes in memory")
                    buffered.write(bytes, from, count)
                    return
                }
                openFile()
                this@MultipartParser.memory -= buffered.size()
                buffered.writeTo(pending)
                memory = null
            }
            pending.write(bytes, from, count)
            if (pending.size() >= FLUSH_SIZE) flush()
        }

        suspend fun close(): FilePart {
            val buffered = memory
            if (buffered != null) return FilePart(name, filename!!, contentType, size, buffered.toByteArray(), null)
            try {
                flush()
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { channel?.close() }
                channel = null
            }
            return FilePart(name, filename!!, contentType, size, null, path)
        }

        /** Counts memory use on a streaming body. A buffered body is already in memory, so it has no limit here. */
        private fun reserve(count: Int, message: String) {
            if (!spool) return
            this@MultipartParser.memory += count
            if (this@MultipartParser.memory > MEMORY_LIMIT) throw Form.tooLarge(message)
        }

        private suspend fun openFile() {
            withContext(BlockingDispatcher.dispatcher) {
                val directory = config.location ?: Path.of(System.getProperty("java.io.tmpdir"))
                Files.createDirectories(directory)
                val file = Files.createTempFile(directory, "vaxcer-upload-", ".tmp")
                temporaryFiles.add(file)
                path = file
                channel = FileChannel.open(file, StandardOpenOption.WRITE)
            }
        }

        private suspend fun flush() {
            if (pending.size() == 0) return
            val data = ByteBuffer.wrap(pending.toByteArray())
            pending.reset()
            val target = checkNotNull(channel)
            withContext(BlockingDispatcher.dispatcher) { while (data.hasRemaining()) target.write(data) }
        }
    }

    private fun append(chunk: ByteArray) {
        if (offset + length + chunk.size > buffer.size) {
            // Move the unprocessed bytes to the front, and grow the buffer only if they still do not fit.
            if (length + chunk.size > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, length + chunk.size))
            buffer.copyInto(buffer, 0, offset, offset + length)
            offset = 0
        }
        chunk.copyInto(buffer, offset + length)
        length += chunk.size
    }

    private fun consume(count: Int) {
        offset += count
        length -= count
    }

    private fun discard(count: Int) {
        if (count > 0) consume(count)
    }

    /** Returns the index of the next delimiter at or after [from], or -1. */
    private fun find(from: Int): Int {
        var matched = 0
        for (i in from until length) {
            val byte = buffer[offset + i]
            while (matched > 0 && byte != delimiter[matched]) matched = failure.table[matched - 1]
            if (byte == delimiter[matched]) matched++
            if (matched == delimiter.size) return i - delimiter.size + 1
        }
        return -1
    }

    private fun indexOf(pattern: ByteArray): Int {
        for (i in 0..length - pattern.size) if (startsWith(i, pattern)) return i
        return -1
    }

    private fun startsWith(position: Int, prefix: ByteArray): Boolean {
        if (position < 0 || position + prefix.size > length) return false
        for (i in prefix.indices) if (buffer[offset + position + i] != prefix[i]) return false
        return true
    }

    private fun malformed(reason: String): Nothing = throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed multipart body: $reason")

    private enum class State { PREAMBLE, HEADERS, BODY, END }

    private class KmpTable(pattern: ByteArray) {
        val table = IntArray(pattern.size)

        init {
            var k = 0
            for (i in 1 until pattern.size) {
                while (k > 0 && pattern[i] != pattern[k]) k = table[k - 1]
                if (pattern[i] == pattern[k]) k++
                table[i] = k
            }
        }
    }

    private companion object {
        val CRLF = "\r\n".toByteArray()
        val DASH_DASH = "--".toByteArray()
        val HEADER_END = "\r\n\r\n".toByteArray()
        const val MAX_HEADER_BLOCK = 16 * 1024
        const val MEMORY_LIMIT = 10L * 1024 * 1024
        const val FLUSH_SIZE = 64 * 1024
    }
}
