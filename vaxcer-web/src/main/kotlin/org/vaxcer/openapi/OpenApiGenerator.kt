package org.vaxcer.openapi

import org.vaxcer.core.convert.StringConverters
import org.vaxcer.core.json.defaultJson
import org.vaxcer.core.pagination.PageRequest
import org.vaxcer.web.annotation.Consumes
import org.vaxcer.web.annotation.CookieValue
import org.vaxcer.web.annotation.FormField
import org.vaxcer.web.annotation.Pagination
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.Produces
import org.vaxcer.web.annotation.RateLimit
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestHeader
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.annotation.ResponseStatus
import org.vaxcer.web.annotation.resolveName
import org.vaxcer.web.annotation.resolveStatus
import org.vaxcer.web.http.FilePart
import org.vaxcer.web.http.HttpHeader
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.ResponseEntity
import org.vaxcer.web.http.ServerSentEvent
import org.vaxcer.web.http.statusAllowsBody
import org.vaxcer.web.json.JsonCodec
import org.vaxcer.web.json.isConcrete
import org.vaxcer.web.json.toJsonValue
import org.vaxcer.web.mvc.HandlerInfo
import org.vaxcer.web.routing.ApiVersionConfig
import org.vaxcer.web.routing.Route
import org.vaxcer.web.template.View
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.ClassDiscriminatorMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializerOrNull
import org.slf4j.LoggerFactory
import java.io.File
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.KTypeProjection
import kotlin.reflect.KVisibility
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.createType
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.findAnnotations
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.starProjectedType
import kotlin.reflect.full.withNullability
import kotlin.reflect.jvm.javaField

/**
 * Document metadata for [OpenApiGenerator].
 *
 * With [bearerAuth], the document declares a `bearerAuth` HTTP bearer scheme and requires it on every operation,
 * except routes in [publicRoutes]. Write each public route as `GET /path`, with the registered path pattern.
 */
public data class OpenApiInfo(
    val title: String = "API",
    val version: String = "1.0.0",
    val description: String? = null,
    val servers: List<String> = emptyList(),
    val bearerAuth: Boolean = false,
    val publicRoutes: Set<String> = emptySet(),
)

internal const val DEFAULT_SPEC_VERSION: String = "3.1.0"

/**
 * Builds an OpenAPI document from registered routes. [specVersion] accepts `3.1.0`, `3.2.0`, and `3.2.1`.
 *
 * - Controller routes contribute parameters, request bodies, and response schemas from their Kotlin signatures.
 * - Lambda routes contribute their method, path, and path variables only.
 * - Classes become schemas under `components/schemas`, with the JSON names from their serializers.
 * - [ApiOperation], [ApiResponse], and [Schema] add descriptions, extra responses, and examples. `@Deprecated` marks an operation deprecated.
 */
public class OpenApiGenerator(private val specVersion: String, private val info: OpenApiInfo = OpenApiInfo()) {
    /** Creates a generator that emits OpenAPI 3.1.0. */
    @JvmOverloads
    public constructor(info: OpenApiInfo = OpenApiInfo()) : this(DEFAULT_SPEC_VERSION, info)

    private val isOpenApi32 = specVersion == "3.2.0" || specVersion == "3.2.1"

    /** Where requests name the API version. A versioned route then documents that header or query parameter. */
    internal var apiVersion: ApiVersionConfig? = null
    internal var json: Json = defaultJson()

    init {
        require(specVersion == DEFAULT_SPEC_VERSION || isOpenApi32) {
            "vaxcer.openapi.spec-version must be $DEFAULT_SPEC_VERSION, 3.2.0, or 3.2.1: $specVersion"
        }
    }

    private val binarySchema = if (isOpenApi32) emptyMap() else mapOf("type" to "string", "format" to "binary")
    private val schemas = sortedMapOf<String, Map<String, Any?>>()
    private val componentNames = HashMap<String, String>()
    private val operationIds = HashSet<String>()
    private val functionIds = HashSet<String>()

    /** Returns the document as maps and lists, ready for JSON serialization. [exclude] lists paths to leave out. */
    public fun generate(routes: List<Route>, exclude: Set<String> = emptySet()): Map<String, Any?> =
        generate(routes, emptyList(), exclude)

