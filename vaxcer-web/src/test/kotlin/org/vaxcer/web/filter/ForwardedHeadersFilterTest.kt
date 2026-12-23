package org.vaxcer.web.filter

import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ForwardedHeadersFilterTest {
    private val filter = ForwardedHeadersFilter()
    private val standardFilter = ForwardedHeadersFilter(useForwarded = true)

    private fun request(peer: String?, vararg headers: Pair<String, String>) = object : HttpRequest {
        override val method = HttpMethod.GET
        override val path = "/"
        override val headers = HttpHeaders.of("Host" to "internal:8080", *headers)
        override val queryParameters = emptyMap<String, List<String>>()
        override val pathVariables = emptyMap<String, String>()
        override val body = ByteArray(0)
        override val remoteAddress = peer
    }

    @Test
    fun `when the peer is untrusted then forwarded headers are ignored`() {
        assertNull(filter.resolve(request("203.0.113.9", "X-Forwarded-For" to "198.51.100.1", "X-Forwarded-Proto" to "https")))
    }

    @Test
    fun `when trusted proxies forward a chain then the nearest untrusted hop supplies the address`() {
        val resolved = filter.resolve(request("10.0.0.1", "X-Forwarded-For" to "1.1.1.1, 198.51.100.7, 10.0.0.2"))!!
        assertEquals("198.51.100.7", resolved.remoteAddress)
    }

    @Test
    fun `when a trusted hop supplies scheme host and port then they replace the peer values`() {
        val resolved = filter.resolve(
            request("127.0.0.1", "X-Forwarded-For" to "198.51.100.7", "X-Forwarded-Proto" to "HTTPS", "X-Forwarded-Host" to "api.example.com", "X-Forwarded-Port" to "8443"),
        )!!
        assertEquals("https", resolved.scheme)
        assertEquals("api.example.com:8443", resolved.host)
    }

    @Test
    fun `when a Forwarded header quotes an IPv6 node then resolution extracts its address and origin`() {
        val resolved = standardFilter.resolve(
            request("::1", "Forwarded" to "for=\"[2001:db8::1]:4711\";proto=https;host=example.com, for=10.0.0.5:1234"),
        )!!
        assertEquals("2001:db8:0:0:0:0:0:1", resolved.remoteAddress)
        assertEquals("https", resolved.scheme)
        assertEquals("example.com", resolved.host)
    }

    @Test
    fun `when a client adds the other kind of header then only the configured kind applies`() {
        val both = request("127.0.0.1", "X-Forwarded-For" to "198.51.100.7", "Forwarded" to "for=203.0.113.9;proto=https;host=other.example")
        val resolved = filter.resolve(both)!!
        assertEquals(listOf("198.51.100.7", "http", "internal:8080"), listOf(resolved.remoteAddress, resolved.scheme, resolved.host))
        assertEquals("203.0.113.9", standardFilter.resolve(both)!!.remoteAddress)
        assertNull(filter.resolve(request("127.0.0.1", "Forwarded" to "for=203.0.113.9")))
        assertNull(standardFilter.resolve(request("127.0.0.1", "X-Forwarded-For" to "198.51.100.7")))
    }

    @Test
    fun `when forwarded scheme or host is invalid then the original values are retained`() {
        val resolved = filter.resolve(
            request("127.0.0.1", "X-Forwarded-For" to "198.51.100.7", "X-Forwarded-Proto" to "javascript", "X-Forwarded-Host" to "evil.com/path"),
        )!!
        assertEquals("http", resolved.scheme)
        assertEquals("internal:8080", resolved.host)
    }

    @Test
    fun `when a forwarded node is obfuscated or named then resolution keeps the peer address`() {
        assertEquals("127.0.0.1", standardFilter.resolve(request("127.0.0.1", "Forwarded" to "for=_hidden;proto=https"))!!.remoteAddress)
        assertEquals("127.0.0.1", filter.resolve(request("127.0.0.1", "X-Forwarded-For" to "localhost"))!!.remoteAddress)
    }

    @Test
    fun `when an address is checked against a CIDR then only addresses in its network match`() {
        val range = IpRange.parse("172.16.0.0/12")
        assertTrue(range.contains(IpRange.literal("172.31.255.255")!!))
        assertFalse(range.contains(IpRange.literal("172.32.0.0")!!))
        assertFalse(range.contains(IpRange.literal("::1")!!))
        assertTrue(IpRange.parse("fc00::/7").contains(IpRange.literal("fd12::1")!!))
        assertNull(IpRange.literal("example.com"))
    }
}
