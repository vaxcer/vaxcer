package org.vaxcer.web.mvc

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MethodInvokerTest {
    class Counters {
        fun count(value: UInt = UInt.MAX_VALUE): UInt = value

        suspend fun delayed(value: UInt): UInt {
            yield()
            return value
        }
    }

    @Test
    fun `value class parameters and results keep their Kotlin representation`() = runTest {
        val count = MethodInvoker(Counters(), Counters::count, false)
        assertEquals(3u, count.invoke(arrayOf(3u)))
        assertEquals(UInt.MAX_VALUE, count.invoke(arrayOf(ArgumentBinder.Missing)))
        val delayed = MethodInvoker(Counters(), Counters::delayed, false)
        assertEquals(4u, delayed.invoke(arrayOf(4u)))
    }

    interface Paged {
        fun page(limit: Int = 10): String
    }

    class Pages : Paged {
        override fun page(limit: Int): String = "limit=$limit"
    }

    interface GenericLookup<T> {
        fun key(value: T? = null): String
    }

    interface TextLookup : GenericLookup<String> {
        override fun key(value: String?): String
    }

    class Keys : TextLookup {
        override fun key(value: String?): String = value ?: "all"
    }

    private abstract class Search {
        protected abstract suspend fun search(query: String, page: Int = 2): String
    }

    private class SearchHandler : Search() {
        override suspend fun search(query: String, page: Int): String {
            yield()
            require(query.isNotEmpty()) { "Empty query" }
            return "$query/$page"
        }
    }

    @Test
    fun `when an interface declares a default then the override uses it for missing arguments`() = runTest {
        var generatedCalls = 0
        val direct = GeneratedInvoker { target, args ->
            generatedCalls++
            val pages = target as Pages
            if (args[0] === ArgumentBinder.Missing) pages.page() else pages.page(args[0] as Int)
        }
        for (generated in listOf(null, direct)) {
            val invoker = MethodInvoker(Pages(), Pages::page, false, generated)
            assertEquals("limit=10", invoker.invoke(arrayOf(ArgumentBinder.Missing)))
            assertEquals("limit=4", invoker.invoke(arrayOf(4)))
        }
        assertEquals(2, generatedCalls)
    }

    @Test
    fun `when an override specializes a generic parameter then it uses the original default declaration`() = runTest {
        val invoker = MethodInvoker(Keys(), Keys::key, false)
        assertEquals("all", invoker.invoke(arrayOf(ArgumentBinder.Missing)))
        assertEquals("name", invoker.invoke(arrayOf("name")))
    }

    interface Query<S> {
        fun <T : Number> find(key: S, values: List<T>, limit: Int = 3): String
    }

    class Queries : Query<String> {
        override fun <T : Number> find(key: String, values: List<T>, limit: Int): String = "$key/${values.size}/$limit"
    }

    @Test
    fun `when an override redeclares a function type parameter then it uses the inherited default`() = runTest {
        val function = Queries::class.declaredMemberFunctions.single { it.name == "find" }
        val invoker = MethodInvoker(Queries(), function, false)
        assertEquals("id/2/3", invoker.invoke(arrayOf("id", listOf(1, 2), ArgumentBinder.Missing)))
    }

    @Test
    fun `when a suspend override inherits a default then it resumes with the result or handler failure`() = runTest {
        val function = SearchHandler::class.declaredMemberFunctions.single { it.name == "search" }
        val invoker = MethodInvoker(SearchHandler(), function, false)
        assertEquals("shoes/2", invoker.invoke(arrayOf("shoes", ArgumentBinder.Missing)))
        assertEquals("shoes/5", invoker.invoke(arrayOf("shoes", 5)))
        val failure = assertFailsWith<IllegalArgumentException> {
            invoker.invoke(arrayOf("", ArgumentBinder.Missing))
        }
        assertEquals("Empty query", failure.message)
    }
}