    /** Applies [customizers] in list order, then omits fields unavailable in the selected version. */
    public fun generate(
        routes: List<Route>,
        customizers: List<OpenApiDocumentCustomizer>,
        exclude: Set<String> = emptySet(),
    ): Map<String, Any?> = prepare(routes, customizers, exclude).document

    internal fun prepare(
        routes: List<Route>,
        customizers: List<OpenApiDocumentCustomizer>,
        exclude: Set<String>,
    ): OpenApiCompatibilityResult {
        val document = customizeOpenApiDocument(baseDocument(routes, exclude), specVersion, customizers)
        return if (isOpenApi32) OpenApiCompatibilityResult(document, emptyList()) else forOpenApi31(document)
    }

    @Synchronized
    private fun baseDocument(routes: List<Route>, exclude: Set<String>): Map<String, Any?> {
        schemas.clear()
        componentNames.clear()
        operationIds.clear()
        functionIds.clear()
        for (route in routes) if (route.pattern.raw !in exclude) route.handler.handlerInfo?.let { functionIds += functionId(it) }
        val paths = sortedMapOf<String, MutableMap<String, Any?>>()
        for (route in routes) {
            val path = route.pattern.raw
            if (path in exclude) continue
            val pathItem = paths.getOrPut(path) { linkedMapOf() }
            if (route.method == HttpMethod.CONNECT) {
                pathItem["additionalOperations"] = mapOf(route.method.name to operation(route))
            } else {
                pathItem[route.method.name.lowercase()] = operation(route)
            }
        }
        return buildMap {
            put("openapi", specVersion)
            put("info", buildMap {
                put("title", info.title)
                put("version", info.version)
                info.description?.let { put("description", it) }
            })
            if (info.servers.isNotEmpty()) put("servers", info.servers.map { mapOf("url" to it) })
            put("paths", paths)
            if (info.bearerAuth) put("security", listOf(mapOf(BEARER_SCHEME to emptyList<String>())))
            val components = buildMap {
                if (schemas.isNotEmpty()) put("schemas", schemas.toMap())
                if (info.bearerAuth) put("securitySchemes", mapOf(BEARER_SCHEME to mapOf("type" to "http", "scheme" to "bearer", "bearerFormat" to "JWT")))
            }
            if (components.isNotEmpty()) put("components", components)
        }
    }

    private fun functionId(handler: HandlerInfo): String = "${handler.controllerType.simpleName}.${handler.function.name}"

