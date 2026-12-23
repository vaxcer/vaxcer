package org.vaxcer.web.http

import java.time.Instant
import kotlin.time.Duration

/** The `SameSite` attribute of a cookie. */
public enum class SameSite(internal val value: String) { STRICT("Strict"), LAX("Lax"), NONE("None") }

/**
 * A cookie to set with a `Set-Cookie` response header.
 *
 * The defaults are restrictive: [httpOnly] is true and [sameSite] is [SameSite.LAX].
 * Set [secure] to true when the site uses HTTPS.
 *
 * ```
 * HttpResponse.ok("signed in").withCookie(Cookie("session", token, maxAge = 1.hours, secure = true))
 * ```
 */
public data class Cookie(
    val name: String,
    val value: String,
    /** Lifetime of the cookie. Null makes a session cookie. Zero deletes the cookie. */
    val maxAge: Duration? = null,
    val path: String? = "/",
    val domain: String? = null,
    val secure: Boolean = false,
    val httpOnly: Boolean = true,
    val sameSite: SameSite? = SameSite.LAX,
) {
    init {
        require(name.isNotEmpty() && name.all(::isTokenChar)) { "Invalid cookie name: '$name'" }
        require(value.all(::isCookieOctet)) { "Cookie '$name' has a value with a character that is not allowed" }
        require(path == null || path.none { it == ';' || it.code < 0x20 || it.code == 0x7f }) { "Invalid cookie path: '$path'" }
        require(domain == null || domain.none { it == ';' || it.code <= 0x20 || it.code == 0x7f }) { "Invalid cookie domain: '$domain'" }
        require(maxAge == null || !maxAge.isNegative()) { "Cookie max age must be nonnegative" }
        require(sameSite != SameSite.NONE || secure) { "A cookie with SameSite=None must be secure" }
    }

    /** The value of the `Set-Cookie` header. */
    public fun toSetCookieHeader(): String = buildString {
        append(name).append('=').append(value)
        maxAge?.let {
            val seconds = it.inWholeSeconds
            append("; Max-Age=").append(seconds)
            append("; Expires=").append(IMF_FIXDATE.format(Instant.ofEpochSecond(if (seconds == 0L) 0 else Instant.now().epochSecond + seconds)))
        }
        domain?.let { append("; Domain=").append(it) }
        path?.let { append("; Path=").append(it) }
        if (secure) append("; Secure")
        if (httpOnly) append("; HttpOnly")
        sameSite?.let { append("; SameSite=").append(it.value) }
    }

    public companion object {
        /** A cookie that tells the client to delete [name]. Use the same [path] and [domain] that set the cookie. */
        public fun expired(name: String, path: String? = "/", domain: String? = null): Cookie =
            Cookie(name, "", maxAge = Duration.ZERO, path = path, domain = domain)

        private fun isTokenChar(c: Char): Boolean = c.code in 0x21..0x7e && c !in "()<>@,;:\\\"/[]?={}"

        /** RFC 6265 cookie-octet: printable US-ASCII except space, double quote, comma, semicolon, and backslash. */
        private fun isCookieOctet(c: Char): Boolean = c.code in 0x21..0x7e && c !in "\",;\\"
    }
}

/** Parses `Cookie` request headers. */
internal object Cookies {
    fun parse(headers: List<String>): Map<String, String> {
        if (headers.isEmpty()) return emptyMap()
        val cookies = LinkedHashMap<String, String>()
        for (header in headers) {
            for (pair in header.split(';')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val name = pair.substring(0, eq).trim()
                if (name.isEmpty()) continue
                var value = pair.substring(eq + 1).trim()
                if (value.length >= 2 && value.startsWith('"') && value.endsWith('"')) value = value.substring(1, value.length - 1)
                cookies.putIfAbsent(name, value)
            }
        }
        return cookies
    }
}
