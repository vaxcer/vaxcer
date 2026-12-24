---
description: Serve a classpath JSON contract or generate an OpenAPI 3.1 or 3.2 document from routes and view it in Swagger UI
---

# OpenAPI documents

The `vaxcer` dependency includes OpenAPI support through `vaxcer-web`. Set `vaxcer.openapi.enabled` to `true` in `application.toml`. At startup, vaxcer generates the document from the registered routes and caches it for subsequent requests.

Set `spec-version` in `application.toml` to `"3.1.0"` (the default), `"3.2.0"`, or `"3.2.1"`. Both 3.2 versions support the same features. Use `version` for your application's API version.

```toml
[vaxcer.openapi]
enabled = true
spec-version = "3.2.1"
title = "Orders API"
version = "1.4.0"
servers = ["https://api.example.com"]
exclude-paths = ["/health", "/health/live", "/health/ready", "/metrics"]
ui = true
```

With these settings, `GET /openapi.json` returns `"3.2.1"` in `openapi` and `"1.4.0"` in `info.version`. Swagger UI is at `GET /swagger-ui`.

List each registered path pattern exactly as written in `exclude-paths`. Specify `/health` and `/health/live` separately. A match removes all HTTP methods for that path from the generated document and Swagger UI. The route still serves requests. Vaxcer automatically excludes the document path and the enabled UI path.

When Vaxcer omits 3.2-only entries from a 3.1.0 document, it logs their locations in one `WARN` before the server starts listening. For example, a registered `QUERY` route still handles requests when the 3.1.0 document omits its operation. Set `spec-version` to `"3.2.0"` or `"3.2.1"` to include it.

## Serve an existing JSON contract

Put the JSON document in `src/main/resources/contracts/orders.json` and set its classpath location in `application.toml`.

```toml
[vaxcer.openapi]
enabled = true
source = "classpath:/contracts/orders.json"
path = "/v3/api-docs"
ui = true
```

`GET /v3/api-docs` returns the file unchanged with `Content-Type: application/json`. Swagger UI loads the same URL. Setting `source` bypasses `spec-version`, `exclude-paths`, document customizers, and version filtering. Edit the JSON file to change the published paths, API title, version, servers, or security schemes.

