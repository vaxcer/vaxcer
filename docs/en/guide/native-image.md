---
description: Build a native executable with GraalVM and register reflection metadata
---

# Native images

In the [getting-started application](./getting-started), add [KSP](./ksp) and the GraalVM Native Build Tools plugin to `build.gradle.kts`. The build uses metadata from the framework JAR and metadata that KSP generates for the app. You can skip the tracing agent for this example.

```kotlin
plugins {
    kotlin("jvm") version "2.5.0"
    id("com.google.devtools.ksp") version "2.3.15"
    id("org.graalvm.buildtools.native") version "1.1.20"
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0")
    ksp("org.vaxcer:vaxcer-ksp:1.5.0")
}

graalvmNative {
    toolchainDetection.set(false)
    binaries.named("main") {
        imageName.set("app")
        mainClass.set("com.example.AppKt")
    }
}
```

Set the path to your GraalVM for JDK 25 installation, then build and run the executable.

```bash
export GRAALVM_HOME=/path/to/graalvm-jdk-25
export JAVA_HOME="$GRAALVM_HOME"
./gradlew nativeCompile
./build/native/nativeCompile/app
```

With the executable running on its default port, send a request from another terminal.

```sh
curl http://localhost:8080/greet/kim
```

```json
{"message":"hello, kim"}
```

On GraalVM 25, `vaxcer-metrics` supports Prometheus scraping and `vaxcer-security` supports HTTPS public key retrieval. The security module registers the HTTPS protocol at build time for JWKS requests.

With a PLAINTEXT broker, `vaxcer-data-kafka` was verified in a native image for two tasks.

- A KSP-registered subscription receives messages with the default byte-array serialization and commits offsets.
- A KSP-registered fixed-delay worker injects `KafkaTopicInspector` and reads topic IDs and partition offsets. [Register a fixed-delay worker](./background-jobs#fixed-delay-jobs)

CI builds `samples/native-check` in a GraalVM 25 container, then sends HTTP requests to the native executable to check these features.

- **Documentation and serialization** — OpenAPI document generation and annotations, and serialization of Kotlin collections, `Pair`, and `Triple`.
- **Request and response bodies** — XML, YAML, CBOR, and Smile [requests and responses](./formats), CSV responses, file and ZIP downloads, and HTML rendered from a `View`.
- **Server behavior** — h2c HTTP/2 and its concurrent stream setting, multipart temporary files, streaming body read timeouts, static file `ETag`, `Range`, and precompressed files, WebSocket permessage-deflate, and graceful shutdown.

To run the same checks locally, run these commands from the repository root.

```sh
docker build -f samples/native-check/Dockerfile -t vaxcer-native-check .
docker run --rm vaxcer-native-check
```

## Metadata coverage

KSP includes the following types in the application metadata.

- Components, controllers, `@ConfigurationProperties` classes, and `@Vaxel` return types
- Parameter and return types of handlers and `@HttpClient` methods, types reached recursively through their properties, and subclasses of sealed classes
- Classes named in annotation arguments of handlers, such as `Problem` in `@ApiResponse(type = Problem::class)`
- Proxies for `@HttpClient` interfaces

vaxcer-web registers the Kotlin standard types that Jackson reads by reflection: `Pair`, `Triple`, unsigned integers, ranges, `IndexedValue`, `Regex`, `Uuid`, `kotlin.time.Instant`, and internal collection classes of the standard library. The image includes only the types that the application uses.

Register metadata for types you access through reflection if they do not appear in function declarations. Examples include objects sent inside a `Map<String, Any>` and classes loaded through `Class.forName`. Libraries that use reflection internally also need metadata.

Save the metadata file as `reachability-metadata.json` under `src/main/resources/META-INF/native-image/`. You can also enable `metadataRepository` in Native Build Tools.

## Limitations

- The framework includes files under `static/` on the classpath in the image. If `vaxcer.static.locations` names another `classpath:` location, register that path in your resource metadata.
- Classpath scanning is unavailable. Startup fails if there are no generated definitions.
- In a native image, `vaxcer.server.transport = "auto"` selects NIO. You can select epoll or kqueue explicitly. Each launch then extracts native libraries to temporary files, adding several hundred milliseconds to startup.
- For [HTTP/3](./server#http3), add `netty-codec-http3` and keep the target platform's `netty-codec-native-quic` JAR on the classpath when you run `./gradlew nativeCompile`, even with NIO. GraalVM reads the JNI metadata from `META-INF/native-image/io.netty/netty-codec-native-quic/jni-config.json` in that JAR.
- Logback supports the Console, File, RollingFile, and Async appenders. Add metadata for other appenders.
- Native image support for `vaxcer-data` and `vaxcer-data-redis` has not been verified.