    private fun operation(route: Route): Map<String, Any?> {
        val handler = route.handler.handlerInfo
        val operation = linkedMapOf<String, Any?>()
        val parameters = mutableListOf<Map<String, Any?>>()
        val bound = HashSet<String>()
        var hasInput = false

        if (handler != null) {
            val documented = handler.function.findAnnotation<ApiOperation>()
            val requestBodyRef = documented?.requestBodyRef.orEmpty()
            documented?.summary?.takeIf { it.isNotEmpty() }?.let { operation["summary"] = it }
            documented?.description?.takeIf { it.isNotEmpty() }?.let { operation["description"] = it }
            // An overloaded function or one mapped to several HTTP methods needs a different ID for each operation.
            // A numbered ID must not take the ID of another function, such as read_1.
            val id = functionId(handler)
            operation["operationId"] = if (operationIds.add(id)) id else {
                generateSequence(1) { it + 1 }.map { "${id}_$it" }.first { it !in functionIds && operationIds.add(it) }
            }
            operation["tags"] = documented?.tags?.takeIf { it.isNotEmpty() }?.toList() ?: listOf(handler.controllerType.simpleName)
            if (handler.function.annotations.any { it is Deprecated || it is java.lang.Deprecated }) operation["deprecated"] = true
            val form = linkedMapOf<String, Any?>()
            val formRequired = mutableListOf<String>()
            var multipart = false
            for (parameter in handler.function.parameters) {
                if (parameter.kind != KParameter.Kind.VALUE) continue
                val name = parameter.name ?: continue
                val required = !parameter.type.isMarkedNullable && !parameter.isOptional
                val classifier = parameter.type.classifier as? KClass<*>
                val collection = classifier in COLLECTIONS
                val doc = parameter.findAnnotation<Schema>()
                fun parameterSchema() = withValidationConstraints(schema(parameter.type, jsonNames = false), parameter.annotations)
                fun requiredQueryOrHeader() =
                    if (collection) requiresCollectionInput(parameter.annotations, missingIsNull = !required) else required
                parameter.findAnnotation<PathVariable>()?.let {
                    val variable = it.name.ifBlank { name }
                    bound += variable
                    parameters += parameter(variable, "path", true, parameterSchema(), doc)
                    return@let
                } ?: parameter.findAnnotation<RequestParam>()?.let {
                    parameters += parameter(it.name.ifBlank { name }, "query", requiredQueryOrHeader(), parameterSchema(), doc)
                } ?: parameter.findAnnotation<RequestHeader>()?.let {
                    parameters += parameter(it.resolveName(name), "header", requiredQueryOrHeader(), parameterSchema(), doc)
                } ?: parameter.findAnnotation<CookieValue>()?.let {
                    parameters += parameter(it.name.ifBlank { name }, "cookie", required, parameterSchema(), doc)
                } ?: parameter.findAnnotation<FormField>()?.let {
                    val field = it.name.ifBlank { name }
                    form[field] = documentSchema(parameterSchema(), doc)
                    if (required && !collection) formRequired += field
                    if (classifier == FilePart::class || parameter.type.arguments.firstOrNull()?.type?.classifier == FilePart::class) multipart = true
                } ?: parameter.findAnnotation<RequestBody>()?.let {
                    operation["requestBody"] = buildMap {
                        put("required", required)
                        doc?.description?.takeIf { it.isNotEmpty() }?.let { put("description", it) }
                        val content = requestContent(parameter.type, parameter.annotations, requestBodyRef)
                        val consumes = handler.findAnnotation<Consumes>()?.value.orEmpty()
                        put("content", if (consumes.isEmpty()) content else consumes.associateWith { content.values.first() })
                    }
                } ?: run {
                    if (classifier == PageRequest::class) {
                        val limits = parameter.findAnnotation<Pagination>() ?: Pagination()
                        parameters += parameter("page", "query", false, mapOf(
                            "type" to "integer", "format" to "int64", "minimum" to 0, "default" to 0,
                        ))
                        parameters += parameter("size", "query", false, mapOf(
                            "type" to "integer", "minimum" to 1, "maximum" to limits.maxSize, "default" to limits.defaultSize,
                        ))
                    } else if (classifier != null && isSimpleOrCollection(parameter.type)) {
                        parameters += parameter(name, "query", required && !collection, parameterSchema(), doc)
                    }
                }
                hasInput = true
            }
            require(requestBodyRef.isEmpty() || ("requestBody" in operation && form.isEmpty())) {
                "OpenAPI requestBodyRef on ${handler.function.name} requires a JSON @RequestBody parameter"
            }
            if (form.isNotEmpty()) {
                val type = if (multipart) "multipart/form-data" else "application/x-www-form-urlencoded"
                val schema = buildMap {
                    put("type", "object")
                    put("properties", form)
                    if (formRequired.isNotEmpty()) put("required", formRequired)
                }
                operation["requestBody"] = mapOf("required" to formRequired.isNotEmpty(), "content" to mapOf(type to mapOf("schema" to schema)))
            }
        }
        for (variable in route.pattern.variableNames) {
            if (variable !in bound) parameters.add(0, parameter(variable, "path", true, mapOf("type" to "string")))
        }
        versionParameter(route)?.let { parameters += it }
        if (parameters.isNotEmpty()) operation["parameters"] = parameters
        val secured = info.bearerAuth && "${route.method.name} ${route.pattern.raw}" !in info.publicRoutes
        if (info.bearerAuth && !secured) operation["security"] = emptyList<Any>()
        operation["responses"] = responses(handler, route.method, hasInput, secured)
        return operation
    }

    /** The header, or else the query parameter, that selects [route]. A request without it reaches the route only through the default version. */
    private fun versionParameter(route: Route): Map<String, Any?>? {
        val version = route.version ?: return null
        val source = apiVersion ?: return null
        val (name, location) = source.header?.let { it to "header" } ?: (source.queryParameter!! to "query")
        return parameter(name, location, version != source.defaultVersion, mapOf("type" to "string", "enum" to listOf(version)))
    }

    private fun parameter(name: String, location: String, required: Boolean, schema: Map<String, Any?>, doc: Schema? = null) = buildMap {
        put("name", name)
        put("in", location)
        doc?.description?.takeIf { it.isNotEmpty() }?.let { put("description", it) }
        put("required", required)
        put("schema", schema)
        doc?.example?.takeIf { it.isNotEmpty() }?.let { put("example", example(it, schema)) }
    }

