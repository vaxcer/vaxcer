package org.vaxcer.web.resource

import io.mockk.every
import io.mockk.mockk
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.URL
import java.net.URLClassLoader
import java.net.URLConnection
import java.net.URLStreamHandler
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StaticResourcesTest {
    @Test
    fun `when a path is resolved under a prefix then only safe descendants produce resource names`() {
        val resources = StaticResources(listOf("classpath:static"), "/assets")
        assertEquals("app.js", resources.relativePath("/assets/app.js"))
        assertEquals("index.html", resources.relativePath("/assets"))
        assertEquals("docs/index.html", resources.relativePath("/assets/docs/"))
        assertEquals("a b.txt", resources.relativePath("/assets/a%20b.txt"))
        assertNull(resources.relativePath("/other/app.js"))
        assertNull(resources.relativePath("/assets/../secret"))
        assertNull(resources.relativePath("/assets/%2e%2e/secret"))
        assertNull(resources.relativePath("/assets/a%2Fb"))
        assertNull(resources.relativePath("/assets/a%5Cb"))
        assertNull(resources.relativePath("/assets/a%00b"))
    }

    @Test
    fun `when a byte range extends past the end then it stops at the last byte`() {
        val resources = StaticResources(emptyList())
        assertEquals(2L..4L, StaticResources.parseRange("bytes=2-4", 10))
        assertEquals(8L..9L, StaticResources.parseRange("bytes=8-100", 10))
        assertEquals(7L..9L, StaticResources.parseRange("bytes=-3", 10))
        assertEquals(0L..9L, StaticResources.parseRange("bytes=-12", 10))
    }

    @Test
    fun `when a range begins past the last byte then the response gives the available length`() = runTest {
        val resources = resources("app.txt" to "hello")
        val response = resources.handle(request("Range" to "bytes=5-"))!!

        assertEquals(416, response.status.code)
        assertEquals("bytes */5", response.headers["Content-Range"])
    }

    @Test
    fun `when a range validator is stale then the response contains the whole resource`() = runTest {
        val resources = resources("app.txt" to "hello")
        val range = "Range" to "bytes=1-2"
        val partial = resources.handle(request(range))!!
        assertEquals(206, partial.status.code)
        assertEquals("el", partial.body.decodeToString())

        val full = resources.handle(request(range, "If-Range" to "\"stale\""))!!
        assertEquals(200, full.status.code)
        assertEquals("hello", full.body.decodeToString())
    }

    @Test
    fun `when a request sends both validators then the ETag takes precedence over the date`() = runTest {
        val resources = resources("app.txt" to "hello")
        val headers = resources.handle(request())!!.headers
        val etag = headers["ETag"]!!
        assertEquals(304, resources.handle(request("If-None-Match" to "W/$etag"))!!.status.code)
        val repeated = request("If-None-Match" to "\"old\"", "If-None-Match" to "W/$etag")
        assertEquals(304, resources.handle(repeated)!!.status.code)
        val stale = request("If-None-Match" to "\"old\"", "If-Modified-Since" to headers["Last-Modified"]!!)
        assertEquals(200, resources.handle(stale)!!.status.code)
    }

    @Test
    fun `when a wildcard validator is sent then resource existence determines the result`() = runTest {
        val resources = resources("app.txt" to "hello", lastModified = 0L)
        val wildcard = request("If-None-Match" to "*")
        assertNull(resources.handle(request())!!.headers["ETag"])
        assertEquals(304, resources.handle(wildcard)!!.status.code)
        assertNull(resources().handle(wildcard))
    }

    @Test
    fun `when a compressed variant is accepted then the response varies by encoding and omits byte ranges`() = runTest {
        val resources = resources("app.txt" to "plain", "app.txt.gz" to "compressed")
        val response = resources.handle(request("Accept-Encoding" to "gzip", "Range" to "bytes=0-1"))!!

        assertEquals(200, response.status.code)
        assertEquals("compressed", response.body.decodeToString())
        assertEquals("gzip", response.headers["Content-Encoding"])
        assertEquals("Accept-Encoding", response.headers["Vary"])
        assertNull(response.headers["Accept-Ranges"])
    }

    @Test
    fun `when encoding preferences differ then only accepted variants remain in priority order`() {
        assertEquals(listOf("br", "gzip"), StaticResources.acceptedEncodings("gzip;q=0.5, br, deflate"))
        assertEquals(listOf("gzip"), StaticResources.acceptedEncodings("br;q=0, gzip"))
        assertEquals(listOf("br"), StaticResources.acceptedEncodings("gzip;Q=0, br;q=0.5"))
    }

    @Test
    fun `when classpath files are not in an archive then only regular files are served and validators apply`(@TempDir directory: Path) = runTest {
        Files.writeString(directory.resolve("app.txt"), "content")
        Files.createDirectory(directory.resolve("folder"))
        URLClassLoader(arrayOf(directory.toUri().toURL()), null).use { loader ->
            val resources = StaticResources(listOf("classpath:"), classLoader = loader)
            val whole = resources.handle(request())!!
            assertEquals("content", whole.body.decodeToString())
            assertEquals(304, resources.handle(request("If-None-Match" to whole.headers["ETag"]!!))!!.status.code)
            assertNull(resources.handle(request(target = "/folder")))
        }
    }

    private fun request(vararg values: Pair<String, String>, target: String = "/app.txt") = mockk<HttpRequest> {
        every { path } returns target
        every { method } returns HttpMethod.GET
        every { headers } returns HttpHeaders.of(*values)
    }

    private fun resources(vararg files: Pair<String, String>, lastModified: Long = 1_000L): StaticResources {
        val contents = files.toMap()
        val loader = object : ClassLoader(null) {
            override fun getResource(name: String): URL? {
                val bytes = contents[name]?.toByteArray() ?: return null
                return URL.of(URI.create("memory:/$name"), object : URLStreamHandler() {
                    override fun openConnection(url: URL) = object : URLConnection(url) {
                        override fun connect() {}
                        override fun getInputStream() = bytes.inputStream()
                        override fun getContentLengthLong() = bytes.size.toLong()
                        override fun getLastModified() = lastModified
                    }
                })
            }
        }
        return StaticResources(listOf("classpath:"), classLoader = loader, precompressed = true)
    }
}
