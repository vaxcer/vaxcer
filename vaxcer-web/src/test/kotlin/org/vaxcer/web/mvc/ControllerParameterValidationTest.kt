package org.vaxcer.web.mvc

import kotlinx.serialization.Serializable
import io.mockk.every
import io.mockk.mockk
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestHeader
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.routing.Router
import org.vaxcer.web.validation.BodyValidator
import org.vaxcer.web.validation.JakartaBodyValidator
import org.vaxcer.web.validation.ValidationException
import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload as ConstraintPayload
import jakarta.validation.Valid
import jakarta.validation.Validation
import jakarta.validation.constraintvalidation.SupportedValidationTarget
import jakarta.validation.constraintvalidation.ValidationTarget
import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Positive
import org.hibernate.validator.HibernateValidator
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.reflect.KClass
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ControllerParameterValidationTest {
    class Controller {
        var calls = 0

        @GetMapping("/orders/{id}")
        suspend fun list(
            @PathVariable("id") @Positive(message = "Use a positive ID") order: Long,
            @RequestParam("limit") @Min(1, message = "Use at least one") size: Int = 10,
        ): String {
            calls++
            return "$order/$size"
        }
    }

    private val validator = JakartaBodyValidator.createDefaultValidator()
    private val controller = Controller()
    private val registrar = ControllerRegistrar(Router(), KotlinxJsonCodec())
    private val handler = registrar.run {
        validateParametersWith(validator)
        register(controller).single().handler
    }

    @AfterEach
    fun closeValidator() {
        (validator as AutoCloseable).close()
    }

    private fun request(id: String, limit: String?) = mockk<HttpRequest> {
        every { pathVariables } returns mapOf("id" to id)
        every { queryParameter("limit") } returns limit
    }

    @Test
    fun `when converted arguments violate constraints then validation reports HTTP names before invoking the handler`() = runTest {
        val error = assertFailsWith<ValidationException> { handler.handle(request("0", "0")) }
        assertEquals(listOf("id: Use a positive ID", "limit: Use at least one"), error.errors.map { it.toString() })
        assertEquals(0, controller.calls)
    }

    @Test
    fun `when a valid path is supplied then the suspend handler uses the converted value and its Kotlin default`() = runTest {
        assertEquals("3/10", handler.handle(request("3", null)).body.decodeToString())
        assertEquals("3/4", handler.handle(request("3", "4")).body.decodeToString())
    }

    @Test
    fun `when conversion fails then the handler keeps its existing binding error`() = runTest {
        assertFailsWith<BindingException> { handler.handle(request("abc", "1")) }
        assertEquals(0, controller.calls)
    }

    class RequiredInput {
        @GetMapping("/items/{id}")
        fun list(
            @RequestParam @NotNull(message = "Supply a limit") limit: Int = 10,
            @PathVariable @Positive(message = "Use a positive ID") id: Int,
        ): String = "$id/$limit"
    }

    @Test
    fun `when a constraint rejects an absent value then a Kotlin default does not hide invalid input`() = runTest {
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec())
        routes.validateParametersWith(validator)
        val handler = routes.register(RequiredInput()).single().handler
        val missing = assertFailsWith<ValidationException> { handler.handle(request("1", null)) }
        assertEquals(listOf("limit: Supply a limit"), missing.errors.map { it.toString() })
        val mixed = assertFailsWith<ValidationException> { handler.handle(request("0", null)) }
        assertEquals(listOf("id: Use a positive ID", "limit: Supply a limit"), mixed.errors.map { it.toString() })
    }

    @Target(AnnotationTarget.FUNCTION)
    @Retention(AnnotationRetention.RUNTIME)
    @Constraint(validatedBy = [ConsistencyCheck::class])
    annotation class Consistent(
        val message: String = "Inconsistent arguments",
        val groups: Array<KClass<*>> = [],
        val payload: Array<KClass<out ConstraintPayload>> = [],
    )

    @SupportedValidationTarget(ValidationTarget.PARAMETERS)
    class ConsistencyCheck : ConstraintValidator<Consistent, Array<Any?>> {
        override fun isValid(value: Array<Any?>?, context: ConstraintValidatorContext?): Boolean =
            error("Cross-parameter validators must not receive partially bound arguments")
    }

    class CrossParameterController {
        @GetMapping("/items/{id}")
        @Consistent
        fun list(@PathVariable @Positive id: Int, @RequestParam limit: Int = 10): String = "$id/$limit"
    }

    @Test
    fun `when method constraints compare multiple arguments then registration reports the unsupported target`() {
        assertContains(assertFailsWith<IllegalStateException> { registrar.register(CrossParameterController()) }.message.orEmpty(), "cross-parameter")
    }

    @Serializable
    class Payload(val name: String) {
        @get:AssertTrue
        val valid: Boolean get() = error("The custom body validator owns this check")
    }

    class MixedController {
        @PostMapping("/items/{id}")
        suspend fun post(
            @PathVariable @Positive id: Int,
            @RequestHeader("X-Revision") revision: Int,
            @RequestBody @Valid payload: Payload,
            @RequestParam @Min(1) size: Int = 10,
        ): String = "$id/$revision/${payload.name}/$size"
    }

    @Test
    fun `when a suspend handler mixes request sources then the custom body validator runs once`() = runTest {
        var bodyCalls = 0
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec(), validator = BodyValidator {
            bodyCalls++
            emptyList()
        })
        routes.validateParametersWith(validator)
        val handler = routes.register(MixedController()).single().handler
        val request = mockk<HttpRequest> {
            every { pathVariables } returns mapOf("id" to "1")
            every { queryParameter("size") } returns null
            every { headers } returns HttpHeaders.of("X-Revision" to "2", HttpHeaders.CONTENT_TYPE to "application/json")
            every { body } returns """{"name":"Ada"}""".encodeToByteArray()
        }
        assertEquals("1/2/Ada/10", handler.handle(request).body.decodeToString())
        assertEquals(1, bodyCalls)
    }

    interface BodyContract {
        fun post(id: Int, payload: Payload): String
    }

    class BodyController : BodyContract {
        @PostMapping("/body/{id}")
        override fun post(@PathVariable id: Int, @RequestBody @Valid payload: Payload): String = "$id/${payload.name}"
    }

    @Test
    fun `when an overridden handler only marks its body Valid then it uses the body binder without method validation`() = runTest {
        var calls = 0
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec(), validator = BodyValidator {
            calls++
            emptyList()
        })
        routes.validateParametersWith(validator)
        val handler = routes.register(BodyController()).single().handler
        val request = mockk<HttpRequest> {
            every { pathVariables } returns mapOf("id" to "2")
            every { headers } returns HttpHeaders.of(HttpHeaders.CONTENT_TYPE to "application/json")
            every { body } returns """{"name":"Ada"}""".encodeToByteArray()
        }
        assertEquals("2/Ada", handler.handle(request).body.decodeToString())
        assertEquals(1, calls)
    }

    interface ConstrainedContract<T : Number> {
        fun get(@Positive(message = "Invalid ID") id: T, @Min(2, message = "Invalid limit") limit: Int): String
    }

    class InheritedConstraints : ConstrainedContract<Long> {
        @GetMapping("/inherited/{id}")
        override fun get(@PathVariable(" ") id: Long, @RequestParam(" ") limit: Int): String = "$id/$limit"
    }

    @Test
    fun `when a handler inherits constraints then blank aliases use the same names as the binders`() = runTest {
        val handler = registrar.register(InheritedConstraints()).single().handler
        val invalid = assertFailsWith<ValidationException> { handler.handle(request("0", "1")) }
        assertEquals(listOf("id: Invalid ID", "limit: Invalid limit"), invalid.errors.map { it.toString() })
        assertEquals("1/2", handler.handle(request("1", "2")).body.decodeToString())
    }

    class MixedDirectConstraints {
        var calls = 0

        @PostMapping("/mixed/{id}")
        fun post(
            @RequestHeader @Positive(message = "Invalid revision") xRevision: Int,
            @PathVariable @Positive(message = "Invalid ID") id: Int,
            @RequestBody @NotNull(message = "Supply the body") payload: Payload?,
        ): String {
            calls++
            return "$id/$xRevision/${payload?.name}"
        }
    }

    private fun mixedRequest(id: Int, revision: Int, json: String) = mockk<HttpRequest> {
        every { pathVariables } returns mapOf("id" to id.toString())
        every { headers } returns HttpHeaders.of("x-revision" to revision.toString(), HttpHeaders.CONTENT_TYPE to "application/json")
        every { body } returns json.encodeToByteArray()
    }

    @Test
    fun `when direct constraints fail across path header and body then each HTTP input name is reported`() = runTest {
        val target = MixedDirectConstraints()
        val handler = registrar.register(target).single().handler
        val errors = assertFailsWith<ValidationException> { handler.handle(mixedRequest(0, 0, "null")) }
        assertEquals(listOf("id: Invalid ID", "payload: Supply the body", "x-revision: Invalid revision"), errors.errors.map { it.toString() })
        assertEquals(0, target.calls)
        assertEquals("3/2/Ada", handler.handle(mixedRequest(3, 2, """{"name":"Ada"}""")).body.decodeToString())
    }

    @Test
    fun `when a fail fast validator returns a single violation from mixed bindings then the handler still rejects the input`() = runTest {
        Validation.byProvider(HibernateValidator::class.java).configure()
            .messageInterpolator(ParameterMessageInterpolator()).failFast(true).buildValidatorFactory().use { factory ->
                val target = MixedDirectConstraints()
                registrar.validateParametersWith(factory.validator)
                val handler = registrar.register(target).single().handler
                val error = assertFailsWith<ValidationException> { handler.handle(mixedRequest(0, 0, "null")) }
                assertEquals(1, error.errors.size)
                assertEquals(0, target.calls)
            }
    }

    @Serializable
    class CountedBody(val name: String) {
        var validations = 0

        @get:AssertTrue(message = "Supply a name")
        val named: Boolean get() {
            validations++
            return name.isNotEmpty()
        }
    }

    interface InheritedBodyContract {
        fun post(@Positive id: Int, @Valid data: CountedBody?): Int
        fun bodyOnly(@Valid data: CountedBody?): Int
        suspend fun records(@Valid items: Flow<CountedBody>): Int
    }

    class InheritedBodyController : InheritedBodyContract {
        @PostMapping("/inherited-body/{id}")
        override fun post(@PathVariable id: Int, @RequestBody data: CountedBody?): Int = data?.validations ?: 0

        @PostMapping("/inherited-body")
        override fun bodyOnly(@RequestBody data: CountedBody?): Int = data?.validations ?: 0

        @PostMapping("/records")
        override suspend fun records(@RequestBody items: Flow<CountedBody>): Int = items.toList().size
    }

    @Test
    fun `when a body inherits Valid then the default body validator checks its fields once`() = runTest {
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec(), validator = JakartaBodyValidator(validator))
        routes.validateParametersWith(validator)
        val handler = routes.register(InheritedBodyController()).single { it.pattern.raw == "/inherited-body/{id}" }.handler
        assertEquals("1", handler.handle(mixedRequest(1, 1, """{"name":"Ada"}""")).body.decodeToString())
        val error = assertFailsWith<ValidationException> { handler.handle(mixedRequest(1, 1, """{"name":""}""")) }
        assertEquals("named: Supply a name", error.errors.single().toString())
    }

    @Test
    fun `when a custom resolver binds the body then Jakarta cascades its non-null result`() = runTest {
        var body: CountedBody? = null
        val resolver = ArgumentResolver { parameter ->
            if (parameter.name == "data") ArgumentBinder { body } else null
        }
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec(), listOf(resolver))
        routes.validateParametersWith(validator)
        val handlers = routes.register(InheritedBodyController()).associateBy { it.pattern.raw }
        val request = mixedRequest(1, 1, "null")
        for (path in listOf("/inherited-body", "/inherited-body/{id}")) {
            val handler = handlers.getValue(path).handler
            body = CountedBody("")
            val error = assertFailsWith<ValidationException> { handler.handle(request) }
            assertEquals("named: Supply a name", error.errors.single().toString())
            assertEquals(1, body.validations)
            body = CountedBody("Ada")
            assertEquals("1", handler.handle(request).body.decodeToString())
            body = null
            assertEquals("0", handler.handle(request).body.decodeToString())
        }
    }

    @Test
    fun `when a stream inherits Valid then its body validator checks each decoded item`() = runTest {
        val seen = mutableListOf<String>()
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec(), validator = BodyValidator {
            seen += (it as CountedBody).name
            emptyList()
        })
        routes.validateParametersWith(validator)
        val handler = routes.register(InheritedBodyController()).single { it.pattern.raw == "/records" }.handler
        val request = mockk<HttpRequest> {
            every { headers } returns HttpHeaders.of(HttpHeaders.CONTENT_TYPE to "application/x-ndjson")
            every { bodyStream } returns null
            every { body } returns "{\"name\":\"one\"}\n{\"name\":\"two\"}\n".encodeToByteArray()
        }
        assertEquals("2", handler.handle(request).body.decodeToString())
        assertEquals(listOf("one", "two"), seen)
    }

    @Test
    fun `when a custom resolver supplies a stream then validation reports the failing record`() = runTest {
        val first = CountedBody("Ada")
        val second = CountedBody("")
        val resolver = ArgumentResolver { parameter ->
            if (parameter.name == "items") ArgumentBinder { flowOf(first, second) } else null
        }
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec(), listOf(resolver))
        routes.validateParametersWith(validator)
        val handler = routes.register(InheritedBodyController()).single { it.pattern.raw == "/records" }.handler
        val error = assertFailsWith<ValidationException> { handler.handle(mixedRequest(1, 1, "null")) }
        assertEquals("[2].named: Supply a name", error.errors.single().toString())
        assertEquals(1, first.validations)
        assertEquals(1, second.validations)
    }

    class BodyConstraints {
        @PostMapping("/body")
        fun post(@RequestBody @NotNull @Valid data: CountedBody?): Int = data!!.validations
    }

    @Test
    fun `when a body has both a direct constraint and Valid then the shared Jakarta validator cascades once`() = runTest {
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec(), validator = JakartaBodyValidator(validator))
        routes.validateParametersWith(validator)
        val handler = routes.register(BodyConstraints()).single().handler
        assertEquals("1", handler.handle(mixedRequest(1, 1, """{"name":"Ada"}""")).body.decodeToString())
        val error = assertFailsWith<ValidationException> { handler.handle(mixedRequest(1, 1, """{"name":""}""")) }
        assertEquals("named: Supply a name", error.errors.single().toString())
    }

    @Test
    fun `when a directly constrained body also has a custom body validator then its validation runs once`() = runTest {
        var bodyCalls = 0
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec(), validator = BodyValidator {
            bodyCalls++
            emptyList()
        })
        routes.validateParametersWith(validator)
        val handler = routes.register(BodyConstraints()).single().handler
        assertEquals("1", handler.handle(mixedRequest(1, 1, """{"name":"Ada"}""")).body.decodeToString())
        assertEquals(1, bodyCalls)
    }
}