    /** Adds the description and example of [doc] to [schema]. */
    private fun documentSchema(schema: Map<String, Any?>, doc: Schema?): Map<String, Any?> {
        if (doc == null || doc.description.isEmpty() && doc.example.isEmpty()) return schema
        return buildMap {
            putAll(schema)
            doc.description.takeIf { it.isNotEmpty() }?.let { put("description", it) }
            doc.example.takeIf { it.isNotEmpty() }?.let { put("examples", listOf(example(it, schema))) }
        }
    }

    private fun example(value: String, schema: Map<String, Any?>): Any {
        val type = (schema["type"] as? List<*>)?.firstOrNull() ?: schema["type"]
        return when (type) {
            "integer" -> value.toBigIntegerOrNull()
            "number" -> value.toBigDecimalOrNull()
            "boolean" -> value.toBooleanStrictOrNull()
            else -> null
        } ?: value
    }

    private fun requestContent(type: KType, annotations: List<Annotation>, ref: String): Map<String, Any?> {
        val classifier = type.classifier as? KClass<*>
        val content = when {
            classifier == String::class -> mapOf("text/plain" to mapOf("schema" to withValidationConstraints(schema(type), annotations)))
            classifier == ByteArray::class || classifier?.qualifiedName == "org.vaxcer.web.http.RequestBodyStream" ->
                mapOf("application/octet-stream" to mapOf("schema" to binarySchema))
            classifier == Flow::class -> {
                val element = type.arguments.firstOrNull()?.type
                when (element?.classifier) {
                    ByteArray::class -> mapOf("application/octet-stream" to mapOf("schema" to binarySchema))
                    String::class -> mapOf("text/plain" to mapOf("schema" to mapOf("type" to "string")))
                    else -> {
                        val key = if (isOpenApi32) "itemSchema" else "schema"
                        mapOf("application/x-ndjson" to mapOf(key to (element?.let(::valueSchema) ?: emptyMap())))
                    }
                }
            }
            else -> {
                val jsonSchema = if (ref.isEmpty()) valueSchema(type, annotations) else schemaReference(ref)
                mapOf("application/json" to mapOf("schema" to jsonSchema))
            }
        }
        require(ref.isEmpty() || "application/json" in content) {
            "OpenAPI requestBodyRef requires a JSON @RequestBody parameter, but $type uses ${content.keys.single()}"
        }
        return content
    }

    private fun responses(handler: HandlerInfo?, method: HttpMethod, hasInput: Boolean, secured: Boolean): Map<String, Any?> {
        val responses = linkedMapOf<String, Any?>()
        if (handler == null) {
            responses["default"] = mapOf("description" to "Response")
            if (secured) addSecurityResponses(responses)
            return responses
        }
        val status = handler.function.findAnnotation<ResponseStatus>()?.resolveStatus()?.code ?: 200
        if (hasInput) responses["400"] = mapOf("description" to "Invalid request")
        if (secured) addSecurityResponses(responses)
        val documented = handler.function.findAnnotations<ApiResponse>().associateBy { it.status.toString() }
        val statusKey = status.toString()
        if (statusKey !in responses && statusKey !in documented) {
            responses[statusKey] = buildMap {
                put("description", describe(status))
                responseContent(handler, method, status)?.let { put("content", it) }
            }
        }
        if (handler.function.findAnnotation<RateLimit>() != null && "429" !in responses) {
            responses["429"] = buildMap {
                put("description", "Too many requests")
                put("headers", mapOf(HttpHeader.RETRY_AFTER.fieldName to mapOf(
                    "description" to "Seconds until the current rate limit window ends",
                    "schema" to mapOf("type" to "integer", "minimum" to 1),
                )))
                if (method != HttpMethod.HEAD) put("content", mapOf("text/plain" to mapOf("schema" to mapOf("type" to "string"))))
            }
        }
        for ((code, response) in documented) {
            responses[code] = documentedResponse(response, handler, method, status)
        }
        return responses.toSortedMap(compareBy { it.toIntOrNull() ?: Int.MAX_VALUE })
    }