Clients resolve relative references. For example, if a 3.2 document has no `$self`, a `"$ref": "orders-path.json"` under `paths` resolves to `/v3/orders-path.json`. If the document sets `$self`, clients use that URI as the base. Serve the referenced file where clients will look for it. [OpenAPI base URI rules](https://spec.openapis.org/oas/v3.2.1.html#establishing-the-base-uri)

Vaxcer reads the file once during startup and checks that it contains a single JSON object. A missing file or invalid JSON stops startup. For a native image, include the resource in the application's reachability metadata. Omit `source` to generate the document from the registered routes.

## What the document contains

| Source | Document content |
|---|---|
| `@PathVariable`, `@RequestParam`, `@RequestHeader`, `@CookieValue`, and unannotated scalar parameters | Path parameters are always required. Other scalar parameters are required if they have no default and their type is non-nullable. |
| `@RequestBody` | Objects use JSON, strings use plain text, and byte arrays use binary. A `Flow<T>` of objects uses NDJSON. With [`@Consumes`](./formats#request-body), the generator lists each declared media type with the request body schema. |
| `@FormField` | A `multipart/form-data` schema if a field is a file, otherwise `application/x-www-form-urlencoded` |
| Return type | The generator infers the response schema from `T` in `ResponseEntity<T>`, `Flow<T>`, and similar types. `@ResponseStatus` sets the status. The generator skips body inference for HEAD and for 1xx, 204, 205, and 304 responses. |
| Data classes | `components.schemas` reflects `@SerialName`, `@Transient`, nullability, enums, and generic type arguments. |

List and set parameters in the query or headers, and collection-valued form fields, are optional by default. For example, omitting `@RequestParam tags: List<String>` gives the handler an empty list. Adding `@Size(min = 1)` in the default validation group marks this parameter as required. For a nullable query parameter such as `List<String>?` that receives `null` when omitted, `@Size` alone leaves the parameter optional.

For [JSON trees](./json#json-nodes), `JsonObject` describes an object with arbitrary keys and `JsonArray` describes an array. `JsonPrimitive` accepts a string, number, boolean, or null. `JsonElement` accepts any JSON value.

For an `@Serializable` DTO, the generator checks the serializer to determine which fields are required. With the default JSON settings, a nullable field without a default is required and accepts `null`. Add `= null` if callers can omit the field. A property with `@Required` remains required even if it has a default. A `ByteArray` property in a JSON object is an array of integers.

The generator reads default-group Jakarta Validation constraints on DTO properties and handler parameters. It maps numeric bounds and signs, `@Size` for strings, arrays, or maps, and simple portable `@Pattern` expressions without flags. For sealed `@Serializable` types with a discriminator property, it generates `oneOf` and `discriminator` when it can resolve the subtype names. Use a document customizer for other validation groups, serialization rules, or schema keywords.

In both 3.2 versions, `itemSchema` describes each item in an NDJSON request or response and each event in an SSE response. A route registered with `HttpMethod.QUERY` appears as `query`. A `CONNECT` route appears under `additionalOperations.CONNECT`.

For `Flow<T>`, the generator lists the element type's default format, SSE, and NDJSON. For `Flow<ServerSentEvent<T>>` it lists only SSE. [`@Produces`](./formats) limits the list to the declared types. If `ResponseEntity` sets a fixed `Content-Type`, document it with [`@ApiResponse` and `content`](./openapi-customization#annotations).

The generator uses the controller name as the tag and `Controller.function` as the `operationId`. For duplicate IDs it appends a number, starting with `Controller.function_1` and skipping IDs reserved for other functions. For lambda routes it infers only path variables.

## Customize the generated document

- <span id="descriptions-and-examples"></span>[Add descriptions and response examples to a controller](./openapi-customization#annotations)
- <span id="reuse-a-schema-for-a-request-and-response"></span>[Reference a shared schema in a request and response](./openapi-customization#schema-references)
- <span id="edit-the-generated-document-in-kotlin"></span>[Edit document fields in Kotlin](./openapi-customization#document-customizers)

## Security schemes

With the [security module](./security) enabled (`vaxcer.security.enabled = true`), the generated document declares a JWT bearer scheme.

- `components.securitySchemes.bearerAuth` declares a `type: http`, `scheme: bearer` scheme, and the document requires it everywhere.
- A route with a `PUBLIC` policy in `vaxcer.security.routes` or `@AccessPolicy` gets `security: []`, which marks it as callable without authentication.
- Other routes list 401 and 403 responses.

To choose yourself, for example when a gateway in front of the service authenticates requests, set `bearer-auth`. Without the security module, the generator does not read `PUBLIC` policies, so every operation requires the scheme.

```toml
[vaxcer.openapi]
bearer-auth = true    # false leaves the scheme out even with the security module enabled
```

## Limitations

- A HEAD operation can show `content` for an explicit `@ApiResponse` body or an automatic `@RateLimit` 429 response. The server sends no body.
- `Flow<String>` and `Flow<ByteArray>` support JSON arrays with `Accept: application/json`, but the inferred list omits that format.
- For a contract that targets both 3.1 and 3.2, use absolute URIs for external references that depend on the 3.2 `$self` base URI, or set them per version in the customizer. When preparing 3.1 output, Vaxcer can inline a reusable media type from the same document. An external media type reference leaves the media type without a schema.
- The route-based generator uses reflection. In a native image, `vaxcer-web` provides reflection metadata for its settings classes and annotations, and [KSP](./ksp) generates metadata for controllers and their parameter and return types. Without KSP, register controller types yourself.
- For a controller function with parameters, the document lists a 400 response alongside the normal response. Describe error body schemas with `@ApiResponse`.
- Swagger UI loads its scripts from the jsDelivr CDN. If the CDN is unreachable, read the JSON document directly at the configured `vaxcer.openapi.path`.
- With the security module enabled, add access rules for both paths. Decide whether to expose the document in production.
- If one method and path have handlers for several [API versions](./controllers#api-versioning), the document contains only one. The generator selects the handler of `vaxcer.server.api-version.default-version`, then the handler without `@ApiVersion`, then the handler of the highest version. It compares versions by the numbers between dots. The operation of a versioned handler lists the `vaxcer.server.api-version` header, or else the query parameter, with the handler's version. The parameter is required unless the version is the default version.
