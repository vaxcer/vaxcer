package org.vaxcer.web.mvc

import com.fasterxml.jackson.annotation.JsonProperty
import io.mockk.every
import io.mockk.mockk
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.json.JacksonJsonCodec
import org.vaxcer.web.json.defaultJsonMapper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.properties.Delegates
import kotlin.reflect.KFunction
import kotlin.reflect.full.valueParameters
import kotlin.reflect.typeOf
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@Suppress("UNUSED_PARAMETER")
class NullChecksTest {
    data class Group<T>(val name: T)
    data class Wrapped(val member: Group<String>)
    data class Tags(val tags: List<String>)
    data class Matrix(val rows: List<List<String>>)
    data class Labeled<T>(@param:JsonProperty("display_name") val label: T)
    data class FieldLabeled<T>(@field:JsonProperty("display_name") val label: T)
    class Settable<T> {
        var items: List<T> = emptyList()
        @get:JsonProperty("first_item") var first: T? = null
        var observed: List<T> by Delegates.observable(emptyList()) { _, _, _ -> }
    }
    class SettableValue<T : Any>(initial: T) {
        @set:JsonProperty("current_value") var current: T = initial
        lateinit var late: T
    }
    data class Page<T>(val items: List<T> = emptyList(), val next: T? = null, val size: Int = 20)
    data class Node<T>(val value: T, val children: List<Node<T>> = emptyList())
    data class Plain(val id: Long, val note: String?)
    open class Named<T>(val name: T)
    class User(name: String, val alias: Named<String>) : Named<String>(name)

    private fun names(@RequestBody body: List<String>) {}
    private fun optionalNames(@RequestBody body: List<String?>) {}
    private fun wrapped(@RequestBody body: Wrapped) {}
    private fun group(@RequestBody body: Group<String>) {}
    private fun optionalGroup(@RequestBody body: Group<String?>) {}
    private fun tagged(@RequestBody body: Tags) {}
    private fun matrix(@RequestBody body: Matrix) {}
    private fun scores(@RequestBody body: Map<String, List<Int>>) {}
    private fun array(@RequestBody body: Array<String>) {}
    private fun labeled(@RequestBody body: Labeled<String>) {}
    private fun fieldLabeled(@RequestBody body: FieldLabeled<String>) {}
    private fun settable(@RequestBody body: Settable<String>) {}
    private fun settableValue(@RequestBody body: SettableValue<List<String>>) {}
    private fun page(@RequestBody body: Page<String>) {}
    private fun tree(@RequestBody body: Node<String>) {}
    private fun user(@RequestBody body: User) {}
    private fun records(@RequestBody body: Flow<Group<String>>) {}

    private val resolver = BuiltinArgumentResolver(JacksonJsonCodec(defaultJsonMapper()))

    private suspend fun bind(handler: KFunction<*>, json: String): Any? {
        val parameter = MethodParameter(handler.valueParameters.single(), handler.name)
        return requireNotNull(resolver.binderFor(parameter)).bind(mockk<HttpRequest> {
            every { headers } returns HttpHeaders()
            every { body } returns json.toByteArray()
            every { bodyStream } returns null
        })
    }

    @Test
    fun `when a non-nullable type argument receives null then the request fails and names its path`() = runTest {
        val cases = listOf(
            Triple(::names, "[null]", "[0]"),
            Triple(::names, """["a",null]""", "[1]"),
            Triple(::wrapped, """{"member":{"name":null}}""", "member.name"),
            Triple(::group, "{}", "name"),
            Triple(::tagged, """{"tags":[null]}""", "tags[0]"),
            Triple(::matrix, """{"rows":[["a"],["b",null]]}""", "rows[1][1]"),
            Triple(::scores, """{"kim":[1,null]}""", "kim[1]"),
            Triple(::array, "[null]", "[0]"),
            Triple(::labeled, """{"display_name":null}""", "display_name"),
            Triple(::fieldLabeled, """{"display_name":null}""", "display_name"),
            Triple(::settable, """{"items":[null]}""", "items[0]"),
            Triple(::settableValue, """{"initial":[],"current_value":[null]}""", "current_value[0]"),
            Triple(::page, """{"items":["a",null]}""", "items[1]"),
            Triple(::tree, """{"value":"a","children":[{"value":null}]}""", "children[0].value"),
            Triple(::user, """{"name":"a","alias":{"name":null}}""", "alias.name"),
        )
        for ((handler, json, path) in cases) {
            val error = assertFailsWith<BindingException>("${handler.name} $json") { bind(handler, json) }
            assertContains(error.message!!, "'$path'")
        }
    }

    @Test
    fun `when the type argument is nullable or a property is omitted then binding keeps the null or the default`() = runTest {
        assertEquals(listOf("a", null), bind(::optionalNames, """["a",null]"""))
        assertEquals(Group<String?>(null), bind(::optionalGroup, """{"name":null}"""))
        assertEquals(Page<String>(), bind(::page, "{}"))
        assertEquals(listOf("a"), (bind(::settable, """{"items":["a"],"first_item":null}""") as Settable<*>).items)
        assertEquals(listOf("a"), (bind(::settableValue, """{"initial":["a"]}""") as SettableValue<*>).current)
        assertEquals(Page(listOf("a")), bind(::page, """{"items":["a"],"next":null}"""))
        assertEquals(Node("a", listOf(Node("b"))), bind(::tree, """{"value":"a","children":[{"value":"b"}]}"""))
    }

    @Test
    fun `when an NDJSON record has a null then the error names the line and the path`() = runTest {
        val error = assertFailsWith<BindingException> {
            (bind(::records, "{\"name\":\"a\"}\n{\"name\":null}\n") as Flow<*>).toList()
        }
        assertContains(error.message!!, "line 2")
        assertContains(error.message!!, "'name'")
    }

    @Test
    fun `when Jackson already enforces every property then no check runs`() {
        assertNull(NullChecks().forType(typeOf<Plain>()))
        assertNull(NullChecks().forType(typeOf<Map<String, Any?>>()))
    }
}
