---
description: Serve GraphQL queries, mutations, and subscriptions with suspend Vaxel methods
---

# GraphQL APIs

`vaxcer-web` serves GraphQL over HTTP and WebSocket at the same path. The `vaxcer` dependency includes `vaxcer-web`.

Add GraphQL Java and `kotlinx-coroutines-reactive` to the app’s `build.gradle.kts`. Apply the [KSP plugin](./ksp) to check resolver signatures and generate calls to Vaxels at build time.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0")
    implementation("com.graphql-java:graphql-java:26.2")
    runtimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-reactive:1.11.0")
    ksp("org.vaxcer:vaxcer-ksp:1.5.0")
}
```

Enable GraphQL in `profile.toml`. The default path is `/graphql`.

```toml
[vaxcer.graphql]
enabled = true
```

Save this GraphQL Schema Definition Language (SDL) file as `src/main/resources/graphql/schema.graphqls`.

```graphql
type Query {
  greeting(name: String!): String!
}

type Mutation {
  echo(message: String!): String!
}

type Subscription {
  count: Int!
}
```

Register a Vaxel with one annotated `suspend` member per root field. Use `GraphQlContext` to read coerced SDL arguments and the request. Set the annotation's `name` when the field name differs from the Kotlin method name.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.graphql.GraphQlContext
import org.vaxcer.graphql.GraphQlMutation
import org.vaxcer.graphql.GraphQlQuery
import org.vaxcer.graphql.GraphQlSubscription
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

@Component
class GreetingResolvers {
    @GraphQlQuery
    suspend fun greeting(context: GraphQlContext): String =
        "Hello, ${requireNotNull(context.argument<String>("name"))}!"

    @GraphQlMutation
    suspend fun echo(context: GraphQlContext): String =
        requireNotNull(context.argument<String>("message"))

    @GraphQlSubscription
    suspend fun count(): Flow<Int> = flowOf(1, 2, 3)
}
```

A resolver takes no parameters or one non-null `GraphQlContext`. A subscription resolver returns a non-null `Flow` of non-null events. The app checks the SDL and resolver bindings at startup. Use a `GraphQlWiringCustomizer` Vaxel to register custom scalars, type resolvers for interfaces and unions, or nested field fetchers.

## Send a query or mutation

After starting the application, send a query with `POST`.

```bash
curl http://localhost:8080/graphql \
  -H 'Content-Type: application/json' \
  -H 'Accept: application/graphql-response+json' \
  --data '{"query":"{ greeting(name: \"Ada\") }"}'
```

```json
{"data":{"greeting":"Hello, Ada!"}}
```

`GET` accepts a URL-encoded `query` and optional `operationName`, `variables`, and `extensions` parameters. Encode `variables` and `extensions` as JSON objects. Send mutations with `POST`. A mutation selected by `GET` returns 405 with `Allow: POST`. The default response type is `application/graphql-response+json`. When a legacy client requests `application/json`, the server uses it only for 2xx responses. GraphQL errors with a non-2xx status such as 422 use `application/graphql-response+json`. The [GraphQL over HTTP specification](https://http-spec.graphql.org/draft/) defines how these media types use status codes.

## Subscribe over WebSocket

Connect to `ws://localhost:8080/graphql` with the `graphql-transport-ws` subprotocol. Send `{"type":"connection_init"}` and wait for `connection_ack`. Then send this message.

```json
{"id":"count-1","type":"subscribe","payload":{"query":"subscription { count }"}}
```

Each value arrives in a `next` message. When the flow finishes, the server sends `complete`. Send `{"id":"count-1","type":"complete"}` to cancel collection before the flow finishes.

## Configure access and limits {#settings}

[Route access policies](./security) apply to `GET` and `POST` at the configured path. The `GET` rule also applies to WebSocket upgrades. Pass credentials in the upgrade request. Resolvers can read the request context and its request ID, including during a subscription. [HTTP metrics](./metrics) and [tracing](./tracing) observe HTTP requests and the WebSocket handshake. GraphQL resolver exceptions go through the configured `ErrorHandler`. GraphQL uses its status in the error's `extensions.status` and keeps unexpected exception messages on the server.

| `vaxcer.graphql` key | Default | Behavior |
| --- | --- | --- |
| `enabled` | `false` | Register the endpoint when set to `true`. |
| `path` | `"/graphql"` | Fixed path for HTTP and WebSocket. |
| `schema` | `"classpath:graphql/schema.graphqls"` | UTF-8 SDL resource on the classpath. |
| `max-depth` | `20` | Maximum nested field depth. |
| `max-complexity` | `500` | Maximum field count. Each fragment spread counts its fields. |
| `introspection` | `true` | Set to `false` in production to disable `__schema` and `__type`. |
| `connection-init-timeout-millis` | `5000` | Milliseconds to wait for `connection_init`. |
| `max-concurrent-operations` | `32` | Maximum active operations per WebSocket connection. |
