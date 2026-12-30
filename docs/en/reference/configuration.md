---
description: Server, static file, health, data, metrics, tracing, OpenAPI, and security configuration keys and defaults in vaxcer
---

# Configuration reference

All framework configuration keys start with `vaxcer.`.

## vaxcer.env {#env}

In a TOML file, each entry under `[vaxcer.env]` binds a property path to an environment variable. [Bind a named environment variable](../guide/configuration#env-bindings)

| Option | Default | Description |
|---|---|---|
| `name` | Required | Exact environment variable name |
| `literal` | `false` | Read the variable verbatim, including `${...}` |
| `ignore-blank` | `false` | Treat an empty or whitespace-only variable as absent |

## vaxcer.banner {#banner}

| Key | Default | Description |
|---|---|---|
| `vaxcer.banner.mode` | `console` | Print the [banner](../guide/startup#banner) to stdout (`console`), send it to SLF4J (`log`), or skip it (`off`) |
| `vaxcer.banner.location` | Auto | UTF-8 classpath resource. If omitted, use `banner.txt` when present or the built-in logo otherwise. |

## vaxcer.startup {#startup}

| Key | Default | Description |
|---|---|---|
| `vaxcer.startup.enabled` | `true` | Print [startup logs](../guide/startup), including the namespace migration warning |
| `vaxcer.startup.exclude` | `[]` | [Entry IDs](../guide/startup#entries) to omit, including custom entries |

## vaxcer.server {#server}

| Key | Default | Description |
|---|---|---|
| `vaxcer.server.host` | `0.0.0.0` | Bind address |
| `vaxcer.server.port` | `8080` | Set to `0` to select an available port |
| `vaxcer.server.io-threads` | `0` | Number of event loop threads. `0` uses twice the number of cores. [HTTP/3](../guide/server#http3) uses one event loop regardless of this setting |
| `vaxcer.server.transport` | `auto` | `auto`, `nio`, `epoll`, `kqueue`, or `io_uring`. In native images, `auto` selects `nio`. [Select a transport](../guide/server#transport) |
| `vaxcer.server.max-content-length` | `10MB` | Maximum buffered request body size. Larger bodies receive 413 |
| `vaxcer.server.max-streaming-content-length` | Unlimited | Maximum streaming request body size |
| `vaxcer.server.shutdown` | `graceful` | `graceful`: wait for in-flight requests before stopping. `immediate`: close connections at once |
| `vaxcer.server.shutdown-grace-period` | `10s` | Longest wait for in-flight requests in a `graceful` shutdown |
| `vaxcer.server.idle-timeout` | `60s` | Idle limit for HTTP/1.1 and HTTP/2 connections with no active requests. For HTTP/3, the server rounds positive values below 1 ms up to 1 ms before negotiating the QUIC idle timeout. `0s` disables the server limit |
| `vaxcer.server.request-read-timeout` | `30s` | Time limit for reading HTTP/1.1 request headers and any buffered body. `0s` turns it off. [When the read timer starts](../guide/server#request-read-timeout) |
| `vaxcer.server.request-timeout` | `0s` | Time limit for filters and the handler to return a response. The default error handler returns 503 on timeout. `0s` turns it off |
| `vaxcer.server.api-version.header` | None | Request header that carries the API version. [API versions](../guide/controllers#api-versioning) |
| `vaxcer.server.api-version.query-parameter` | None | Query parameter that carries the API version. The header takes precedence |
| `vaxcer.server.api-version.default-version` | None | Version for a request that names none. Requires `header` or `query-parameter` |
| `vaxcer.server.problem-details` | `false` | Sends default error responses in the RFC 9457 `application/problem+json` format. [Problem Details format](../guide/errors#problem-details) |
| `vaxcer.server.max-concurrent-requests` | Unlimited | Maximum active HTTP requests across the server. Positive integer. Excess requests receive 503 |
| `vaxcer.server.response-write-timeout` | `0s` | Maximum time without progress while a streaming response write is pending. `0s` turns it off |
| `vaxcer.server.body-read-timeout` | `30s` | Interval for detecting stalled streaming body reads. Detection takes up to two intervals, excluding pauses for backpressure. A timeout raises a 408 exception and closes the connection (HTTP/1.1) or stream (HTTP/2, HTTP/3). `0s` turns it off |
| `vaxcer.server.ssl.enabled` | `false` | Enable HTTPS |
| `vaxcer.server.ssl.certificate-chain` | None | Path to the PEM certificate chain |
| `vaxcer.server.ssl.private-key` | None | Path to the PKCS#8 PEM private key |
| `vaxcer.server.ssl.private-key-password` | None | Password of an encrypted private key |
| `vaxcer.server.ssl.key-store` | None | Path to a key store, used instead of PEM files |
| `vaxcer.server.ssl.key-store-password` | None | Key store password |
| `vaxcer.server.ssl.key-store-type` | `PKCS12` | `PKCS12` or `JKS` |
| `vaxcer.server.ssl.protocols` | `[TLSv1.3, TLSv1.2]` | Allowed TLS protocols |
| `vaxcer.server.http2.enabled` | `false` | Enable HTTP/2. ALPN with HTTPS, h2c without |
| `vaxcer.server.http2.max-concurrent-streams` | `100` | Streams that a client can open at the same time on one HTTP/2 connection |
| `vaxcer.server.http3.enabled` | `false` | Serve [HTTP/3](../guide/server#http3) over UDP on the HTTPS port number. Requires TLS 1.3 and the Netty HTTP/3 codec |
| `vaxcer.server.http3.max-concurrent-streams` | `100` | Concurrent request streams per QUIC connection. Positive integer |
| `vaxcer.server.compression.enabled` | `false` | Enable gzip and deflate response compression |
| `vaxcer.server.compression.min-response-size` | `1KB` | Smallest response to compress |
| `vaxcer.server.compression.mime-types` | Text, JSON, XML, SVG, and others | Media types to compress. Accepts whole types such as `text/*`. `text/event-stream` is not in the default list |
| `vaxcer.server.forwarded-headers.enabled` | `false` | Use `X-Forwarded-*` headers from trusted proxies for the client address, scheme, and host |
| `vaxcer.server.forwarded-headers.trusted-proxies` | Loopback, private, and link-local ranges | Proxy addresses or CIDR ranges whose headers are trusted |
| `vaxcer.server.forwarded-headers.use-forwarded` | `false` | Read the `Forwarded` (RFC 7239) header instead of `X-Forwarded-*` |
| `vaxcer.server.access-log.enabled` | `false` | Write one line per request to the `org.vaxcer.access` logger |
| `vaxcer.server.websocket.max-frame-size` | `64KB` | Largest WebSocket frame |
| `vaxcer.server.websocket.max-message-size` | `1MB` | Largest WebSocket message after its fragments are joined |
| `vaxcer.server.websocket.compression` | `false` | Accept the permessage-deflate extension (RFC 7692) when the client offers it |
| `vaxcer.server.multipart.max-file-size` | `10MB` | Largest uploaded file. A larger one returns 413. [Upload limits and temporary files](../guide/forms-and-uploads#file-limits) |
| `vaxcer.server.multipart.max-request-size` | `10MB` | Largest form body. A larger one returns 413 |
| `vaxcer.server.multipart.file-size-threshold` | `256KB` | Largest file kept in memory during a streaming upload. A smaller file can go to disk if keeping it would exceed the request's memory limit |
| `vaxcer.server.multipart.location` | None | Directory for temporary files. Defaults to `java.io.tmpdir` |
| `vaxcer.server.cors.enabled` | `false` | Enable the CORS filter |
| `vaxcer.server.cors.allowed-origins` | `[*]` | Allowed origins. List each origin explicitly when `allow-credentials` is `true` |
| `vaxcer.server.cors.allowed-methods` | `[GET, HEAD, POST]` | HTTP methods allowed in CORS preflight requests |
| `vaxcer.server.cors.allowed-headers` | `[*]` | Request headers allowed in a preflight request |
| `vaxcer.server.cors.exposed-headers` | `[]` | Additional response headers that browser scripts can read |
| `vaxcer.server.cors.allow-credentials` | `false` | Allow cross-origin requests with credentials |
| `vaxcer.server.cors.max-age` | `30m` | Time browsers can cache a preflight result |

For the behavior of each setting, see [Running the server](../guide/server) and [WebSocket](../guide/websocket). The default `trusted-proxies` are `127.0.0.0/8`, `::1/128`, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16`, `fc00::/7`, and `fe80::/10`.

## vaxcer.static {#static}

| Key | Default | Description |
|---|---|---|
| `vaxcer.static.enabled` | `true` | Serve [static files](../guide/static-files) |
| `vaxcer.static.locations` | `[classpath:static]` | Locations that start with `classpath:` or `file:`, checked in order |
| `vaxcer.static.path` | `/` | URL path where static files start |
| `vaxcer.static.cache-control` | None | `Cache-Control` value for static responses |
| `vaxcer.static.precompressed` | `false` | Serve a `.br` or `.gz` file from the same location when the client accepts it |

## vaxcer.health {#health}

| Key | Default | Description |
|---|---|---|
| `vaxcer.health.enabled` | `true` | Register the [health endpoints](../guide/health) |
| `vaxcer.health.path` | `/health` | Base path. `/live` and `/ready` go below it |
| `vaxcer.health.readiness-include` | All checks | List of `HealthIndicator` names to run for `/health/ready`. An empty list selects all checks. |
| `vaxcer.health.timeout` | `5s` | Time limit for one check. A slower check reports `DOWN` |

## vaxcer

| Key | Default | Description |
|---|---|---|
| `vaxcer.profiles.active` | None | Active profile names as an array or a comma-separated string |
| `vaxcer.blocking.threads` | `64` | Worker pool size for `@Blocking` and `blocking { }` |
| `vaxcer.blocking.max-pending` | Unlimited | Maximum tasks waiting for a worker. `0` rejects new work immediately when all workers are busy |
| `vaxcer.blocking.queue-timeout` | Unlimited | Maximum time to wait for a blocking worker. Positive duration |
| `vaxcer.blocking.detection` | `true` | Enable event loop blocking detection |
| `vaxcer.blocking.warn-threshold` | `200ms` | Log a warning when a coroutine runs on an event loop without suspending for this long |
| `vaxcer.di.mode` | `auto` | `auto` uses KSP definitions when available. `generated` requires generated definitions. `reflection` uses reflection |
| `vaxcer.events.after-commit.shutdown-timeout` | `10s` | Longest wait at shutdown for running [after-commit listeners](../guide/di#after-commit). The remaining listeners are then cancelled. `0s` does not wait. Negative values are rejected |

## Local shell and diagnostic commands {#local-shell}

| Key | Default | Description |
|---|---|---|
| `vaxcer.shell.enabled` | Inherits `vaxcer.devtools.enabled`. Defaults to `false` if both are omitted. | Starts the [embedded shell](../guide/shell) when you launch an app that includes `vaxcer-shell` with `runVaxcer` in an interactive terminal. Set it to `false` to keep the shell off even when diagnostic commands are enabled. |
| `vaxcer.devtools.enabled` | `false` | Registers the [diagnostic commands](../guide/devtools) from `vaxcer-shell`. |

## vaxcer.http.client {#http-client}

| Key | Default | Description |
|---|---|---|
| `vaxcer.http.client.connect-timeout` | `5s` | Maximum time to establish a new connection |
| `vaxcer.http.client.read-timeout` | `30s` | Timeout starting when the request is sent. On JDK 25 it ends when the headers arrive. On JDK 26 or later it covers the entire response body |
| `vaxcer.http.client.propagate-request-id` | `true` | Forward `X-Request-Id` during request handling |
| `vaxcer.http.client.follow-redirects` | `true` | Follow redirects according to the JDK's `NORMAL` policy |
| `vaxcer.http.client.max-response-size` | `10MB` | Must be positive. For buffered responses, the client throws `WebClientRequestException` if the declared or actual body size exceeds the limit. For responses to `HEAD` and for 304 responses, only received bytes count. For 2xx streams, the limit applies to each [NDJSON](../guide/http-client#ndjson) line or [SSE](../guide/http-client#sse) event, excluding line endings |
| `vaxcer.http.client.retry.enabled` | `false` | Retry requests of the default client. [Retries](../guide/http-client#retry) |
| `vaxcer.http.client.retry.max-attempts` | `3` | Maximum number of attempts, including the first one |
| `vaxcer.http.client.retry.initial-backoff` | `100ms` | Wait before the second attempt |
| `vaxcer.http.client.retry.max-backoff` | `2s` | Upper limit of the wait. If `Retry-After` is longer, the client does not retry |
| `vaxcer.http.client.retry.multiplier` | `2.0` | Factor applied to the wait after each attempt. At least 1.0 |
| `vaxcer.http.client.retry.statuses` | `[502, 503, 504]` | Response statuses to retry |
| `vaxcer.http.client.retry.methods` | `["GET", "HEAD", "OPTIONS", "PUT", "DELETE"]` | Request methods to retry |
| `vaxcer.http.client.circuit-breaker.enabled` | `false` | Use a circuit breaker in the default client. [Circuit breaker](../guide/http-client#circuit-breaker) |
| `vaxcer.http.client.circuit-breaker.failure-threshold` | `5` | Consecutive failures that open the circuit |
| `vaxcer.http.client.circuit-breaker.open-duration` | `30s` | Time from opening the circuit to the trial request |
| `vaxcer.http.client.circuit-breaker.failure-statuses` | `[500, 502, 503, 504]` | Response statuses that count as failures |

## vaxcer.mail {#mail}

Set `vaxcer.mail.host` to register the default `MailSender`. The default sender requires a Jakarta Mail provider such as Angus Mail. For dependencies and SMTP settings, see [Send email](../guide/mail).

## vaxcer.data {#data}

Set connection details only for modules your application uses. Use these names when supplying connection details through environment variables.

| Connection | Environment variable |
|---|---|
| SQL database | `VAXCER_DATA_DATASOURCE_URL` |
| Redis | `VAXCER_DATA_REDIS_URL` |
| Kafka brokers | `VAXCER_DATA_KAFKA_BOOTSTRAPSERVERS` |

### vaxcer.data.datasource (vaxcer-data) {#data-datasource}

| Key | Default | Description |
|---|---|---|
| `vaxcer.data.datasource.url` | None | Connection URL starting with `r2dbc:postgresql://`, `r2dbc:mysql://`, `r2dbc:mariadb://`, `r2dbc:h2:mem:///`, `r2dbc:h2:file:///`, `r2dbc:sqlserver://`, or `r2dbc:oracle://`. For PostgreSQL, MySQL, and MariaDB, the `jdbc:` prefix is also accepted. Omitting the URL disables the SQL module |
| `vaxcer.data.datasource.username` | None | Database username |
| `vaxcer.data.datasource.password` | None | Database password |
| `vaxcer.data.datasource.fail-fast` | `true` | Check the database connection at startup and stop startup if the check fails |
| `vaxcer.data.datasource.pool.initial-size` | `2` | Initial number of connections in the pool |
| `vaxcer.data.datasource.pool.max-size` | `10` | Maximum number of open connections in the pool |
| `vaxcer.data.datasource.pool.max-idle-time` | `30m` | Maximum time to retain an idle connection |
| `vaxcer.data.datasource.pool.max-acquire-time` | `5s` | Maximum time to wait for a pooled connection |
| `vaxcer.data.datasource.pool.validation-query` | None | SQL used to validate connections. If empty, use the driver's validation |

### vaxcer.data.flyway (vaxcer-data-flyway) {#data-flyway}

| Key | Default | Description |
|---|---|---|
| `vaxcer.data.flyway.enabled` | `false` | Run pending migrations during `runVaxcer` startup |
| `vaxcer.data.flyway.jdbc-url` | Derived from the datasource URL | For H2 `mem` and `file` URLs, vaxcer also copies `options` into the JDBC URL. An in-memory database requires `DB_CLOSE_DELAY=-1` for automatic conversion. For other query options, TLS, or failover, set the URL using the JDBC driver's syntax. |
| `vaxcer.data.flyway.username`, `vaxcer.data.flyway.password` | Resolved datasource credentials | Override each value independently to use a migration account. Keep credentials in these settings when specifying a JDBC URL. |
| `vaxcer.data.flyway.default-schema` | Driver default | Default schema for migrations and Flyway's schema history table |
| `vaxcer.data.flyway.locations` | `["classpath:db/migration"]` | Locations to scan for migration files |

When vaxcer derives the JDBC URL, it uses the database name resolved by R2DBC. For example, `r2dbc:postgresql://db/orders+archive` selects the database named `orders+archive`. If a PostgreSQL URL omits the database name, Flyway uses the datasource username as the database name, even when you configure a separate migration account. For MariaDB, specify the JDBC target explicitly if the database name contains `?`.

[Install Flyway and add a migration](../guide/data/flyway)

### vaxcer.data.mongodb (vaxcer-data-mongodb) {#data-mongodb}

Set `connection-string` to enable the MongoDB module. Set `database` to the database name. For pool options and an example, see [MongoDB connection settings](../guide/data/mongodb#configure-the-connection).

### vaxcer.data.redis (vaxcer-data-redis) {#data-redis-vaxcer-data-redis}

| Key | Default | Description |
|---|---|---|
| `vaxcer.data.redis.url` | None | Connection URL, for example `redis://host:6379/0`. Use `rediss://` for TLS or `redis://:password@host` for password authentication. Omitting the URL disables the Redis module |
| `vaxcer.data.redis.timeout` | `5s` | Command timeout |
| `vaxcer.data.redis.client-name` | None | Client name to set with `CLIENT SETNAME` |
| `vaxcer.data.redis.fail-fast` | `true` | Check the connection at startup. With `false`, connect on first use and retry on the next call after failure |

### vaxcer.data.kafka (vaxcer-data-kafka) {#data-kafka-vaxcer-data-kafka}

| Key | Default | Description |
|---|---|---|
| `vaxcer.data.kafka.bootstrap-servers` | None | Enable Kafka and set the default broker addresses. Accepts a list or a comma-separated string |
| `vaxcer.data.kafka.shutdown-timeout` | `10s` | Time to wait for an active handler during shutdown before requesting cancellation and waiting for cleanup |
| `vaxcer.data.kafka.retry-backoff` | `1s` | Delay before retrying a failed handler on the same partition. Must be finite and nonnegative |
| `vaxcer.data.kafka.client-properties` | Empty map | Shared Kafka properties. Use Kafka's own keys, as in `"security.protocol" = "SSL"` |
| `vaxcer.data.kafka.producer-properties` | Empty map | Producer properties, including `compression.type`, `linger.ms`, and `acks`. These override shared values for the same keys |
| `vaxcer.data.kafka.consumer-properties` | Empty map | Consumer properties, including `fetch.min.bytes`. Ordinary subscriptions can also set `isolation.level` and `auto.offset.reset`. These override shared values for the same keys |

For producer acknowledgments and offset handling in managed subscriptions, see [Messaging with Kafka](../guide/messaging).

## vaxcer.messaging.rabbitmq (vaxcer-data-rabbitmq) {#messaging-rabbitmq}

For connection, topology, publisher confirm, and subscription retry settings, see the [RabbitMQ guide](../guide/rabbitmq#configuration).

## vaxcer.grpc (vaxcer-grpc) {#grpc}

See [Register a service and client](../guide/grpc). Clients can run with the server disabled.

| Key | Default | Behavior |
|---|---|---|
| `vaxcer.grpc.enabled` | `false` | Start the gRPC server in web mode. |
| `vaxcer.grpc.host` | `127.0.0.1` | Address for the dedicated listener. |
| `vaxcer.grpc.port` | `9090` | Dedicated port. Use `0` to let the OS select an available port. |
| `vaxcer.grpc.share-port` | `false` | Use the HTTP listener's address, port, and TLS settings. Requires `vaxcer.server.http2.enabled`. |
| `vaxcer.grpc.certificate-chain` | None | PEM certificate chain file. Set it with the private key to enable TLS on a dedicated port. |
| `vaxcer.grpc.private-key` | None | PEM private key file for the dedicated listener. Omit both files when sharing the HTTP port. |
| `vaxcer.grpc.client.<name>.target` | Required | Target address for a client registered with `grpcClient`, such as `example.org:443`. |
| `vaxcer.grpc.client.<name>.plaintext` | `false` | Connect without TLS when true. |
| `vaxcer.grpc.client.<name>.deadline` | `10s` | Maximum duration per call. Must be finite and positive. |

## vaxcer.metrics (vaxcer-metrics) {#metrics-vaxcer-metrics}

| Key | Default | Description |
|---|---|---|
| `vaxcer.metrics.enabled` | `false` | Register the Prometheus scrape endpoint and collect HTTP, blocking worker, database pool, and messaging metrics. [Metric names](../guide/metrics) |
| `vaxcer.metrics.path` | `/metrics` | Fixed GET path for the scraper |
| `vaxcer.metrics.jvm` | `true` | Collect JVM memory, garbage collection, and thread metrics |
| `vaxcer.metrics.event-loop-lag-interval` | `1s` | Delay between lag samples on each I/O event loop when metrics are enabled. `0s` disables sampling |

## vaxcer.tracing (vaxcer-tracing) {#tracing-vaxcer-tracing}

| Key | Default | Description |
|---|---|---|
| `vaxcer.tracing.enabled` | `false` | Record [OpenTelemetry spans](../guide/tracing) for server requests and HTTP client calls |

## vaxcer.graphql {#graphql}

GraphQL is disabled by default. Add GraphQL Java and `kotlinx-coroutines-reactive` and set `vaxcer.graphql.enabled` to `true`. For dependencies, the endpoint path, and execution limits, see [GraphQL APIs](../guide/graphql).

## vaxcer.openapi {#openapi}

When you set `source`, the JSON file supplies the document content. In this mode, `title` sets only the browser tab title for Swagger UI.

| Key | Default | Description |
|---|---|---|
| `vaxcer.openapi.enabled` | `false` | Register the [OpenAPI document](../guide/openapi) path |
| `vaxcer.openapi.path` | `/openapi.json` | Document path |
| `vaxcer.openapi.exclude-paths` | `[]` | Paths to omit from a generated document. Use the registered pattern, such as `/orders/{id}`, to omit all its HTTP methods. Has no effect on a file served with `source`. |
| `vaxcer.openapi.source` | None | Classpath JSON document, such as `classpath:/contracts/orders.json`. Vaxcer serves the file as supplied. Omit to generate and customize the document at startup. |
| `vaxcer.openapi.spec-version` | `3.1.0` | The `openapi` field in a generated document. Accepts `"3.1.0"`, `"3.2.0"`, or `"3.2.1"`. Any other value stops startup when generating from routes. Vaxcer skips this setting when `source` supplies the document. |
| `vaxcer.openapi.title` | `API` | `info.title` in a generated document and the browser tab title for Swagger UI |
| `vaxcer.openapi.version` | `1.0.0` | Application API version in `info.version` |
| `vaxcer.openapi.description` | None | `info.description` |
| `vaxcer.openapi.servers` | `[]` | URLs for `servers` |
| `vaxcer.openapi.ui` | `false` | Register the Swagger UI page |
| `vaxcer.openapi.ui-path` | `/swagger-ui` | Swagger UI path |
| `vaxcer.openapi.bearer-auth` | Value of `vaxcer.security.enabled` | Declare a JWT bearer scheme and require it on every operation, except routes with a `PUBLIC` rule or `@AccessPolicy(AccessMode.PUBLIC)` |

## vaxcer.security (vaxcer-security) {#security-vaxcer-security}

| Key | Default | Description |
|---|---|---|
| `vaxcer.security.enabled` | `false` | Apply access policies to routes |
| `vaxcer.security.issuer` | Required | Trusted JWT issuer |
| `vaxcer.security.audience` | Required | Audience value identifying this API |
| `vaxcer.security.jwks-uri` | Required | HTTPS endpoint for public signing keys |
| `vaxcer.security.roles-claim` | `roles` | Claim containing the list of roles |
| `vaxcer.security.algorithms` | `["RS256"]` | Accepted JWS signature algorithms. RSA: `RS256`, `RS384`, `RS512`, `PS256`, `PS384`, `PS512`. EC: `ES256`, `ES384`, `ES512` |
| `vaxcer.security.routes` | Empty list | Access policies by registered method and path pattern. A rule takes precedence over the `@AccessPolicy` of the same route. vaxcer denies access to handlers with neither a rule nor an annotation |

For a policy example, see [Authentication and authorization](../guide/security).

## vaxcer.session (vaxcer-security) {#session-vaxcer-security}

| Key | Default | Description |
|---|---|---|
| `vaxcer.session.enabled` | `false` | Use server-side HTTP sessions |
| `vaxcer.session.idle-timeout` | `30m` | A session expires when no request uses it for this time |
| `vaxcer.session.absolute-timeout` | `8h` | A session expires this long after it was created, even when requests keep using it |
| `vaxcer.session.cookie-name` | `VAXCER_SESSION` | Name of the session cookie |
| `vaxcer.session.secure` | `true` | Send the session cookie only over HTTPS |
| `vaxcer.session.http-only` | `true` | Prevent page scripts from reading the session cookie |
| `vaxcer.session.same-site` | `LAX` | `STRICT`, `LAX`, or `NONE`. `NONE` requires `secure = true` |
| `vaxcer.session.path` | `/` | Path of the session cookie |
| `vaxcer.session.domain` | None | Domain of the session cookie. Without a value, only the host that set the cookie gets it |

For a usage example, see [HTTP sessions](../guide/security#sessions).

## vaxcer.csrf (vaxcer-security) {#csrf-vaxcer-security}

| Key | Default | Description |
|---|---|---|
| `vaxcer.csrf.enabled` | `false` | Require a CSRF token on requests that change state |
| `vaxcer.csrf.token-store` | `SESSION` | `SESSION` keeps the token in the session and requires `vaxcer.session.enabled = true`. `COOKIE` sends the token in a cookie |
| `vaxcer.csrf.header-name` | `X-CSRF-Token` | Request header that carries the token |
| `vaxcer.csrf.form-field` | `_csrf` | Form field that carries the token when the header is absent |
| `vaxcer.csrf.cookie-name` | `XSRF-TOKEN` | Cookie name for `COOKIE` |
| `vaxcer.csrf.secure` | `true` | Send the `COOKIE` cookie only over HTTPS |
| `vaxcer.csrf.same-site` | `LAX` | `SameSite` value of the `COOKIE` cookie |
| `vaxcer.csrf.check-origin` | `true` | Reject requests whose `Sec-Fetch-Site` or `Origin` header shows another origin |
| `vaxcer.csrf.trusted-origins` | Empty list | Origins that pass the origin check, for example `https://admin.example.com` |
| `vaxcer.csrf.ignored-paths` | Empty list | Paths that the filter does not check. `*` matches one segment, and a trailing `**` matches the rest of the path |

For a usage example, see [CSRF protection](../guide/security#csrf).

## vaxcer.form-login (vaxcer-security) {#form-login-vaxcer-security}

| Key | Default | Description |
|---|---|---|
| `vaxcer.form-login.enabled` | `false` | Sign users in with a user name and a password. Requires `vaxcer.session.enabled = true` and `vaxcer.csrf.enabled = true`. Cannot be combined with `vaxcer.security.enabled` |
| `vaxcer.form-login.login-page` | `/login` | Path of the application's login page |
| `vaxcer.form-login.processing-path` | `/login` | `POST` path that checks the user name and password |
| `vaxcer.form-login.logout-path` | `/logout` | `POST` path that signs the user out |
| `vaxcer.form-login.default-target` | `/` | Path to open after sign-in if the user did not open a protected page first |
| `vaxcer.form-login.routes` | Empty list | Access policies by registered method and path pattern. Same format as `vaxcer.security.routes` |

[Form login](../guide/security#form-login)
