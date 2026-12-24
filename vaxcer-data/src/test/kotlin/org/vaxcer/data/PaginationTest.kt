package org.vaxcer.data

import kotlinx.serialization.json.Json
import org.vaxcer.core.json.defaultJson
import org.vaxcer.core.pagination.PageRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class PaginationTest {
    @Test
    fun `a slice only has a next page if an extra row was read`() {
        val request = PageRequest(3, 2)
        assertEquals(Slice(listOf(7, 8), 3, 2, true), listOf(7, 8, 9).toSlice(request))
        assertEquals(Slice(listOf(7, 8), 3, 2, false), listOf(7, 8).toSlice(request))
        assertFalse(emptyList<Int>().toSlice(request).hasNext)
    }

    @Test
    fun `totals round up without overflowing`() {
        fun total(count: Long) = Page(emptyList<Int>(), 0, 2, count).totalPages
        assertEquals(0L, total(0))
        assertEquals(1L, total(2))
        assertEquals(2L, total(3))
        assertEquals(Long.MAX_VALUE / 2 + 1, total(Long.MAX_VALUE))
    }

    @Test
    fun `page JSON includes the derived totals and rejects inconsistent values`() {
        val page = Page(listOf("a"), 0, 1, 2)
        val text = defaultJson().encodeToString(page)
        assertEquals("""{"content":["a"],"page":0,"size":1,"totalElements":2,"totalPages":2,"hasNext":true}""", text)
        assertEquals(text, Json.encodeToString(page))
        assertEquals(page, defaultJson().decodeFromString<Page<String>>(text))
        assertFailsWith<IllegalArgumentException> { defaultJson().decodeFromString<Page<String>>(text.replace("true", "false")) }
    }

    private data class User(val id: Long, val name: String)

    @Test
    fun `a page uses stable ordering and keeps the offset independent of the extra row`() {
        val mapping = TableMapping(Dialect.POSTGRESQL, "users", User::class, User::id, emptyMap())
        val request = PageRequest(3, 2)
        val query = TableSelect(mapping).apply {
            orderBy(User::name)
            pageLimit(request.size + 1, request.offset)
        }
        assertEquals("""${mapping.selectAll} ORDER BY "name" ASC, "id" ASC LIMIT :limit OFFSET :offset""", query.sql())
        val values = mutableMapOf<String, Any?>()
        query.bind { name, value, _ -> values[name] = value }
        assertEquals(mapOf<String, Any?>("limit" to 3, "offset" to 6L), values)
        assertFailsWith<IllegalArgumentException> { query.pageLimit(4, 0) }
    }
}
