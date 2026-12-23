package org.vaxcer.web.resource

import org.vaxcer.runtime.BlockingDispatcher
import org.vaxcer.web.WebHandler
import org.vaxcer.web.error.ResponseStatusException
import org.vaxcer.web.http.HttpHeader
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.IMF_FIXDATE
import org.vaxcer.web.routing.PathDecoder
import org.vaxcer.web.routing.PathPattern
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.JarURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Serves files for GET and HEAD requests that match no route.
 *
 * - [locations] are searched in order. Use `classpath:static` for resources packaged with the application
 *   or `file:/var/www` for a directory.
 * - [pathPrefix] is the URL path where the files start, for example `/` or `/assets`.
 * - A request for a directory path, such as `/`, serves its `index.html`.
 * - Paths with `.` or `..` segments, backslashes, or NUL characters return 404, so a request cannot leave a location.
 * - Responses carry `Last-Modified` when the source knows it and an `ETag` built from the size and modification time.
 *   `If-None-Match` returns 304 and takes precedence over `If-Modified-Since`.
 * - A single `Range` such as `bytes=0-1023`, `bytes=1024-`, or `bytes=-512` returns 206. A range outside the file returns 416.
 *   A request with several ranges, or an `If-Range` that does not match, gets the whole file.
 * - With [precompressed], a request that accepts `br` or `gzip` gets `app.js.br` or `app.js.gz` instead of `app.js`
 *   when that file exists in the same location. Such a response has no range support.
 */
