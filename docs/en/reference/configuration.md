---
description: Defaults and allowed values of every configuration key that vaxcer reads
---

# Configuration reference

Look up the default and the allowed values of each configuration key that vaxcer reads. All keys start with `vaxcer.`. For file locations and precedence, see [Configuration](../guide/configuration).

In a key name, `[]` stands for one entry of a list. In TOML, add one table per entry, such as `[[vaxcer.security.routes]]`. A key whose default is "Required" must be set when you use that feature or entry.

## vaxcer.env {#env}

Under `vaxcer.env`, write a configuration key and the environment variable that supplies its value. For usage, see [Bind a named environment variable](../guide/configuration#env-bindings).

| Option | Default | Description |
|---|---|---|
| `name` | Required | Exact environment variable name |
| `literal` | `false` | Read the value as is, without replacing `${...}` |
| `ignore-blank` | `false` | Treat an empty or whitespace-only variable as absent |

## vaxcer.banner {#banner}

| Key | Default | Description |
|---|---|---|
| `vaxcer.banner.mode` | `console` | Print the [banner](../guide/startup#banner) to stdout (`console`), send it to SLF4J (`log`), or skip it (`off`) |
| `vaxcer.banner.location` | Auto | UTF-8 classpath resource. If omitted, use `banner.txt` when present or the built-in logo otherwise |

## vaxcer.startup {#startup}

| Key | Default | Description |
|---|---|---|
| `vaxcer.startup.enabled` | `true` | Print [startup logs](../guide/startup) |
| `vaxcer.startup.exclude` | `[]` | [Entry IDs](../guide/startup#entries) to omit, including custom entries |

## vaxcer.server {#server}

| Key | Default | Description |
|---|---|---|
| `vaxcer.server.host` | `0.0.0.0` | Bind address |
| `vaxcer.server.port` | `8080` | `0` selects an available port |
| `vaxcer.server.io-threads` | `0` | Number of event loop threads. `0` uses twice the number of cores. [HTTP/3](../guide/server#http3) uses one event loop regardless of this setting |
| `vaxcer.server.transport` | `auto` | `auto`, `nio`, `epoll`, `kqueue`, or `io_uring`. In native images, `auto` selects `nio`. [Select a transport](../guide/server#transport) |
| `vaxcer.server.max-content-length` | `10MB` | Maximum buffered request body size. Larger bodies receive 413 |
| `vaxcer.server.max-streaming-content-length` | Unlimited | Maximum streaming request body size. Larger bodies receive 413 |
| `vaxcer.server.shutdown` | `graceful` | `graceful`: wait for in-flight requests before stopping. `immediate`: stop without waiting for in-flight requests |
| `vaxcer.server.shutdown-grace-period` | `10s` | Longest wait for in-flight requests in a `graceful` shutdown |
| `vaxcer.server.idle-timeout` | `60s` | Idle limit for HTTP/1.1 and HTTP/2 connections with no active requests. For HTTP/3, the server rounds positive values below 1 ms up to 1 ms before negotiating the QUIC idle timeout. `0s` disables the server limit |
| `vaxcer.server.request-read-timeout` | `30s` | Time limit for reading HTTP/1.1 request headers and any buffered body. On expiry, the server closes the connection without an HTTP response. `0s` turns it off. [What each timeout does](../guide/server#request-read-timeout) |
| `vaxcer.server.request-timeout` | `0s` | Time limit for filters and the handler to return a response. Exceeding it returns 503. `0s` turns it off |
| `vaxcer.server.api-version.header` | None | Request header that carries the API version. [API versions](../guide/controllers#api-versioning) |
| `vaxcer.server.api-version.query-parameter` | None | Query parameter that carries the API version. The header takes precedence |
| `vaxcer.server.api-version.default-version` | None | Version for a request that names none. Requires `header` or `query-parameter` |
| `vaxcer.server.problem-details` | `false` | Sends default error responses in the RFC 9457 `application/problem+json` format. [Problem Details format](../guide/errors#problem-details) |
| `vaxcer.server.max-concurrent-requests` | Unlimited | Maximum active HTTP requests across the server. Positive integer. Excess requests receive 503 |
| `vaxcer.server.response-write-timeout` | `0s` | Maximum time without progress while a streaming response write is pending. `0s` turns it off |
| `vaxcer.server.body-read-timeout` | `30s` | Interval for detecting stalled streaming body reads. Detection takes up to two intervals, excluding pauses for backpressure. On a timeout, the code that reads the body gets a 408 exception, and the server closes the connection (HTTP/1.1) or stream (HTTP/2, HTTP/3). The client does not receive a 408 response. `0s` turns it off |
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
| `vaxcer.server.compression.enabled` | `false` | Enable gzip and deflate response compression. Complete responses can also use [zstd](../guide/server#zstd) |
| `vaxcer.server.compression.min-response-size` | `1KB` | Smallest response to compress. Does not apply to streaming responses |
| `vaxcer.server.compression.mime-types` | [List below](#server-defaults) | Media types to compress. Accepts whole types such as `text/*`. `text/event-stream` is not in the default list |
| `vaxcer.server.forwarded-headers.enabled` | `false` | Use `X-Forwarded-*` headers from trusted proxies for the client address, scheme, and host |
| `vaxcer.server.forwarded-headers.trusted-proxies` | [List below](#server-defaults) | Proxy addresses or CIDR ranges whose headers are trusted |
| `vaxcer.server.forwarded-headers.use-forwarded` | `false` | Read the `Forwarded` (RFC 7239) header instead of `X-Forwarded-*` |
| `vaxcer.server.access-log.enabled` | `false` | Write one line per request to the `org.vaxcer.access` logger. For requests that are not logged, see [Access log](../guide/server#access-log) |
| `vaxcer.server.websocket.max-frame-size` | `64KB` | Largest WebSocket frame |
| `vaxcer.server.websocket.max-message-size` | `1MB` | Largest WebSocket message after its fragments are joined. Must be at least `max-frame-size` |
| `vaxcer.server.websocket.compression` | `false` | Accept the permessage-deflate extension (RFC 7692) when the client offers it |
| `vaxcer.server.multipart.max-file-size` | `10MB` | Largest uploaded file. A larger one returns 413. [Upload limits and temporary files](../guide/forms-and-uploads#file-limits) |
| `vaxcer.server.multipart.max-request-size` | `10MB` | Largest form body. A larger one returns 413 |
| `vaxcer.server.multipart.file-size-threshold` | `256KB` | Largest file kept in memory during a streaming upload. A smaller file can go to disk if keeping it would exceed the request's memory limit |
| `vaxcer.server.multipart.location` | None | Directory for temporary files. Defaults to `java.io.tmpdir` |
| `vaxcer.server.cors.enabled` | `false` | Enable the CORS filter |
| `vaxcer.server.cors.allowed-origins` | `[*]` | Allowed origins. When `allow-credentials` is `true`, `*` is rejected and each origin must be listed |
| `vaxcer.server.cors.allowed-methods` | `[GET, HEAD, POST]` | HTTP methods allowed in CORS preflight requests |
| `vaxcer.server.cors.allowed-headers` | `[*]` | Request headers allowed in a preflight request |
| `vaxcer.server.cors.exposed-headers` | `[]` | Additional response headers that browser scripts can read |
| `vaxcer.server.cors.allow-credentials` | `false` | Allow cross-origin requests with credentials |
| `vaxcer.server.cors.max-age` | `30m` | Time browsers can cache a preflight result |

For the behavior of each setting, see [Running the server](../guide/server) and [WebSocket](../guide/websocket).

### Defaults that are lists {#server-defaults}

| Key | Default |
|---|---|
| `compression.mime-types` | `text/html`, `text/plain`, `text/css`, `text/csv`, `text/xml`, `text/javascript`, `application/json`, `application/x-ndjson`, `application/problem+json`, `application/javascript`, `application/xml`, `application/yaml`, `image/svg+xml` |
| `forwarded-headers.trusted-proxies` | `127.0.0.0/8`, `::1/128`, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16`, `fc00::/7`, `fe80::/10` |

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
| `vaxcer.health.readiness-include` | All checks | List of `HealthIndicator` names to run for `/health/ready`. An empty list selects all checks |
| `vaxcer.health.timeout` | `5s` | Time limit for one check. A slower check reports `DOWN` |

## Profiles, blocking work, DI, and events {#vaxcer}

| Key | Default | Description |
|---|---|---|
| `vaxcer.profiles.active` | None | Active profile names as an array or a comma-separated string. Not read from profile files |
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
| `vaxcer.shell.enabled` | Value of `vaxcer.devtools.enabled`, or `false` if both are omitted | Start the [embedded shell](../guide/shell) when you launch an app that includes `vaxcer-shell` with `runVaxcer` in an interactive terminal. Set it to `false` to keep the shell off even when diagnostic commands are enabled |
| `vaxcer.devtools.enabled` | `false` | Register the [diagnostic commands](../guide/devtools) from `vaxcer-shell` |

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

| Key | Default | Description |
|---|---|---|
| `vaxcer.mail.host` | None | SMTP host name. Setting it registers the default `MailSender` |
| `vaxcer.mail.port` | `587` for `STARTTLS`, `465` for `IMPLICIT_TLS` | SMTP port, from `1` to `65535` |
| `vaxcer.mail.username` | None | SMTP user name. Set it together with `password` |
| `vaxcer.mail.password` | None | SMTP password. Set it together with `username` |
| `vaxcer.mail.tls-mode` | `STARTTLS` | `STARTTLS`: switch to TLS before authentication. `IMPLICIT_TLS`: connect with TLS from the start |
| `vaxcer.mail.connect-timeout` | `5s` | Time limit for the socket connection, from `1ms` to `2147483647ms` |
| `vaxcer.mail.read-timeout` | `30s` | Time limit for one socket read or write, from `1ms` to `2147483647ms` |

The default sender requires a Jakarta Mail provider such as Angus Mail. For the dependency, see [Send email](../guide/mail).

## vaxcer.data {#data}

Set connection details only for the modules that you use. To supply them through environment variables, use these names.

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
| `vaxcer.data.datasource.commit-timeout` | None | Maximum time `DatabaseClient` waits for a commit response. Must be positive and finite. If omitted, the wait has no limit. [Handle a timeout](./data-access#commit-timeout) |
| `vaxcer.data.datasource.pool.initial-size` | `2` | Initial number of connections in the pool |
| `vaxcer.data.datasource.pool.max-size` | `10` | Maximum number of open connections in the pool |
| `vaxcer.data.datasource.pool.max-idle-time` | `30m` | Maximum time to retain an idle connection |
| `vaxcer.data.datasource.pool.max-acquire-time` | `5s` | Maximum time to wait for a pooled connection |
| `vaxcer.data.datasource.pool.validation-query` | None | SQL used to validate connections. If empty, use the driver's validation |

### vaxcer.data.flyway (vaxcer-data-flyway) {#data-flyway}

| Key | Default | Description |
|---|---|---|
| `vaxcer.data.flyway.enabled` | `false` | Run pending migrations during `runVaxcer` startup |
| `vaxcer.data.flyway.jdbc-url` | Derived from the datasource URL | For H2 `mem` and `file` URLs, vaxcer also copies `options` into the JDBC URL. An in-memory database requires `DB_CLOSE_DELAY=-1` for automatic conversion. For other query options, TLS, or failover, set the URL using the JDBC driver's syntax |
| `vaxcer.data.flyway.username`, `vaxcer.data.flyway.password` | Datasource credentials | Account for migrations. You can override either value alone. When you set `jdbc-url`, keep the credentials in these keys instead of the URL |
| `vaxcer.data.flyway.default-schema` | Driver default | Default schema for migrations and Flyway's schema history table |
| `vaxcer.data.flyway.locations` | `["classpath:db/migration"]` | Locations to scan for migration files |

When vaxcer derives the JDBC URL, it uses the database name that R2DBC resolves. For example, `r2dbc:postgresql://db/orders+archive` selects the database named `orders+archive`. If a PostgreSQL URL omits the database name, Flyway uses the datasource username as the database name, even when you configure a separate migration account. For MariaDB, specify the JDBC target explicitly if the database name contains `?`.

For the dependencies and migration files, see [Install Flyway and add a migration](../guide/data/flyway).

### vaxcer.data.mongodb (vaxcer-data-mongodb) {#data-mongodb}

| Key | Default | Description |
|---|---|---|
| `vaxcer.data.mongodb.connection-string` | None | `mongodb://` or `mongodb+srv://` connection string. Omitting it disables the MongoDB module |
| `vaxcer.data.mongodb.database` | Required | Name of the `MongoDatabase` to inject |
| `vaxcer.data.mongodb.pool.min-size` | Connection string or driver value | Minimum connections to keep in the pool of each server |
| `vaxcer.data.mongodb.pool.max-size` | Connection string or driver value | Maximum connections in the pool of each server. For no limit, set this key and `min-size` to `0` |
| `vaxcer.data.mongodb.pool.max-idle-time` | Connection string or driver value | Maximum time to retain an idle connection. `0ms` means no limit |
| `vaxcer.data.mongodb.pool.max-life-time` | Connection string or driver value | Maximum time to retain a connection. `0ms` means no limit |
| `vaxcer.data.mongodb.pool.max-wait-time` | Connection string or driver value | Maximum time to wait for a pooled connection. A negative value means no limit |

For driver defaults and an example, see [MongoDB](../guide/data/mongodb).

### vaxcer.data.redis (vaxcer-data-redis) {#data-redis-vaxcer-data-redis}

| Key | Default | Description |
|---|---|---|
| `vaxcer.data.redis.url` | None | Connection URL, for example `redis://host:6379/0`. Use `rediss://` for TLS or `redis://:password@host` for password authentication. Omitting the URL disables the Redis module |
| `vaxcer.data.redis.timeout` | `5s` | Time limit for one command |
| `vaxcer.data.redis.client-name` | None | Client name to set with `CLIENT SETNAME` |
| `vaxcer.data.redis.fail-fast` | `true` | Check the connection at startup and stop startup if the check fails. With `false`, connect on first use and retry on the next call after a failure |

### vaxcer.data.kafka (vaxcer-data-kafka) {#data-kafka-vaxcer-data-kafka}

| Key | Default | Description |
|---|---|---|
| `vaxcer.data.kafka.bootstrap-servers` | None | Default broker addresses as an array or a comma-separated string. Omitting them disables the Kafka module |
| `vaxcer.data.kafka.shutdown-timeout` | `10s` | Time to wait at shutdown for a running handler. After that, vaxcer requests cancellation and waits for cleanup. Must be finite and positive |
| `vaxcer.data.kafka.retry-backoff` | `1s` | Delay before retrying a failed handler on the same partition. Must be finite and nonnegative |
| `vaxcer.data.kafka.client-properties` | Empty map | Kafka properties for every Kafka client. Use Kafka's own names, as in `"security.protocol" = "SSL"` |
| `vaxcer.data.kafka.producer-properties` | Empty map | Kafka properties for producers, such as `compression.type` and `linger.ms`. They override shared values for the same names. `acks` must be `1`, `all`, or `-1` and defaults to `all`. `transactional.id` is rejected |
| `vaxcer.data.kafka.consumer-properties` | Empty map | Kafka properties for consumers, such as `fetch.min.bytes`. They override shared values for the same names. Ordinary subscriptions can also change `isolation.level` (default `read_committed`) and `auto.offset.reset` (default `earliest`). vaxcer sets `group.id`, `enable.auto.commit`, and `max.poll.records` |

For producer acknowledgments and offset handling in managed subscriptions, see [Publish and consume Kafka messages](../guide/messaging).

## vaxcer.messaging.rabbitmq (vaxcer-data-rabbitmq) {#messaging-rabbitmq}

| Key | Default | Description |
|---|---|---|
| `vaxcer.messaging.rabbitmq.uri` | None | `amqp://` or `amqps://` URI with a host. Omitting it disables the RabbitMQ module |
| `vaxcer.messaging.rabbitmq.declare` | `false` | Declare the exchanges, queues, and bindings below when a connection opens |
| `vaxcer.messaging.rabbitmq.exchanges` | `[]` | Exchanges. Names must be unique |
| `vaxcer.messaging.rabbitmq.exchanges[].name` | Required | Exchange name |
| `vaxcer.messaging.rabbitmq.exchanges[].type` | `direct` | `direct`, `topic`, or `fanout` |
| `vaxcer.messaging.rabbitmq.exchanges[].durable` | `true` | Keep the exchange after a broker restart |
| `vaxcer.messaging.rabbitmq.queues` | `[]` | Queues. Names must be unique |
| `vaxcer.messaging.rabbitmq.queues[].name` | Required | Queue name |
| `vaxcer.messaging.rabbitmq.queues[].durable` | `true` | Keep the queue after a broker restart |
| `vaxcer.messaging.rabbitmq.queues[].dead-letter-exchange` | None | Exchange that receives rejected messages |
| `vaxcer.messaging.rabbitmq.queues[].dead-letter-routing-key` | Original routing key | Routing key of dead-lettered messages. Requires `dead-letter-exchange` |
| `vaxcer.messaging.rabbitmq.bindings` | `[]` | Bindings that connect an exchange to a queue |
| `vaxcer.messaging.rabbitmq.bindings[].exchange` | Required | Name of the exchange that sends messages |
| `vaxcer.messaging.rabbitmq.bindings[].queue` | Required | Name of the queue that receives messages |
| `vaxcer.messaging.rabbitmq.bindings[].routing-key` | Empty string | Routing key of the binding |
| `vaxcer.messaging.rabbitmq.prefetch` | `16` | Maximum unacknowledged messages per subscription, from `1` to `65535` |
| `vaxcer.messaging.rabbitmq.max-retries` | `3` | Maximum further handler attempts after the first one fails. Must be nonnegative |
| `vaxcer.messaging.rabbitmq.retry-backoff` | `1s` | Wait before a retry. Must be finite and nonnegative |
| `vaxcer.messaging.rabbitmq.connection-timeout` | `5s` | Time limit for each TCP connect, AMQP handshake, or channel RPC, from `1ms` to `2147483647ms` |
| `vaxcer.messaging.rabbitmq.confirm-timeout` | `5s` | Maximum time to wait for the broker confirm after publishing. Must be finite and at least `1ms` |

For an example, see the [RabbitMQ guide](../guide/rabbitmq).

## vaxcer.grpc (vaxcer-grpc) {#grpc}

See [Register a service and client](../guide/grpc). Clients can run with the server disabled.

| Key | Default | Description |
|---|---|---|
| `vaxcer.grpc.enabled` | `false` | Start the gRPC server in web mode |
| `vaxcer.grpc.host` | `127.0.0.1` | Address for the dedicated listener |
| `vaxcer.grpc.port` | `9090` | Dedicated port. Use `0` to let the OS select an available port |
| `vaxcer.grpc.share-port` | `false` | Use the address, port, and TLS settings of the HTTP server instead of a dedicated port. Requires `vaxcer.server.http2.enabled = true` |
| `vaxcer.grpc.certificate-chain` | None | PEM certificate chain file. Set it with the private key to enable TLS on a dedicated port |
| `vaxcer.grpc.private-key` | None | PEM private key file for the dedicated listener. Omit both files when `share-port` is `true` |
| `vaxcer.grpc.client.<name>.target` | Required | Target address for a client registered with `grpcClient`, such as `example.org:443` |
| `vaxcer.grpc.client.<name>.plaintext` | `false` | Connect without TLS |
| `vaxcer.grpc.client.<name>.deadline` | `10s` | Time limit for one call. Must be finite and positive |

## vaxcer.metrics (vaxcer-metrics) {#metrics-vaxcer-metrics}

| Key | Default | Description |
|---|---|---|
| `vaxcer.metrics.enabled` | `false` | Collect metrics and register the endpoint for Prometheus. [Metric names](../guide/metrics) |
| `vaxcer.metrics.path` | `/metrics` | Fixed GET path for the scraper |
| `vaxcer.metrics.jvm` | `true` | Collect JVM memory, garbage collection, and thread metrics |
| `vaxcer.metrics.event-loop-lag-interval` | `1s` | Interval for measuring the lag of each I/O event loop when metrics are on. `0s` turns it off |

## vaxcer.tracing (vaxcer-tracing) {#tracing-vaxcer-tracing}

| Key | Default | Description |
|---|---|---|
| `vaxcer.tracing.enabled` | `false` | Record [OpenTelemetry spans](../guide/tracing) for server requests and HTTP client calls |

## vaxcer.graphql {#graphql}

| Key | Default | Description |
|---|---|---|
| `vaxcer.graphql.enabled` | `false` | Register the GraphQL endpoint |
| `vaxcer.graphql.path` | `/graphql` | Fixed path for HTTP and WebSocket |
| `vaxcer.graphql.schema` | `classpath:graphql/schema.graphqls` | UTF-8 SDL file on the classpath |
| `vaxcer.graphql.max-depth` | `20` | Maximum nested field depth. Positive integer |
| `vaxcer.graphql.max-complexity` | `500` | Maximum field count of one request. Positive integer |
| `vaxcer.graphql.introspection` | `true` | Allow queries for `__schema` and `__type` |
| `vaxcer.graphql.connection-init-timeout-millis` | `5000` | Milliseconds to wait for `connection_init` after a WebSocket connects. Positive integer |
| `vaxcer.graphql.max-concurrent-operations` | `32` | Maximum active operations per WebSocket connection. Positive integer |

GraphQL requires the GraphQL Java and `kotlinx-coroutines-reactive` dependencies. See [GraphQL APIs](../guide/graphql).

## vaxcer.openapi {#openapi}

When you set `source`, the JSON file supplies the document content. In this mode, `title` sets only the browser tab title for Swagger UI.

| Key | Default | Description |
|---|---|---|
| `vaxcer.openapi.enabled` | `false` | Register the [OpenAPI document](../guide/openapi) path |
| `vaxcer.openapi.path` | `/openapi.json` | Document path |
| `vaxcer.openapi.exclude-paths` | `[]` | Paths to omit from a generated document. Use the registered pattern, such as `/orders/{id}`, to omit all its HTTP methods. Has no effect on a file served with `source` |
| `vaxcer.openapi.source` | None | Classpath JSON document, such as `classpath:/contracts/orders.json`. Served unchanged. If omitted, vaxcer generates the document from the routes at startup |
| `vaxcer.openapi.spec-version` | `3.1.0` | The `openapi` field in a generated document. `3.1.0`, `3.2.0`, or `3.2.1`. Any other value stops startup. Not read when `source` is set |
| `vaxcer.openapi.title` | `API` | `info.title` in a generated document and the browser tab title for Swagger UI |
| `vaxcer.openapi.version` | `1.0.0` | API version of your app for `info.version` |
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
| `vaxcer.security.routes` | `[]` | Access policies by route. A policy takes precedence over the `@AccessPolicy` of the same route. Handlers with neither a policy nor an annotation deny access. Two entries cannot have the same method and path |
| `vaxcer.security.routes[].method` | Required | `GET`, `HEAD`, `POST`, `PUT`, `PATCH`, `DELETE`, `OPTIONS`, `TRACE`, `CONNECT`, or `QUERY` |
| `vaxcer.security.routes[].path` | Required | Registered path pattern, such as `/orders/{id}` |
| `vaxcer.security.routes[].access` | Required | `PUBLIC`: allow without authentication. `AUTHENTICATED`: allow every authenticated user. `REQUIRE`: allow only users with all listed scopes and roles |
| `vaxcer.security.routes[].scopes` | `[]` | Scopes that `REQUIRE` checks |
| `vaxcer.security.routes[].roles` | `[]` | Roles that `REQUIRE` checks |

`REQUIRE` needs at least one scope or role. `PUBLIC` and `AUTHENTICATED` accept neither.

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
| `vaxcer.csrf.same-site` | `LAX` | `SameSite` value of the `COOKIE` cookie. `STRICT`, `LAX`, or `NONE`. `NONE` requires `secure = true` |
| `vaxcer.csrf.check-origin` | `true` | Reject requests whose `Sec-Fetch-Site` or `Origin` header shows another origin |
| `vaxcer.csrf.trusted-origins` | `[]` | Origins that pass the origin check, for example `https://admin.example.com` |
| `vaxcer.csrf.ignored-paths` | `[]` | Paths that the filter does not check. `*` matches one segment, and a trailing `**` matches the rest of the path |

For a usage example, see [CSRF protection](../guide/security#csrf).

## vaxcer.form-login (vaxcer-security) {#form-login-vaxcer-security}

| Key | Default | Description |
|---|---|---|
| `vaxcer.form-login.enabled` | `false` | Sign users in with a user name and a password. Requires `vaxcer.session.enabled = true` and `vaxcer.csrf.enabled = true`. Cannot be combined with `vaxcer.security.enabled` |
| `vaxcer.form-login.login-page` | `/login` | Path of the login page that your app provides |
| `vaxcer.form-login.processing-path` | `/login` | `POST` path that checks the user name and password. Must differ from `logout-path` |
| `vaxcer.form-login.logout-path` | `/logout` | `POST` path that signs the user out |
| `vaxcer.form-login.default-target` | `/` | Path to open after sign-in if the user did not open a protected page first |
| `vaxcer.form-login.routes` | `[]` | Access policies by route. The `method`, `path`, `access`, `scopes`, and `roles` of an entry work as in [`vaxcer.security.routes`](#security-vaxcer-security) |

For a usage example, see [Form login](../guide/security#form-login).
