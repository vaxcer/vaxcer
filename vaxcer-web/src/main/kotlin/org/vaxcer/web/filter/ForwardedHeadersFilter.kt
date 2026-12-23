package org.vaxcer.web.filter

import org.vaxcer.core.Ordered
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import java.net.InetAddress

/**
 * Applies `X-Forwarded-For`, `X-Forwarded-Proto`, `X-Forwarded-Host`, and `X-Forwarded-Port`
 * to [HttpRequest.remoteAddress], [HttpRequest.scheme], and [HttpRequest.host].
 * With [useForwarded], the filter reads only the `Forwarded` header (RFC 7239) instead.
 * It never combines the two, because a proxy that sets one can pass on a value of the other that the client chose.
 *
 * The filter reads these headers only when the connection comes from an address in [trustedProxies].
 * It walks the forwarded addresses from the nearest proxy toward the client and takes the first address that is not trusted.
 * A client that connects directly cannot spoof its address.
 */
@OptIn(ExperimentalVersionOverloading::class)
public class ForwardedHeadersFilter(
    trustedProxies: List<String> = DEFAULT_TRUSTED_PROXIES,
    @IntroducedAt("1.5.0") private val useForwarded: Boolean = false,
) : WebFilter, Ordered {
    override val order: Int = Ordered.HIGHEST

    private val trusted: List<IpRange> = trustedProxies.map(IpRange::parse)

    override suspend fun filter(request: HttpRequest, chain: FilterChain): HttpResponse =
        chain.proceed(resolve(request) ?: request)

    /** Returns the request with forwarded values applied, or null if the request has nothing to apply. */
    internal fun resolve(request: HttpRequest): HttpRequest? {
        val peer = request.remoteAddress ?: return null
        if (!isTrusted(peer)) return null

        val hops: List<Hop> = if (useForwarded) {
            request.headers.getAll("Forwarded").flatMap { splitList(it) }.map(::parseElement)
        } else {
            val addresses = request.headers.getAll("X-Forwarded-For").flatMap { splitList(it) }
            val protos = request.headers.getAll("X-Forwarded-Proto").flatMap { splitList(it) }
            val hosts = request.headers.getAll("X-Forwarded-Host").flatMap { splitList(it) }
            val port = request.headers["X-Forwarded-Port"]?.let { splitList(it).firstOrNull() }
            val size = maxOf(addresses.size, 1)
            // Proxies append one value per hop. If the lists do not line up, apply the first value to every hop.
            List(size) { i ->
                Hop(
                    address = addresses.getOrNull(i),
                    proto = if (protos.size == addresses.size) protos.getOrNull(i) else protos.firstOrNull(),
                    host = (if (hosts.size == addresses.size) hosts.getOrNull(i) else hosts.firstOrNull())?.let { withPort(it, port) },
                )
            }
        }
        if (hops.isEmpty() || hops.all { it.address == null && it.proto == null && it.host == null }) return null

        // Walk from the nearest proxy toward the client. Stop at the first address that is not a trusted proxy.
        var index = hops.lastIndex
        while (index > 0) {
            val address = hops[index].address?.let(::normalizeAddress)
            if (address == null || !isTrusted(address)) break
            index--
        }
        val hop = hops[index]
        val address = hop.address?.let(::normalizeAddress) ?: peer
        val scheme = hop.proto?.lowercase()?.takeIf { it == "http" || it == "https" } ?: request.scheme
        val host = hop.host?.takeIf { HOST.matches(it) } ?: request.host
        return ForwardedRequest(request, address, scheme, host)
    }

    private fun isTrusted(address: String): Boolean {
        val parsed = IpRange.literal(address) ?: return false
        return trusted.any { it.contains(parsed) }
    }

    private class Hop(val address: String?, val proto: String?, val host: String?)

    private class ForwardedRequest(
        private val delegate: HttpRequest,
        override val remoteAddress: String,
        override val scheme: String,
        override val host: String?,
    ) : HttpRequest by delegate {
        override fun toString(): String = delegate.toString()
    }

    public companion object {
        /** Loopback, link-local, and private network ranges. */
        public val DEFAULT_TRUSTED_PROXIES: List<String> = listOf(
            "127.0.0.0/8", "::1/128", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "fc00::/7", "fe80::/10",
        )

        private val HOST = Regex("""^([A-Za-z0-9.\-]+|\[[0-9A-Fa-f:.]+])(:\d{1,5})?$""")

        private fun splitList(value: String): List<String> = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        private fun parseElement(element: String): Hop {
            val values = HashMap<String, String>()
            for (pair in element.split(';')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                values[pair.substring(0, eq).trim().lowercase()] = unquote(pair.substring(eq + 1).trim())
            }
            return Hop(values["for"], values["proto"], values["host"])
        }

        private fun withPort(host: String, port: String?): String {
            val hasPort = if (host.startsWith("[")) host.substringAfter(']').startsWith(":") else ':' in host
            return if (port.isNullOrEmpty() || port.any { !it.isDigit() } || hasPort) host else "$host:$port"
        }

        private fun unquote(value: String): String =
            if (value.length >= 2 && value.startsWith('"') && value.endsWith('"')) value.substring(1, value.length - 1) else value

        /** Removes brackets and a port from a forwarded node such as `[2001:db8::1]:4711` or `192.0.2.43:47011`. Returns null for an obfuscated node. */
        internal fun normalizeAddress(node: String): String? {
            val value = when {
                node.startsWith("[") -> node.substring(1, node.indexOf(']').takeIf { it > 0 } ?: return null)
                node.count { it == ':' } == 1 -> node.substringBefore(':')
                else -> node
            }
            return IpRange.literal(value)?.hostAddress
        }
    }
}

/** An IP address range in CIDR notation, such as `10.0.0.0/8`, or a single address. */
internal class IpRange private constructor(private val network: ByteArray, private val prefix: Int) {
    fun contains(address: InetAddress): Boolean {
        val bytes = address.address
        if (bytes.size != network.size) return false
        val full = prefix / 8
        for (i in 0 until full) if (bytes[i] != network[i]) return false
        val rest = prefix % 8
        if (rest == 0) return true
        val mask = (0xFF shl (8 - rest)) and 0xFF
        return (bytes[full].toInt() and mask) == (network[full].toInt() and mask)
    }

    companion object {
        fun parse(range: String): IpRange {
            val text = range.trim()
            val slash = text.indexOf('/')
            val address = literal(if (slash < 0) text else text.substring(0, slash))
                ?: throw IllegalArgumentException("Invalid trusted proxy address: '$range'")
            val bits = address.address.size * 8
            val prefix = if (slash < 0) bits else text.substring(slash + 1).toIntOrNull()
                ?: throw IllegalArgumentException("Invalid trusted proxy prefix: '$range'")
            require(prefix in 0..bits) { "Invalid trusted proxy prefix: '$range'" }
            return IpRange(address.address, prefix)
        }

        /** Parses an IP literal without a DNS lookup. Returns null for anything else. */
        fun literal(text: String): InetAddress? =
            if (text.isEmpty() || text.any { !(it.isLetterOrDigit() || it == '.' || it == ':' || it == '%') }) null
            else runCatching { InetAddress.ofLiteral(text) }.getOrNull()
    }
}