    private fun documentedResponse(response: ApiResponse, handler: HandlerInfo, method: HttpMethod, handlerStatus: Int): Map<String, Any?> = buildMap {
        put("description", response.description.ifEmpty { describe(response.status) })
        if (response.headers.isNotEmpty()) put("headers", response.headers.associate { header ->
            header.name to buildMap {
                put("schema", schema(header.type.starProjectedType, jsonNames = false))
                if (header.description.isNotEmpty()) put("description", header.description)
                if (header.required) put("required", true)
            }
        })
        if (method == HttpMethod.HEAD || !statusAllowsBody(response.status)) return@buildMap
        val mediaTypes = linkedMapOf<String, ApiContent>()
        if (response.type != Unit::class || response.ref.isNotEmpty()) {
            mediaTypes["application/json"] = ApiContent("application/json", response.type, ref = response.ref)
        }
        for (media in response.content) mediaTypes[media.mediaType] = media
        if (mediaTypes.isNotEmpty()) {
            put("content", mediaTypes.mapValues { (_, media) -> documentedMedia(media, response.status) })
        } else if (response.inferReturnType && response.status == handlerStatus && handlerStatus in 200..299) {
            responseContent(handler, method, handlerStatus)?.let { put("content", it) }
        }
    }

    private fun documentedMedia(media: ApiContent, status: Int): Map<String, Any?> = buildMap {
        if (media.ref.isNotEmpty()) {
            put("schema", schemaReference(media.ref))
        } else if (media.type != Unit::class) {
            val rawBytes = media.type == ByteArray::class && !JsonCodec.isJson(media.mediaType)
            put("schema", if (rawBytes) binarySchema else schema(media.type.starProjectedType))
        }
        if (media.examples.isEmpty()) return@buildMap
        put("examples", media.examples.associate { example ->
            val value = try {
                parseOpenApiJson(example.value).toJsonValue()
            } catch (error: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid JSON in OpenAPI example '${example.name}' for response $status (${media.mediaType})", error)
            }
            example.name to buildMap {
                put("value", value)
                if (example.summary.isNotEmpty()) put("summary", example.summary)
                if (example.description.isNotEmpty()) put("description", example.description)
            }
        })
    }

    private fun schemaReference(ref: String): Map<String, String> {
        require(ref.isNotBlank()) { "An OpenAPI schema reference must not be blank" }
        return mapOf("\$ref" to ref)
    }

    private fun addSecurityResponses(responses: MutableMap<String, Any?>) {
        responses["401"] = mapOf("description" to "Missing or invalid bearer token")
        responses["403"] = mapOf("description" to "Insufficient scope or role")
    }

    /** Returns response content by media type, or null for an empty body. */
    private fun responseContent(handler: HandlerInfo, method: HttpMethod, status: Int): Map<String, Any?>? {
        if (method == HttpMethod.HEAD || !statusAllowsBody(status)) return null
        val type = handler.function.returnType
        val inferred = responseContent(type) ?: return null
        val produces = handler.findAnnotation<Produces>()?.value.orEmpty()
        if (produces.isEmpty()) return inferred
        val stream = (type.arguments.firstOrNull()?.type.takeIf { type.classifier == ResponseEntity::class } ?: type).classifier == Flow::class
        // The formats of one value share a schema. Stream formats differ, so only a listed format that the generator infers has one.
        return produces.associateWith { mediaType -> inferred[mediaType] ?: if (stream) emptyMap<String, Any?>() else inferred.values.first() }
    }

    private fun responseContent(type: KType): Map<String, Any?>? {
        val classifier = type.classifier as? KClass<*> ?: return mapOf("application/json" to mapOf("schema" to emptyMap<String, Any?>()))
        return when {
            classifier == Unit::class || classifier == Nothing::class -> null
            classifier == HttpResponse::class -> mapOf("*/*" to emptyMap<String, Any?>())
            classifier == ResponseEntity::class -> type.arguments.firstOrNull()?.type?.let(::responseContent)
            classifier == String::class -> mapOf("text/plain" to mapOf("schema" to mapOf("type" to "string")))
            classifier == View::class -> mapOf("text/html" to mapOf("schema" to mapOf("type" to "string")))
            classifier == ByteArray::class -> mapOf("application/octet-stream" to mapOf("schema" to binarySchema))
            classifier == Path::class || classifier == File::class -> mapOf("*/*" to mapOf("schema" to binarySchema))
            classifier == Flow::class -> streamResponseContent(type.arguments.firstOrNull()?.type)
            else -> mapOf("application/json" to mapOf("schema" to schema(type)))
        }
    }

