package org.vaxcer.web.http

import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Case-insensitive HTTP headers. A name can have multiple values. */
public class HttpHeaders private constructor(
    /** Names at even positions, each followed by its value. Messages have few headers, so a scan costs less than hashing lowercase names. */
    private val lines: ArrayList<String>,
) {
    public constructor() : this(ArrayList())

    public operator fun get(name: String): String? {
        val index = indexOf(name)
        return if (index < 0) null else lines[index + 1]
    }
    public operator fun get(header: HttpHeader): String? = get(header.fieldName)

    public fun getAll(name: String): List<String> {
        var index = indexOf(name)
        if (index < 0) return emptyList()
        val values = ArrayList<String>()
        while (index >= 0) {
            values += lines[index + 1]
            index = indexOf(name, index + 2)
        }
        return values
    }
    public fun getAll(header: HttpHeader): List<String> = getAll(header.fieldName)

    public operator fun contains(name: String): Boolean = indexOf(name) >= 0
    public operator fun contains(header: HttpHeader): Boolean = contains(header.fieldName)

    /** Replaces all existing values with [value]. */
    public operator fun set(name: String, value: String) {
        val index = indexOf(name)
        if (index < 0) return add(name, value)
        lines[index] = name
        lines[index + 1] = value
        removeFrom(index + 2, name)
    }

    public operator fun set(header: HttpHeader, value: String): Unit = set(header.fieldName, value)

    public fun add(name: String, value: String) {
        lines += name
        lines += value
    }

    public fun add(header: HttpHeader, value: String): Unit = add(header.fieldName, value)

    public fun remove(name: String): Unit = removeFrom(0, name)

    public fun remove(header: HttpHeader): Unit = remove(header.fieldName)

    /** Each name once, spelled as in its first line. */
    public val names: Set<String> get() {
        val names = LinkedHashMap<String, String>()
        for (index in lines.indices step 2) names.putIfAbsent(lines[index].lowercase(), lines[index])
        return names.values.toCollection(LinkedHashSet())
    }

    /** Visits the lines in the order they were added. */
    public fun forEach(action: (name: String, value: String) -> Unit) {
        for (index in lines.indices step 2) action(lines[index], lines[index + 1])
    }

    public fun copy(): HttpHeaders = HttpHeaders(ArrayList(lines))

    override fun toString(): String = names.associateWith(::getAll).toString()

    private fun indexOf(name: String, from: Int = 0): Int {
        for (index in from until lines.size step 2) if (lines[index].equals(name, ignoreCase = true)) return index
        return -1
    }

    private fun removeFrom(start: Int, name: String) {
        var index = indexOf(name, start)
        while (index >= 0) {
            lines.subList(index, index + 2).clear()
            index = indexOf(name, index)
        }
    }

    public companion object {
        public const val CONTENT_TYPE: String = "Content-Type"
        public const val CONTENT_LENGTH: String = "Content-Length"
        public const val ACCEPT: String = "Accept"
        public const val ALLOW: String = "Allow"
        public const val LOCATION: String = "Location"

        public fun of(vararg pairs: Pair<String, String>): HttpHeaders =
            HttpHeaders().apply { pairs.forEach { (k, v) -> add(k, v) } }
    }
}

/** Writes an HTTP date (RFC 9110 5.6.7). `RFC_1123_DATE_TIME` writes days 1 to 9 with one digit, which HTTP does not allow. */
internal val IMF_FIXDATE: DateTimeFormatter =
    DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC)

/** Adds a field to Vary unless an existing line already covers it. */
internal fun HttpHeaders.varyBy(name: String) {
    val covered = getAll(HttpHeader.VARY).any { line ->
        line.split(',').any { token ->
            val field = token.trim()
            field == "*" || field.equals(name, ignoreCase = true)
        }
    }
    if (!covered) add(HttpHeader.VARY, name)
}
