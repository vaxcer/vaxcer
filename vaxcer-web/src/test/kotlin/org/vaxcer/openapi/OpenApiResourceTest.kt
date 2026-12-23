package org.vaxcer.openapi

import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OpenApiResourceTest {
    @Test
    fun `classpath source supplies the original bytes`() {
        val expected = requireNotNull(javaClass.getResource("/contracts/orders.json")).readBytes()
        assertContentEquals(expected, readOpenApiResource("classpath:/contracts/orders.json"))
    }

    @Test
    fun `missing resources and invalid locations identify the source`() {
        for (source in listOf("classpath:/contracts/missing.json", "classpath:/", "file:/orders.json")) {
            val error = assertFailsWith<IllegalArgumentException> { readOpenApiResource(source) }
            assertTrue(error.message.orEmpty().contains(source))
        }
    }

    @Test
    fun `validation ignores a single leading UTF-8 BOM and preserves the file bytes`() {
        val content = "\uFEFF{}"
        assertContentEquals(content.encodeToByteArray(), readOpenApiResource("classpath:/orders.json", resource(content)))
    }

    private fun resource(content: String) = object : ClassLoader(null) {
        override fun getResourceAsStream(name: String) = content.byteInputStream()
    }

    @Test
    fun `source must contain a single complete JSON object`() {
        val source = "classpath:/orders.json"
        val invalid = listOf(
            "", "[]", """{"paths":}""", """{"paths":invalid}""", """{"paths":{}""", "{} {}", "{} trailing",
            """{"paths":invalid,"paths":{}}""", "\uFEFF\uFEFF{}",
        )
        for (content in invalid) {
            val error = assertFailsWith<IllegalArgumentException>(content) { readOpenApiResource(source, resource(content)) }
            assertTrue(error.message.orEmpty().contains(source))
        }
    }
}
