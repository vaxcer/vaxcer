package org.vaxcer.graphql

import graphql.ExecutionResult
import org.vaxcer.runtime.RequestContext
import org.vaxcer.runtime.currentRequestContext
import org.vaxcer.web.error.DefaultErrorHandler
import org.vaxcer.web.error.ErrorHandler
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.reactivestreams.Publisher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GraphQlEngineTest {
    @Test
    fun `legacy JSON is used only for successful GraphQL responses`() = runTest {
        val http = GraphQlHttp(engine { "hello" }, KotlinxJsonCodec())
        suspend fun query(field: String): HttpResponse = http.handle(object : HttpRequest by request {
            override val method = HttpMethod.GET
            override val headers = HttpHeaders.of("Accept" to LEGACY_JSON)
            override val queryParameters = mapOf("query" to listOf("{ $field }"))
        })
        val valid = query("hello")
        assertEquals(HttpStatus.OK, valid.status)
        assertEquals("$LEGACY_JSON; charset=utf-8", valid.headers[HttpHeaders.CONTENT_TYPE])
        val invalid = query("unknownField")
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalid.status)
        assertEquals("$GRAPHQL_JSON; charset=utf-8", invalid.headers[HttpHeaders.CONTENT_TYPE])
    }

    @Test
    fun `a resolver receives coerced arguments and keeps the request context across suspension`() = runTest {
        val engine = engine {
            delay(10)
            assertEquals("request-123", currentRequestContext().requestId)
            assertEquals(request, it.request)
            "${it.argument<String>("name")}!"
        }
        val result = withContext(RequestContext("request-123")) {
            execute(engine, "query Greetings(\$name: String!) { hello(name: \$name) }", variables = mapOf("name" to "Hello"))
        }
        assertEquals(mapOf("hello" to "Hello!"), result.getData())
    }

    @Test
    fun `GET rejects the selected mutation before calling the resolver`() = runTest {
        val engine = engine { error("The resolver must not run") }
        val result = execute(engine, "query Q { hello } mutation M { change }", GraphQlTransport.GET, "M")
        assertEquals(GraphQlTransportError.MUTATION_REQUIRES_POST, result.errors.single().errorType)
        assertFalse(result.isDataPresent)
        assertFalse(execute(engine, "mutation M { change } query Q { hello }", GraphQlTransport.GET, "").isDataPresent)
        assertEquals(mapOf("change" to true), execute(engine, "mutation { change }").getData())
    }

    @Test
    fun `depth and expanded field limits reject execution`() = runTest {
        val depthLimited = engine(GraphQlProperties(maxDepth = 1))
        assertFalse(execute(depthLimited, "{ person { name } }").isDataPresent)
        val complexityLimited = engine(GraphQlProperties(maxComplexity = 2))
        assertFalse(execute(complexityLimited, "{ a: person { ...Name } b: person { ...Name } } fragment Name on Person { name }").isDataPresent)
        assertTrue(execute(complexityLimited, "{ person { name } }").isDataPresent)
    }

    @Test
    fun `disabling introspection blocks schema and type fields on this engine`() = runTest {
        val restricted = engine(GraphQlProperties(introspection = false))
        assertFalse(execute(restricted, "{ ...Schema } fragment Schema on Queries { __schema { queryType { name } } }").isDataPresent)
        assertFalse(execute(restricted, "{ __type(name: \"Queries\") { name } }").isDataPresent)
        assertEquals(mapOf("__typename" to "Queries"), execute(restricted, "{ __typename }").getData())
        assertTrue(execute(engine(), "{ __schema { queryType { name } } }").isDataPresent)
    }

    @Test
    fun `a resolver failure calls the error handler and preserves sibling data`() = runTest {
        val failure = IllegalStateException("Private detail")
        val engine = engine(
            errors = ErrorHandler { sentRequest, error ->
                assertEquals(request, sentRequest)
                assertEquals(failure, error)
                HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE)
            },
        ) { throw failure }
        val result = execute(engine, "{ hello person { name } }")
        assertEquals(mapOf("hello" to null, "person" to mapOf("name" to "Vaxcer")), result.getData())
        assertEquals("GraphQL resolver failed", result.errors.single().message)
        assertEquals(mapOf("status" to 503), result.errors.single().extensions)
    }

    @Test
    fun `subscription emits ordered GraphQL results and cancels its Flow when collection stops`() = runTest {
        val stopped = CompletableDeferred<Unit>()
        val engine = engine(subscription = {
            flow {
                try {
                    emit(1)
                    emit(2)
                    delay(Long.MAX_VALUE)
                } finally {
                    stopped.complete(Unit)
                }
            }
        })
        val denied = execute(engine, "subscription { counts }")
        assertEquals(GraphQlTransportError.SUBSCRIPTION_REQUIRES_WEBSOCKET, denied.errors.single().errorType)
        val events = engine.execute(request, GraphQlRequest.from(mapOf("query" to "subscription { counts }")), GraphQlTransport.WEBSOCKET) { result, _ ->
            requireNotNull(result.getData<Publisher<ExecutionResult>>()).asFlow().take(2).toList()
        }
        val data = events.map { requireNotNull(it.getData<Map<String, Int>>()) }
        assertEquals(listOf(mapOf("counts" to 1), mapOf("counts" to 2)), data)
        stopped.await()
    }

    @Test
    fun `root fields must have one resolver`() {
        val error = assertFailsWith<IllegalArgumentException> {
            GraphQlEngine(GraphQlProperties(), "type Query { hello: String }", emptyList(), emptyList(), errors)
        }
        assertTrue(error.message!!.contains("No GraphQL resolver"))
    }

    private suspend fun execute(
        engine: GraphQlEngine,
        query: String,
        transport: GraphQlTransport = GraphQlTransport.POST,
        name: String? = null,
        variables: Map<String, Any?> = emptyMap(),
    ): ExecutionResult = engine.execute(request, GraphQlRequest(query, name, variables, emptyMap()), transport) { result, _ -> result }

    private fun engine(
        properties: GraphQlProperties = GraphQlProperties(),
        errors: ErrorHandler = this.errors,
        subscription: suspend (GraphQlContext) -> Any? = { flow { emit(1) } },
        greeting: suspend (GraphQlContext) -> Any? = { "Hello" },
    ): GraphQlEngine {
        fun bind(operation: GraphQlOperation, field: String, resolve: suspend (GraphQlContext) -> Any?) =
            BoundResolver(GraphQlResolverBinding(Unit::class, operation, field) { _, context -> resolve(context) }, Unit)
        return GraphQlEngine(
            properties,
            """
            schema { query: Queries, mutation: Mutation, subscription: Subscription }
            type Queries { hello(name: String): String, person: Person }
            type Person { name: String }
            type Mutation { change: Boolean }
            type Subscription { counts: Int }
            """.trimIndent(),
            listOf(
                bind(GraphQlOperation.QUERY, "hello", greeting),
                bind(GraphQlOperation.QUERY, "person") { mapOf("name" to "Vaxcer") },
                bind(GraphQlOperation.MUTATION, "change") { true },
                bind(GraphQlOperation.SUBSCRIPTION, "counts", subscription),
            ),
            emptyList(),
            errors,
        )
    }

    private val errors = DefaultErrorHandler(KotlinxJsonCodec())
    private val request = object : HttpRequest {
        override val method = HttpMethod.POST
        override val path = "/graphql"
        override val headers = HttpHeaders()
        override val queryParameters = emptyMap<String, List<String>>()
        override val pathVariables = emptyMap<String, String>()
        override val body = ByteArray(0)
    }
}