public class StaticResources(
    locations: List<String>,
    pathPrefix: String = "/",
    private val cacheControl: String? = null,
    private val classLoader: ClassLoader = Thread.currentThread().contextClassLoader ?: StaticResources::class.java.classLoader,
    private val precompressed: Boolean = false,
) : WebHandler.NotFoundHandler {
    private val prefix: List<String> = PathPattern.parse(pathPrefix.ifEmpty { "/" }).raw.split('/').filter { it.isNotEmpty() }
    private val sources: List<Source> = locations.map(::source)

    override suspend fun handle(request: HttpRequest): HttpResponse? {
        val relative = relativePath(request.path) ?: return null
        val encodings = if (precompressed) acceptedEncodings(request.headers["Accept-Encoding"]) else emptyList()
        val (resource, encoding) = withContext(BlockingDispatcher.dispatcher) { find(relative, encodings) } ?: return null

        val headers = HttpHeaders.of(HttpHeaders.CONTENT_TYPE to contentType(relative.substringAfterLast('/')))
        cacheControl?.let { headers[HttpHeader.CACHE_CONTROL] = it }
        if (precompressed) headers["Vary"] = "Accept-Encoding"
        encoding?.let { headers["Content-Encoding"] = it }
        return serve(resource, request, headers, encoding)
    }

    /** Finds the file in the first location that has it, and a precompressed variant from the same location. */
    private fun find(relative: String, encodings: List<String>): Pair<Resource, String?>? {
        for (source in sources) {
            val original = source.find(relative) ?: continue
            for (encoding in encodings) {
                val variant = source.find(relative + ENCODING_EXTENSIONS.getValue(encoding)) ?: continue
                original.close()
                return variant to encoding
            }
            return original to null
        }
        return null
    }

    /** Returns the decoded path below [prefix], or null if the request is outside it or has an unsafe segment. */
    internal fun relativePath(rawPath: String): String? {
        val segments = try {
            rawPath.split('/').filter { it.isNotEmpty() }.map(PathDecoder::decode)
        } catch (_: RuntimeException) {
            return null
        }
        if (segments.size < prefix.size || segments.subList(0, prefix.size) != prefix) return null
        val rest = segments.drop(prefix.size)
        if (rest.any { it == "." || it == ".." || '/' in it || '\\' in it || '\u0000' in it }) return null
        val directory = rest.isEmpty() || rawPath.endsWith("/")
        return (rest + if (directory) listOf("index.html") else emptyList()).joinToString("/")
    }

    private fun source(location: String): Source = when {
        location.startsWith("classpath:") -> ClasspathSource(location.removePrefix("classpath:").trim('/'), classLoader)
        location.startsWith("file:") -> FileSource(Path.of(location.removePrefix("file:")).toAbsolutePath().normalize())
        else -> throw IllegalArgumentException("Static resource location must start with classpath: or file: ($location)")
    }

    private interface Source {
        fun find(relative: String): Resource?
    }

    private interface Resource {
        /** Size in bytes, or -1 if unknown. */
        val length: Long
        val lastModified: Instant?
        fun open(): InputStream
        fun close() {}
    }

    private class FileSource(private val root: Path) : Source {
        override fun find(relative: String): Resource? {
            val file = try {
                root.resolve(relative).normalize()
            } catch (_: java.nio.file.InvalidPathException) {
                return null
            }
            if (!file.startsWith(root) || !Files.isRegularFile(file)) return null
            // Reject a symbolic link that points outside the root.
            if (!file.toRealPath().startsWith(root.toRealPath())) return null
            return FileResource(file)
        }
    }

    private class FileResource(private val file: Path) : Resource {
        override val length = Files.size(file)
        override val lastModified: Instant = Files.getLastModifiedTime(file).toInstant()
        override fun open(): InputStream = Files.newInputStream(file)
    }

    private class ClasspathSource(private val base: String, private val loader: ClassLoader) : Source {
        override fun find(relative: String): Resource? {
            val url: URL = loader.getResource(if (base.isEmpty()) relative else "$base/$relative") ?: return null
            // A classpath directory also resolves to a URL. Serve regular files only.
            // Reading the length of a file: connection can open the file, and a 304 response never closes it.
            if (url.protocol == "file") return Path.of(url.toURI()).takeIf { Files.isRegularFile(it) }?.let(::FileResource)
            val connection = url.openConnection()
            if (connection is JarURLConnection && connection.jarEntry?.isDirectory != false) return null
            return object : Resource {
                override val length = connection.contentLengthLong
                override val lastModified: Instant? = connection.lastModified.takeIf { it > 0 }?.let(Instant::ofEpochMilli)
                override fun open(): InputStream = connection.getInputStream()
                override fun close() {
                    if (connection is JarURLConnection && !connection.useCaches) runCatching { connection.jarFile.close() }
                }
            }
        }
    }

    public companion object {
        private val UNSATISFIABLE = LongRange(-1, -1)
        private val ENCODING_EXTENSIONS = mapOf("br" to ".br", "gzip" to ".gz")
        private const val BUFFERED_LIMIT = 1024L * 1024
        private const val CHUNK = 64 * 1024

        private val TYPES = mapOf(
            "html" to "text/html; charset=UTF-8", "htm" to "text/html; charset=UTF-8",
            "css" to "text/css; charset=UTF-8", "js" to "text/javascript; charset=UTF-8", "mjs" to "text/javascript; charset=UTF-8",
            "json" to "application/json", "map" to "application/json", "txt" to "text/plain; charset=UTF-8",
            "xml" to "application/xml", "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg",
            "gif" to "image/gif", "webp" to "image/webp", "avif" to "image/avif", "ico" to "image/x-icon",
            "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf", "otf" to "font/otf",
            "pdf" to "application/pdf", "wasm" to "application/wasm", "mp4" to "video/mp4", "webm" to "video/webm",
            "mp3" to "audio/mpeg", "wav" to "audio/wav", "csv" to "text/csv; charset=UTF-8", "webmanifest" to "application/manifest+json",
        )

        /** Applies conditional and range requests. Headers already set by the caller are kept. */
        private suspend fun serve(resource: Resource, request: HttpRequest, headers: HttpHeaders, encoding: String?): HttpResponse {
            val modified = resource.lastModified
            if (modified != null && "Last-Modified" !in headers) headers["Last-Modified"] = IMF_FIXDATE.format(modified)
            val etag = headers["ETag"] ?: if (modified != null && resource.length >= 0) etag(resource.length, modified, encoding) else null
            etag?.let { headers["ETag"] = it }

            if (notModified(request, etag, modified)) {
                resource.close()
                return HttpResponse(HttpStatus.NOT_MODIFIED, headers)
            }
            val length = resource.length
            if (length < 0 || encoding != null) return body(resource, headers, HttpStatus.OK, 0, length)

            headers["Accept-Ranges"] = "bytes"
            val range = request.headers["Range"]?.takeIf { request.method == HttpMethod.GET && ifRangeMatches(request, etag, modified) }
            return when (val bounds = range?.let { parseRange(it, length) }) {
                null -> body(resource, headers, HttpStatus.OK, 0, length)
                UNSATISFIABLE -> {
                    resource.close()
                    headers["Content-Range"] = "bytes */$length"
                    HttpResponse(HttpStatus.valueOf(416), headers)
                }
                else -> {
                    headers["Content-Range"] = "bytes ${bounds.first}-${bounds.last}/$length"
                    body(resource, headers, HttpStatus.valueOf(206), bounds.first, bounds.last - bounds.first + 1)
                }
            }
        }

        /** Sends [file] for a controller. Conditional and range requests apply to a 200 response to GET or HEAD. A missing file returns 404. */
        internal suspend fun file(file: Path, request: HttpRequest, status: HttpStatus, headers: HttpHeaders): HttpResponse {
            val resource = withContext(BlockingDispatcher.dispatcher) { if (Files.isRegularFile(file)) FileResource(file) else null }
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "File not found")
            if (HttpHeaders.CONTENT_TYPE !in headers) headers[HttpHeaders.CONTENT_TYPE] = contentType(file.fileName.toString())
            val readable = request.method == HttpMethod.GET || request.method == HttpMethod.HEAD
            return if (status.code == 200 && readable) serve(resource, request, headers, null) else body(resource, headers, status, 0, resource.length)
        }

        /** Reads [count] bytes from [start], or the whole resource if [count] is -1. Streams large bodies in chunks. */
        private suspend fun body(resource: Resource, headers: HttpHeaders, status: HttpStatus, start: Long, count: Long): HttpResponse {
            if (count in 0..BUFFERED_LIMIT) {
                val bytes = withContext(BlockingDispatcher.dispatcher) {
                    resource.open().use { input ->
                        input.skipNBytes(start)
                        input.readNBytes(count.toInt())
                    }
                }
                return HttpResponse(status, headers, bytes)
            }
            // A known length lets the client show progress and lets the connection stay open without chunked encoding.
            if (count >= 0) headers[HttpHeaders.CONTENT_LENGTH] = count.toString()
            val chunks = flow {
                currentCoroutineContext().ensureActive()
                resource.open().use { input ->
                    input.skipNBytes(start)
                    var remaining = if (count < 0) Long.MAX_VALUE else count
                    val buffer = ByteArray(CHUNK)
                    while (remaining > 0) {
                        val read = input.read(buffer, 0, minOf(CHUNK.toLong(), remaining).toInt())
                        if (read < 0) break
                        if (read > 0) emit(buffer.copyOf(read))
                        remaining -= read
                    }
                }
            }.flowOn(BlockingDispatcher.dispatcher).buffer(0) // The default buffer reads 64 chunks ahead of a slow client.
            return HttpResponse(status, headers, stream = chunks)
        }

        private fun notModified(request: HttpRequest, etag: String?, modified: Instant?): Boolean {
            val noneMatch = request.headers.getAll("If-None-Match")
            if (noneMatch.isNotEmpty()) {
                if (noneMatch.singleOrNull()?.trim() == "*") return true
                // Weak comparison (RFC 9110 13.1.2): ignore the W/ prefix.
                return etag != null && noneMatch.any { line ->
                    line.split(',').any { it.trim().removePrefix("W/") == etag.removePrefix("W/") }
                }
            }
            val since = request.headers["If-Modified-Since"]?.let(::parseDate) ?: return false
            return modified != null && !modified.truncatedTo(ChronoUnit.SECONDS).isAfter(since)
        }

        /** `If-Range` needs a strong ETag match or the exact `Last-Modified` date. Without the header, the range applies. */
        private fun ifRangeMatches(request: HttpRequest, etag: String?, modified: Instant?): Boolean {
            val value = request.headers["If-Range"]?.trim() ?: return true
            if (value.startsWith('"')) return value == etag
            val date = parseDate(value) ?: return false
            return modified != null && modified.truncatedTo(ChronoUnit.SECONDS) == date
        }

        /** Returns the inclusive byte range, [UNSATISFIABLE], or null to ignore the header and send the whole file. */
        internal fun parseRange(header: String, length: Long): LongRange? {
            if (!header.startsWith("bytes=", ignoreCase = true)) return null
            val spec = header.substring(6).trim()
            if (',' in spec) return null
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val first = spec.substring(0, dash).trim()
            val last = spec.substring(dash + 1).trim()
            if (first.isEmpty()) {
                val suffix = last.toLongOrNull()?.takeIf { it >= 0 } ?: return null
                if (suffix == 0L || length == 0L) return UNSATISFIABLE
                return maxOf(0, length - suffix) until length
            }
            val start = first.toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val end = if (last.isEmpty()) length - 1 else last.toLongOrNull()?.takeIf { it >= start } ?: return null
            if (start >= length) return UNSATISFIABLE
            return start..minOf(end, length - 1)
        }

        private fun parseDate(value: String): Instant? = runCatching { ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()

        private fun etag(length: Long, modified: Instant, encoding: String?): String =
            "\"" + modified.toEpochMilli().toString(16) + "-" + length.toString(16) + (encoding?.let { "-$it" } ?: "") + "\""

        /** Returns `br` and `gzip` in the client's order of preference, without those it refuses with `q=0`. */
        internal fun acceptedEncodings(header: String?): List<String> {
            if (header.isNullOrBlank()) return emptyList()
            return header.split(',').mapNotNull { item ->
                val name = item.substringBefore(';').trim().lowercase()
                val q = item.substringAfter(";", "").split(';').firstNotNullOfOrNull {
                    it.trim().takeIf { p -> p.startsWith("q=", ignoreCase = true) }?.substring(2)?.toDoubleOrNull()
                } ?: 1.0
                if (name in ENCODING_EXTENSIONS && q > 0) name to q else null
            }.sortedByDescending { it.second }.map { it.first }
        }

        /** Returns the media type for a file name from its extension, or `application/octet-stream`. */
        public fun contentType(fileName: String): String =
            TYPES[fileName.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"
    }
}