    private fun streamResponseContent(element: KType?): Map<String, Any?> {
        val events = if (isOpenApi32) mapOf("itemSchema" to SSE_ITEM) else mapOf("schema" to mapOf("type" to "string"))
        if (element?.classifier == ServerSentEvent::class) return mapOf("text/event-stream" to events)
        val item = element?.let(::valueSchema) ?: emptyMap()
        return buildMap {
            when (element?.classifier) {
                String::class -> put("text/plain", mapOf("schema" to mapOf("type" to "string")))
                ByteArray::class -> put("application/octet-stream", mapOf("schema" to binarySchema))
                else -> put("application/json", mapOf("schema" to mapOf("type" to "array", "items" to item)))
            }
            put("text/event-stream", events)
            put("application/x-ndjson", if (isOpenApi32) mapOf("itemSchema" to item) else emptyMap())
        }
    }

    private fun describe(status: Int): String = org.vaxcer.web.http.HttpStatus.valueOf(status).reason.takeIf { it != "Unknown" } ?: "Response"

    private fun isSimpleOrCollection(type: KType): Boolean {
        val classifier = type.classifier as? KClass<*> ?: return false
        if (StringConverters.isSimple(classifier)) return true
        val element = type.arguments.singleOrNull()?.type?.classifier as? KClass<*> ?: return false
        return classifier in COLLECTIONS && StringConverters.isSimple(element)
    }

    /** Returns the JSON schema of [type], registering class schemas as components. */
    internal fun schema(type: KType, jsonNames: Boolean = true): Map<String, Any?> {
        val classifier = type.classifier as? KClass<*> ?: return emptyMap()
        simpleSchema(classifier)?.let { return it }
        if (classifier.java.isEnum) {
            val names = if (jsonNames) descriptor(type)?.elementNames?.toList() else null
            return mapOf("type" to "string", "enum" to (names ?: classifier.java.enumConstants.map { (it as Enum<*>).name }))
        }
        val arguments = type.arguments.map { it.type }
        if (classifier.java.isArray || classifier == Flow::class || classifier == Sequence::class || classifier.isSubclassOf(Iterable::class)) {
            val items = arguments.firstOrNull()?.let { if (jsonNames) valueSchema(it) else schema(it, jsonNames = false) }
                ?: classifier.java.componentType?.let { simpleSchema(it.kotlin) } ?: emptyMap()
            return if (classifier.isSubclassOf(Set::class)) mapOf("type" to "array", "items" to items, "uniqueItems" to true)
            else mapOf("type" to "array", "items" to items)
        }
        if (classifier.isSubclassOf(Map::class)) {
            return mapOf("type" to "object", "additionalProperties" to (arguments.getOrNull(1)?.let(::valueSchema) ?: emptyMap()))
        }
        if (classifier == Any::class || classifier.java.isInterface && !classifier.isSealed && classifier.typeParameters.isEmpty() && classifier.memberProperties.isEmpty()) {
            return emptyMap()
        }
        return mapOf("\$ref" to "#/components/schemas/${component(classifier, type)}")
    }

    private fun descriptor(type: KType): SerialDescriptor? {
        // @ApiResponse may name a generic class without providing its type arguments.
        if (!type.isConcrete()) return null
        return json.serializersModule.serializerOrNull(type.withNullability(false))?.descriptor
    }

    /** JSON null is distinct from an omitted field or request body. */
    private fun valueSchema(type: KType, annotations: List<Annotation> = emptyList()): Map<String, Any?> {
        val value = withValidationConstraints(schema(type), annotations)
        return if (type.isMarkedNullable) nullable(value) else value
    }

