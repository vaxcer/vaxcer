---
description: Read JSON and CBOR requests, return CSV and other formats, and serve file and ZIP downloads
---

# Request and response formats

By default, the server reads and writes objects as [JSON](./json). To respond in another format, annotate the handler or its controller class with `@Produces`. To read a request body in another format, use [`@Consumes`](#request-body).

The following controller offers JSON and CBOR for one user, and JSON and CSV for the list. Apply the [serialization plugin](./json) and add the CBOR dependency to your application's `build.gradle.kts`.

```kotlin
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-cbor:1.13.0")
}
```

```kotlin
import kotlinx.serialization.Serializable
import org.vaxcer.web.annotation.*
import org.vaxcer.web.http.MediaType

@Serializable
data class User(val id: Long, val name: String)

@Controller
@RequestMapping("/users")
class UserController(private val users: UserService) {
    @GetMapping("/{id}")
    @Produces(MediaType.APPLICATION_JSON, MediaType.APPLICATION_CBOR)
    suspend fun get(@PathVariable id: Long): User = users.get(id)

    @GetMapping
    @Produces(MediaType.APPLICATION_JSON, MediaType.TEXT_CSV)
    suspend fun list(): List<User> = users.list()

    @GetMapping("/help")
    @Produces(MediaType.TEXT_HTML)
    fun help(): String = "<h1>Users</h1>"
}
```

## Supported formats {#formats}

| Format | Media types | Return type | Dependency to add |
|---|---|---|---|
| JSON | `application/json`, types ending in `+json` | Serializable value | None |
| CSV | `text/csv` | Serializable object or collection of objects | None |
| CBOR | `application/cbor` | Serializable value | `org.jetbrains.kotlinx:kotlinx-serialization-cbor:1.13.0` |
| Plain text | `text/plain` | Number, Boolean, enum, UUID, date, or time | None |
| HTML, JavaScript, CSS, SVG, and others | Any type | `String` | None |
| Images, PDF, and others | Any type | `ByteArray`, `Path`, `File` | None |
| [HTML template](./templates) | `text/html` | `View` | A template engine |
| NDJSON, SSE | See [Streaming](./streaming#responses) | `Flow<T>` | None |

The server treats a `String`, `ByteArray`, or file as a finished body and does not convert it. The server sends strings as UTF-8. For example, a handler that returns a string with `@Produces(MediaType.TEXT_HTML)` sends `Content-Type: text/html; charset=UTF-8`. The server skips the charset parameter for SSE, raw bytes, and files.

When a handler returns an object and lists CSV or CBOR in `@Produces`, the server checks at startup whether a writer supports the declared return type. If no writer supports it, the application fails to start. For `Any` or `ResponseEntity<*>`, the server checks the body type when it handles the request. The default JSON codec looks up the serializer when it reads a request body or writes a response body.

For generic CSV or CBOR bodies, declare all type arguments. For example, use `List<User>` or `ResponseEntity<List<User>>`. If a handler returns a list as `Any` or `ResponseEntity<*>`, the built-in writers cannot determine the element type. The server selects a format that can encode the list, such as JSON. If none of the declared formats can encode it, the server returns 500.

With `KotlinxJsonCodec`, the built-in CBOR codec uses the serializers you register in the [application's `Json` instance](./json#json-mapper). Use CBOR-compatible serializers for DTOs that you send or receive as CBOR. Types such as `JsonObject` use JSON-only serializers.

The built-in CBOR codec reads and writes `ByteArray` properties as byte strings. If your Kotlin client uses `kotlinx.serialization`, configure it with `Cbor { alwaysUseByteString = true }`.

## CSV {#csv}

With `KotlinxJsonCodec`, the CSV writer uses the application's `Json` naming strategy and serializers for both column headers and row values. For an `@Contextual` field, register its serializer in the same `Json` instance.

The built-in CSV writer uses UTF-8 by default. To use another charset, set the `charset` parameter in `@Produces`, for example `@Produces("text/csv; charset=EUC-KR")`. If the charset cannot represent a character, the writer replaces it with a substitute such as `?` and does not report an error. For example, `김똠` becomes `김?` in EUC-KR. Use UTF-8 if you must preserve the original values.

By default, a [native image](./native-image) includes only UTF-8, UTF-16, US-ASCII, ISO-8859-1, and the default charset of the build environment. If you set a charset that the image does not include, such as EUC-KR, the server returns 500. To use such a charset, add this build option to `build.gradle.kts`. It includes every charset in the JDK, so the executable can be larger.

```kotlin
graalvmNative {
    binaries.named("main") {
        buildArgs.add("-H:+AddAllCharsets")
    }
}
```

The first line contains the column names. Columns come from the serializer for the declared return type, so an empty list still sends the header line. A nested object becomes columns such as `address.city`. The writer joins plain values in a list with semicolons in one cell. This also applies to value classes that wrap plain values, such as `UInt`.

The CSV writer includes default values even if you set `encodeDefaults = false` for JSON. If a serializer omits a field, the export fails. For example, `@EncodeDefault(EncodeDefault.Mode.NEVER)` omits a field when its value matches the default. Remove the annotation or use a separate type for CSV.

The writer leaves cells empty for `null` values. If a row has only one cell and that cell is empty, the writer emits `""` so CSV readers can distinguish the row from a blank line.

```kotlin
import kotlinx.serialization.Serializable

@Serializable
data class Address(val city: String, val zip: String?)

@Serializable
data class Contact(val name: String, val address: Address?, val tags: List<String>)
```

```csv
name,address.city,address.zip,tags
Kim,Seoul,,a;b
Lee,,,
```

Lists of objects, `Map` properties, and types that refer to themselves have no fixed set of columns. The application fails to start if you declare `text/csv` for a type with such a property.

If a value supplied by a user starts with `=`, `+`, `-`, or `@`, a spreadsheet application can run it as a formula. If people open your CSV in a spreadsheet, register this Vaxel. It puts an apostrophe (`'`) in front of such text. Numbers stay unchanged.

```kotlin
@Configuration
class CsvConfig {
    @Vaxel
    fun csvWriter(): MessageBodyWriter = CsvBodyWriter(escapeFormulas = true)
}
```

This setting applies when the writer converts objects to CSV. The default is `false` because a program that reads the CSV would see `'+8210...` instead of `+8210...`.

## How the format is chosen {#precedence}

1. The `Content-Type` set on a `ResponseEntity`
2. `@Produces` on the method
3. `@Produces` on the class
4. The default format of the return type

Set the header to choose a format at run time.

```kotlin
@GetMapping("/{id}/export")
suspend fun export(@PathVariable id: Long): ResponseEntity<User> =
    ResponseEntity.ok(users.get(id)).header("Content-Type", users.exportFormat(id))
```

If the object cannot be written in the format named by the header, the server returns 500 and logs the cause. `@Produces` does not apply to a returned `HttpResponse`.

A class-level `@Produces` does not apply to error responses. To change an error format, annotate the `@ExceptionHandler` method with `@Produces`.

## Select with Accept {#accept}

When `@Produces` lists several formats, the server uses the most specific matching range in `Accept` to find the `q` weight for each format. It sends the format with the highest weight. For the JSON and CSV handler above, `Accept: application/json;q=0.1, */*;q=0.5` gives JSON a weight of 0.1 and CSV a weight of 0.5, so the server sends CSV.

Ties follow the order in `Accept`. If the same range matches several formats, their order in `@Produces` decides. When `Accept` is missing or no format has a positive weight, the server uses the first format in `@Produces`. The server includes `Accept` in `Vary` unless `Vary` is already `*`.

```sh
curl -H 'Accept: text/csv' http://localhost:8080/users
```

```csv
id,name
1,Kim
2,Lee
```

Without `@Produces`, or with a single format, the server does not use `Accept` to choose the format of an object.

## Files {#files}

Return a `Path` or `File` to send the file's contents. The extension determines the `Content-Type`. Call `attachment` with a file name to make the browser save the file.

```kotlin
@GetMapping("/reports/{id}")
suspend fun download(@PathVariable id: Long): ResponseEntity<Path> {
    val report = reports.get(id)
    return ResponseEntity.ok(report.path).attachment("${report.title}.pdf")
}
```

- For a file that would return 200, both GET and HEAD check `If-None-Match` and `If-Modified-Since`. Only GET honors a [byte range](./static-files#range-requests) in the `Range` header.
- The server returns 404 if the path is not a regular file.
- Do not append a request value to a path. A value such as `../` can expose other files. Look up the path in your own storage, as in the example.

`attachment` also works with other bodies. For example, set it on a list sent as CSV to have the browser save it as a file.

## ZIP {#zip}

Use `ResponseEntity.zip` to send several files at once. Call `entry` with a name and its content, which can be a string, a `ByteArray`, a `Path`, or a `Flow<ByteArray>`.

```kotlin
@GetMapping("/orders/{id}/documents")
@Produces(MediaType.APPLICATION_ZIP)
suspend fun documents(@PathVariable id: Long): ResponseEntity<Flow<ByteArray>> {
    val order = orders.get(id)
    return ResponseEntity.zip("order-$id.zip") {
        entry("invoice.pdf", order.invoicePath)
        entry("memo.txt", order.memo)
    }
}
```

`zip` sets the `Content-Type` and the download name. In this example, `@Produces` makes the OpenAPI document show `application/zip`.

- The server compresses and sends the archive in chunks, so it does not hold a large file in memory. The block runs on the blocking worker pool.
- The server sends the status before running the ZIP block. If the block throws, the server closes the HTTP/1.1 connection or the affected HTTP/2 stream. Finish lookups and checks before calling `zip` to report failures with an HTTP status.
- Use a relative entry name such as `reports/invoice.pdf`, with `/` as the separator. Empty path segments and the segments `.` and `..` are invalid.

## Request bodies {#request-body}

List the accepted formats in `@Consumes`. The server then reads `@RequestBody` according to the request's `Content-Type`. To accept CBOR, include [the CBOR dependency](#formats).

Add this method to the `UserController` above. `POST /users/preview` reads JSON or CBOR and returns the user as JSON.

```kotlin
@PostMapping("/preview")
@Consumes(MediaType.APPLICATION_JSON, MediaType.APPLICATION_CBOR)
fun preview(@RequestBody user: User): User = user
```

For example, read an existing user as CBOR and send those bytes to the handler.

```sh
curl -s -H 'Accept: application/cbor' http://localhost:8080/users/1 -o user.cbor
curl -H 'Content-Type: application/cbor' --data-binary @user.cbor http://localhost:8080/users/preview
```

- A format that is not listed returns 415. Malformed input returns 400.
- A request without a `Content-Type` is read as the first listed format.
- Without `@Consumes`, objects are read from JSON only. Handlers that take a `String` or `ByteArray` read the text or bytes directly.
- `@Consumes` on a method replaces the one on its class. It also applies to `String` and `ByteArray` bodies.
- CSV bodies are not converted to objects. Accept a `String` or `Flow<String>` and parse it yourself.

## Add a format {#custom}

To handle objects in XML, YAML, Smile, or another format, register a `MessageBodyWriter` Vaxel for responses and a `MessageBodyReader` Vaxel for requests. Use the library of your choice in each implementation. A reader must throw `BindingException` for malformed input. Declare its media types in `@Consumes`.

This example writes a `Contact` as a vCard.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.web.mvc.MessageBodyWriter
import kotlin.reflect.KType

@Component
class VCardWriter(private val cards: VCardFormatter) : MessageBodyWriter {
    override val mediaTypes = listOf("text/vcard")
    override fun supports(type: KType) = type.classifier == Contact::class
    override fun write(value: Any, type: KType, contentType: String): ByteArray =
        cards.format(value as Contact).toByteArray()
}
```

If several writers support the same format and type, the one with the lowest [`@Order`](./di) value applies. To change JSON encoding, register a [`JsonCodec` Vaxel](./json#custom-codec). The application fails to start if a `MessageBodyWriter` or `MessageBodyReader` declares a JSON media type.
