package org.vaxcer.data.json

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.vaxcer.data.JsonColumns
import org.vaxcer.data.SqlJson
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class JsonColumnsTest {
    @Serializable
    data class Tag(val label: String, val active: Boolean = true)

    data class Article(val tags: List<Tag?>?)

    @Test
    fun `when JSON contains nested generic values then decoding preserves their element type`() {
        val value = mapOf("tags" to listOf(Tag("a.b")))
        val document = value.toSqlJson()
        assertEquals("""{"tags":[{"label":"a.b","active":true}]}""", document.text)
        assertEquals(value, document.decode<Map<String, List<Tag>>>())
    }

    @Test
    fun `when a column uses a custom JSON format then it preserves nullable elements and documents`() {
        val columns = JsonColumns<Article>().apply { json(Article::tags, Json) }
        val codec = columns.codecs.getValue(Article::tags)
        val tags = listOf(Tag("a"), null)
        val document = """[{"label":"a"},null]"""
        assertEquals(document, codec.encode(tags))
        assertEquals(tags, codec.decode(document))
        assertNull(codec.decode("null"))
    }

    @Test
    fun `when the JSON document is null then only a nullable target accepts it`() {
        val document = (null as String?).toSqlJson()
        assertEquals(SqlJson("null"), document)
        assertNull(document.decode<String?>())
        assertFailsWith<IllegalArgumentException> { document.decode<String>() }
    }
}