    private fun substitute(type: KType, bindings: Map<KTypeParameter, KType?>): KType {
        if (bindings.isEmpty()) return type
        val classifier = type.classifier ?: return type
        if (classifier is KTypeParameter) {
            val bound = bindings[classifier] ?: return type
            return if (type.isMarkedNullable) bound.withNullability(true) else bound
        }
        val arguments = type.arguments.map { projection ->
            val argument = projection.type ?: return@map projection
            KTypeProjection(projection.variance, substitute(argument, bindings))
        }
        return if (arguments == type.arguments) type else classifier.createType(arguments, type.isMarkedNullable, type.annotations)
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun component(classifier: KClass<*>, type: KType): String {
        val arguments = type.arguments.map { it.type }
        val key = classifier.qualifiedName + arguments.joinToString(",", "<", ">") { it.toString() }
        componentNames[key]?.let { return it }
        val base = (classifier.simpleName ?: "Object") + arguments.joinToString("") { (it?.classifier as? KClass<*>)?.simpleName ?: "" }
        var name = base
        var suffix = 2
        while (schemas.containsKey(name)) name = base + suffix++
        componentNames[key] = name
        schemas[name] = emptyMap() // Reserve the name so that recursive types refer to it.

        val bindings = classifier.typeParameters.zip(arguments).toMap()
        val constructorParameters = classifier.primaryConstructor?.parameters.orEmpty().associateBy { it.name }
        val descriptor = descriptor(type)
        if (descriptor?.isInline == true && constructorParameters.size == 1) {
            val wrapped = substitute(constructorParameters.values.single().type, bindings)
            schemas[name] = documentSchema(valueSchema(wrapped), classifier.findAnnotation<Schema>())
            return name
        }
        val variants = if (descriptor?.kind == PolymorphicKind.SEALED) discriminatedVariants(type, descriptor) else emptyMap()
        // Each subtype can rename or omit a property declared by the sealed base.
        val members = if (variants.isEmpty()) classifier.memberProperties else emptyList()
        val fields = descriptor?.takeIf { it.kind == StructureKind.CLASS || it.kind == StructureKind.OBJECT }
        val properties = linkedMapOf<String, Map<String, Any?>>()
        val required = mutableListOf<String>()
        for (property in members) {
            if (property.findAnnotation<Transient>() != null) continue
            val serialName = property.findAnnotation<SerialName>()?.value ?: property.name
            val constructorParameter = constructorParameters[property.name]
            val propertyType = substitute(property.returnType, bindings)
            val jsonName: String
            val isRequired: Boolean
            if (fields != null) {
                val index = fields.getElementIndex(serialName)
                if (index < 0) continue
                jsonName = json.configuration.namingStrategy?.serialNameForJson(fields, index, serialName) ?: serialName
                isRequired = !fields.isElementOptional(index) && (json.configuration.explicitNulls || !propertyType.isMarkedNullable)
            } else {
                if (property.visibility != KVisibility.PUBLIC) continue
                jsonName = serialName
                isRequired = !propertyType.isMarkedNullable && constructorParameter?.isOptional != true
            }
            val annotations = listOfNotNull(constructorParameter?.annotations, property.annotations, property.getter.annotations,
                property.javaField?.annotations?.toList()).flatten()
            properties[jsonName] = documentSchema(valueSchema(propertyType, annotations), annotations.filterIsInstance<Schema>().firstOrNull())
            if (isRequired) required += jsonName
        }
        schemas[name] = buildMap {
            put("type", "object")
            classifier.findAnnotation<Schema>()?.description?.takeIf { it.isNotEmpty() }?.let { put("description", it) }
            put("properties", properties)
            if (required.isNotEmpty()) put("required", required)
            putAll(variants)
        }
        return name
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun discriminatedVariants(base: KType, baseDescriptor: SerialDescriptor): Map<String, Any?> {
        if (json.configuration.useArrayPolymorphism || json.configuration.classDiscriminatorMode == ClassDiscriminatorMode.NONE) return emptyMap()
        val property = baseDescriptor.annotations.filterIsInstance<JsonClassDiscriminator>().firstOrNull()?.discriminator
            ?: json.configuration.classDiscriminator
        fun variants(type: KClass<*>): List<KClass<*>> =
            if (type.isSealed) type.sealedSubclasses.flatMap(::variants) else listOf(type)

        // A partial oneOf would reject valid variants. Resolve all names before registering any components.
        val resolved = variants(base.classifier as KClass<*>).sortedBy { it.qualifiedName }.map { subtype ->
            val type = variantType(subtype, base)
            val id = type?.let(::descriptor)?.serialName
            if (type == null || id == null) {
                LoggerFactory.getLogger(OpenApiGenerator::class.java).warn(
                    "Cannot resolve subtype {} of {}. Omitting oneOf and discriminator from the OpenAPI schema.",
                    subtype.qualifiedName, base,
                )
                return emptyMap()
            }
            Triple(subtype, type, id)
        }
        if (resolved.isEmpty()) return emptyMap()
        val mapping = sortedMapOf<String, String>()
        val alternatives = resolved.map { (subtype, type, id) ->
            val ref = "#/components/schemas/${component(subtype, type)}"
            mapping[id] = ref
            // The discriminator selects a branch. The enum makes structurally identical variants exclusive.
            mapOf("\$ref" to ref, "required" to listOf(property), "properties" to mapOf(property to mapOf("enum" to listOf(id))))
        }
        return mapOf("oneOf" to alternatives, "discriminator" to mapOf("propertyName" to property, "mapping" to mapping))
    }

    private fun variantType(subtype: KClass<*>, base: KType): KType? {
        if (subtype.typeParameters.isEmpty()) return subtype.starProjectedType
        val parent = subtype.allSupertypes.firstOrNull { it.classifier == base.classifier } ?: return null
        val bindings = mutableMapOf<KTypeParameter, KTypeProjection>()
        // Match the inherited type to the handler's type. A subtype can reorder or nest its parameters.
        fun bind(declared: KType, actual: KType) {
            if (declared.classifier != actual.classifier) return
            for ((parameter, argument) in declared.arguments.zip(actual.arguments)) {
                val type = parameter.type ?: continue
                val key = type.classifier
                if (key is KTypeParameter) bindings[key] = argument
                else argument.type?.let { bind(type, it) }
            }
        }
        bind(parent, base)
        return subtype.createType(subtype.typeParameters.map { bindings[it] ?: return null })
    }

    private fun nullable(schema: Map<String, Any?>): Map<String, Any?> = when (val type = schema["type"]) {
        "null" -> schema
        is String -> buildMap {
            putAll(schema)
            put("type", listOf(type, "null"))
            (schema["enum"] as? List<*>)?.let { put("enum", it + listOf(null)) }
        }
        null -> if (schema.isEmpty()) schema else mapOf("anyOf" to listOf(schema, mapOf("type" to "null")))
        else -> schema
    }

    private fun simpleSchema(classifier: KClass<*>): Map<String, Any?>? = when (classifier) {
        String::class, Char::class -> mapOf("type" to "string")
        Int::class, Short::class, Byte::class -> mapOf("type" to "integer", "format" to "int32")
        Long::class -> mapOf("type" to "integer", "format" to "int64")
        Float::class -> mapOf("type" to "number", "format" to "float")
        Double::class -> mapOf("type" to "number", "format" to "double")
        BigDecimal::class -> mapOf("type" to "number")
        BigInteger::class -> mapOf("type" to "integer")
        UByte::class, UShort::class, UInt::class, ULong::class -> mapOf("type" to "integer", "minimum" to 0)
        Boolean::class -> mapOf("type" to "boolean")
        UUID::class, kotlin.uuid.Uuid::class -> mapOf("type" to "string", "format" to "uuid")
        LocalDate::class -> mapOf("type" to "string", "format" to "date")
        LocalTime::class -> mapOf("type" to "string", "format" to "time")
        Instant::class, kotlin.time.Instant::class, OffsetDateTime::class, ZonedDateTime::class, LocalDateTime::class -> mapOf("type" to "string", "format" to "date-time")
        java.time.Duration::class, kotlin.time.Duration::class -> mapOf("type" to "string", "format" to "duration")
        JsonObject::class -> mapOf("type" to "object")
        JsonArray::class -> mapOf("type" to "array", "items" to emptyMap<String, Any?>())
        JsonNull::class -> mapOf("type" to "null")
        JsonPrimitive::class -> mapOf("type" to listOf("string", "number", "boolean", "null"))
        JsonElement::class -> emptyMap()
        FilePart::class -> binarySchema
        else -> null
    }

    private companion object {
        val SSE_ITEM = mapOf(
            "type" to "object",
            "properties" to mapOf(
                "data" to mapOf("type" to "string"),
                "event" to mapOf("type" to "string"),
                "id" to mapOf("type" to "string"),
                "retry" to mapOf("type" to "integer", "minimum" to 0),
            ),
        )
        const val BEARER_SCHEME = "bearerAuth"
        val COLLECTIONS: Set<KClass<*>> = setOf(List::class, Collection::class, Iterable::class, Set::class)
    }
}
