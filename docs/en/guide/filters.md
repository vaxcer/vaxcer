---
description: Web filters, handler interceptors, execution order, and CORS
---

# Filters, interceptors, and CORS

Use a filter for work that applies to every request. Use an interceptor when the work depends on which controller method will handle the request.

| Property | `WebFilter` | `HandlerInterceptor` |
|---|---|---|
| Applies to | Requests that reach the filter chain, including 404s and lambda routes | Controller handlers |
| Runs | Before routing | After routing, before argument binding |
| Handler metadata | None | `HandlerInfo` (controller, function, path, annotations) |

Register filters and interceptors as Vaxels. When there are several of the same kind, use `@Order` or `Ordered` to set their order. The default is 0. Lower values run first.

Application filters cannot log requests rejected at the [server's concurrent request limit](./server#concurrency).

## WebFilter

```kotlin
@Component
@Order(10)
class TimingFilter : WebFilter {
    override suspend fun filter(request: HttpRequest, chain: FilterChain): HttpResponse {
        val start = System.nanoTime()
        val response = chain.proceed(request)
        log.info("{} {} {}us", request.method, request.path, (System.nanoTime() - start) / 1000)
        return response
    }
}
```

If a filter returns a response without calling `chain.proceed`, the remaining filters and handler do not run. To register a filter directly, use `runVaxcer<App> { filter(MyFilter()) }`.

To log timeout responses, import `org.vaxcer.web.filter.proceedObserved` and replace `chain.proceed` with `chain.proceedObserved`. This extension calls the rest of the chain for you. With `vaxcer.server.request-timeout` enabled, the callback runs after the server selects the response. Without a time limit, it runs when the chain returns or throws.

The callback receives the response and any failure. On timeout, it receives both the error response and the failure. If the client disconnects before a response is ready, the response is `null`. For logging, return the response unchanged.

To limit the number of requests per client, see [Rate limiting](./rate-limiting).

## HandlerInterceptor

```kotlin
annotation class RequiresRole(val value: String)

@Component
class RoleInterceptor(private val auth: AuthService) : HandlerInterceptor {
    // Evaluated once per handler at startup. Only matching handlers run this interceptor.
    override fun appliesTo(handler: HandlerInfo) = handler.findAnnotation<RequiresRole>() != null

    override suspend fun intercept(request: HttpRequest, handler: HandlerInfo, chain: HandlerChain): HttpResponse {
        val role = handler.findAnnotation<RequiresRole>()!!.value
        if (!auth.hasRole(request, role)) throw ResponseStatusException(HttpStatus.FORBIDDEN)
        return chain.proceed(request)
    }
}
```

This interceptor applies only to handlers with `@RequiresRole`. `findAnnotation` checks the handler function first and then its controller class.

## CORS

To allow browser requests from `https://app.example.com`, specify the origin and allowed methods. This example also lets the browser read the `X-Request-Id` response header.

```toml
[vaxcer.server.cors]
enabled = true
allowed-origins = ["https://app.example.com"]
allowed-methods = ["GET", "POST", "PUT", "DELETE"]
allowed-headers = ["*"]
exposed-headers = ["X-Request-Id"]
allow-credentials = true
max-age = "30m"
```

To configure an origin in code, use `runVaxcer<App> { cors(CorsConfig(allowedOrigins = setOf("https://app.example.com"))) }`.

The CORS filter runs before filters with the default order. It responds directly to a browser's `OPTIONS` request when it includes `Origin` and `Access-Control-Request-Method`.

With an explicit origin list, the filter includes `Origin` in `Vary` on ordinary responses, even for requests without an `Origin` header. It preserves an existing `Vary: *`. If the request's origin is on the list, the filter returns it in `Access-Control-Allow-Origin`.

To allow all origins, set `allowed-origins = ["*"]` and `allow-credentials = false`. Ordinary responses then carry `Access-Control-Allow-Origin: *` even when the request has no `Origin` header. Combining the wildcard with `allow-credentials = true` stops the application at startup.
