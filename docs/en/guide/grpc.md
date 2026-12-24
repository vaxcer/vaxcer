---
description: Serve grpc-kotlin services and inject coroutine stubs with per-call deadlines
---

# gRPC

Use `vaxcer-grpc` to run gRPC alongside HTTP. The server can listen on a dedicated port or share the HTTP/2 port. You can also register clients without starting a gRPC server.

## Call a local service {#example}

Add the dependency to `build.gradle.kts`.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-grpc:1.5.0")
}
```

This example assumes you have [generated the Java and Kotlin gRPC sources](https://grpc.io/docs/languages/kotlin/basics/) for this contract. The dependency supplies the runtime libraries. Run the code generators in your build or import a module with the generated code.

```proto
syntax = "proto3";
package demo;
option java_multiple_files = true;

message Message { string text = 1; }

service Echo {
  rpc Say(Message) returns (Message);
  rpc Watch(Message) returns (stream Message);
}
```

Set the server address and the client named `echo` in `profile.toml`. This example uses plaintext on the loopback interface.

```toml
[vaxcer.grpc]
enabled = true
port = 9090

[vaxcer.grpc.client.echo]
target = "127.0.0.1:9090"
plaintext = true
deadline = "3s"
```

Annotate the implementation with `@Service` so that the container registers it as a Vaxel. The server binds each `BindableService` Vaxel. Register the generated client with `grpcClient` and the same name as the configuration section.

```kotlin
package demo

import demo.EchoGrpcKt.EchoCoroutineStub
import org.vaxcer.core.Service
import org.vaxcer.grpc.grpcClient
import org.vaxcer.runVaxcer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking

class App

@Service
class EchoService : EchoGrpcKt.EchoCoroutineImplBase() {
    override suspend fun say(request: Message): Message = request

    override fun watch(request: Message): Flow<Message> = flow {
        repeat(2) { emit(request) }
    }
}

fun main() {
    val app = runVaxcer<App> {
        vaxels { grpcClient("echo", ::EchoCoroutineStub) }
    }
    val echo = app.container.get<EchoCoroutineStub>()
    val request = Message.newBuilder().setText("hello").build()
    runBlocking {
        println(echo.say(request).text)
        echo.watch(request).collect { println(it.text) }
    }
    app.awaitTermination()
}
```

Run `main`. The unary call prints `hello` once. The stream prints it twice. You can also inject `EchoCoroutineStub` into a constructor. To use only the client, omit the server settings and the service implementation.

Use a `suspend` function for a single response. Use `Flow<Message>` for a stream of requests, responses, or both. Cancelling the client coroutine or stopping collection cancels the RPC. The server coroutine receives cancellation. Release resources in `finally`.

The deadline starts with each call and covers the entire stream. A shorter deadline on the stub takes precedence. The container closes the channel at shutdown.

## Share the HTTP/2 port {#shared-port}

Replace the server settings in `profile.toml` with the following sections. Change the client target to the HTTP address, such as `127.0.0.1:8080`.

```toml
[vaxcer.server.http2]
enabled = true

[vaxcer.grpc]
enabled = true
share-port = true
```

The server selects gRPC for each native gRPC stream before it buffers HTTP bodies. Other streams use the HTTP pipeline. Shared streams use the [HTTP server's TLS settings](./server) and count toward its concurrency limit. Remove `plaintext = true` on the client when using TLS. The [configuration reference](../reference/configuration#grpc) lists the certificate settings for a dedicated listener.

## Authenticate calls {#authentication}

With [JWT authentication](./security) enabled, set a rule for each RPC, including health calls. Use `POST` and the exact path `/package.Service/Method`. This rule requires a verified bearer token for `Say`.

```toml
[[vaxcer.security.routes]]
method = "POST"
path = "/demo.Echo/Say"
access = "AUTHENTICATED"
```

Send the token in the `authorization` metadata field. Use `currentPrincipalOrNull()` in the service. Missing or invalid credentials return `UNAUTHENTICATED`. A verified caller without a matching rule or the required permissions gets `PERMISSION_DENIED`. HTTP filters do not run for RPCs. Register gRPC `ServerInterceptor` and `ClientInterceptor` Vaxels for custom behavior.

## Check the service {#operations}

- The server and each service report `NOT_SERVING` during startup. They report `SERVING` after all application workers have started.
- Use `grpc.health.v1.Health/Check` or `Watch` with an empty service name for the server or `demo.Echo` for the example service. The HTTP [health endpoint](./health) includes a `grpc` check.
- Enable [metrics](./metrics) to record `vaxcer_grpc_call_duration_seconds` by `side`, `method`, and `status`. Each call contributes one observation per side.
- Enable [tracing](./tracing) to propagate context through gRPC metadata and coroutine suspensions. The module uses the application's OpenTelemetry propagators or W3C Trace Context by default.
- At shutdown, the server reports `NOT_SERVING` and stops accepting calls. Active calls share the HTTP shutdown grace period. The server cancels calls that exceed it.
