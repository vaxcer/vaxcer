---
description: Protect routes with JWT access tokens or form login, route-specific access policies, and controller annotations, and keep values in HTTP sessions with CSRF protection
---

# Authentication and authorization

Add `vaxcer-security` to protect an API with access tokens issued by an external authorization server. The module also provides [HTTP sessions](#sessions), [CSRF protection](#csrf), and [form login](#form-login) for server-rendered applications.

Authentication and authorization are disabled by default. Put both the enable flag and the route rules under `vaxcer.security`.

```kotlin
implementation("org.vaxcer:vaxcer-security:1.5.0")
```

## Route access policies

For applications started with `runVaxcer<App>()`, enable route security with `vaxcer.security.enabled`. With the lightweight `vaxcer { }` builder, set `routeAccess = JwtRouteAccess(properties)` directly.

Clients send tokens in the `Authorization: Bearer <access-token>` header over HTTPS. [Enable HTTPS in vaxcer](./server#https) or terminate TLS at the proxy in front of it.

```toml
[vaxcer.security]
enabled = true
issuer = "https://id.example.com"
audience = "orders-api"
jwks-uri = "https://id.example.com/.well-known/jwks.json"
roles-claim = "roles"

[[vaxcer.security.routes]]
method = "GET"
path = "/health"
access = "PUBLIC"

[[vaxcer.security.routes]]
method = "GET"
path = "/me"
access = "AUTHENTICATED"

[[vaxcer.security.routes]]
method = "GET"
path = "/orders/{id}"
access = "REQUIRE"
scopes = ["orders.read"]
roles = ["operator"]
```

| Policy | Example route | Requirement |
|---|---|---|
| `PUBLIC` | `/health` | Allows access without reading a token |
| `AUTHENTICATED` | `/me` | Requires a valid token |
| `REQUIRE` | `/orders/{id}` | Requires a valid token with all specified scopes and roles |

vaxcer reads scopes from the space-separated `scope` string in the token. It reads roles from the string array in the top-level claim named by `roles-claim`.

Use the route template registered with the router as the policy path. The same rules apply to annotated controllers and lambda routes. vaxcer denies access to registered routes that have no policy. When a GET route handles a HEAD request, the GET rule applies.

The CORS filter responds to preflight requests before routing. Application filters that send their own responses also run before route policies. Register operations that need protection as routes. If metrics are enabled, configure a method and an access policy for the scrape endpoint. The same applies to the [health check](./health#with-the-security-module) and [OpenAPI document](./openapi) paths. [Static files](./static-files) are not routes, so access policies do not apply to them.

## Set access policies on controllers {#access-policy}

To keep a policy in the controller code instead of the configuration file, use `@AccessPolicy`. On a function, it applies to that handler. On a class, it applies to every handler in the class.

```kotlin
@Controller
@AccessPolicy(AccessMode.AUTHENTICATED)
class OrderController(private val orders: OrderService) {
    @GetMapping("/orders/{id}")
    @AccessPolicy(AccessMode.REQUIRE, scopes = ["orders.read"], roles = ["operator"])
    suspend fun find(@PathVariable id: Long): Order = orders.find(id)

    @GetMapping("/orders")
    suspend fun mine(): List<Order> = orders.mine()
}
```

In this example, `GET /orders/{id}` uses the `REQUIRE` policy of the function, and `GET /orders` uses the `AUTHENTICATED` policy of the class.

vaxcer selects one policy in this order. It does not combine policies.

1. A rule in `vaxcer.security.routes` for the same method and path
2. The `@AccessPolicy` of the function
3. The `@AccessPolicy` of the class

If none of them exists, vaxcer denies access. An annotation has the same constraints as a configured rule. For example, the application does not start if a `REQUIRE` policy has no scope and no role. Lambda routes cannot have annotations, so put their rules in the configuration file.

## Token validation and user identity

`JwtRouteAccess` uses Nimbus JOSE + JWT to check the signature, token type (`at+jwt` or `application/at+jwt`), issuer, audience, subject (`sub`), and expiration. It also checks the start of the validity period if `nbf` is present. It allows 60 seconds of clock skew.

By default, vaxcer accepts only RS256 signatures. If the authorization server signs with another algorithm, list it in `algorithms`. vaxcer rejects tokens signed with an algorithm that is not in the list.

```toml
[vaxcer.security]
algorithms = ["ES256"]
```

| Key type | Algorithms |
|---|---|
| RSA | `RS256`, `RS384`, `RS512`, `PS256`, `PS384`, `PS512` |
| EC | `ES256`, `ES384`, `ES512` |

The JWKS must contain a public key whose type matches each listed algorithm. You cannot list HMAC algorithms that use a shared secret, such as `HS256`, or `EdDSA`.

vaxcer fetches public keys from the configured HTTPS JWKS endpoint and caches them. When keys rotate, it rate-limits refresh requests. Key retrieval runs outside the event loop.

Handlers can read the authenticated principal with `org.vaxcer.security.currentPrincipalOrNull`.

```kotlin
@GetMapping("/me")
suspend fun me(): String = checkNotNull(currentPrincipalOrNull()).subject
```

## HTTP sessions {#sessions}

A server-rendered application often keeps values for a browser between requests, for example the signed-in user or a message to show once. An HTTP session keeps these values on the server. The browser gets only a random session ID in a cookie.

Sessions are disabled by default. They do not need `vaxcer.security.enabled`.

```toml
[vaxcer.session]
enabled = true
idle-timeout = "30m"
absolute-timeout = "8h"
```

Call `currentSession()` in a handler to read and write the session. Values are strings. Encode objects before you store them.

```kotlin
@PostMapping("/cart")
suspend fun add(@RequestParam item: String): String {
    val session = currentSession()
    session["cart"] = listOfNotNull(session["cart"], item).joinToString(",")
    return "added"
}

@GetMapping("/cart")
suspend fun cart(): String = currentSessionOrNull()?.get("cart").orEmpty()
```

| Function | Result |
|---|---|
| `currentSession()` | Returns the session of the request. Creates a session if the request has none. |
| `currentSessionOrNull()` | Returns the session of the request, or `null`. Does not create a session. |
| `Session.rotateId()` | Gives the session a new ID and keeps its values. |
| `Session.invalidate()` | Deletes the session and its cookie. |

vaxcer saves the session after the handler returns. Change the session before the handler returns. A change after that, for example while a streaming response is written, throws `IllegalStateException`. A request that does not call these functions does not read the store and gets no cookie.

vaxcer writes only the values that a request changed. A request that only reads the session only extends its expiry. So when requests from one browser run at the same time, changes to different names are all kept. When two requests change the same name, the value of the request that finishes last is kept. If another request deleted the session, for example at sign-out in another tab, vaxcer does not save the change and expires the cookie.

A response that used the session gets `Cache-Control: private`, so that a shared cache does not reuse the response of one user for another user. If the handler set `no-store` or `private`, vaxcer keeps it. It removes `public`.

Call `rotateId()` when a user signs in or out. Then an ID that an attacker set before sign-in does not work after sign-in (session fixation).

### Timeouts and cookies

| Key | Default | Description |
|---|---|---|
| `idle-timeout` | `30m` | The session expires when no request uses it for this time. |
| `absolute-timeout` | `8h` | The session expires this long after it was created, even when requests keep using it. |
| `cookie-name` | `VAXCER_SESSION` | The name of the session cookie |
| `secure` | `true` | Sends the cookie only over HTTPS. Some browsers ignore a secure cookie from `http://localhost`. For local development without HTTPS, set `false`. |
| `http-only` | `true` | Prevents scripts in the page from reading the cookie |
| `same-site` | `LAX` | `STRICT`, `LAX`, or `NONE`. `NONE` requires `secure = true`. |
| `path` | `/` | The cookie path |
| `domain` | None | The cookie domain. Without a value, only the host that set the cookie gets it. |

The session ID is 256 random bits from `SecureRandom`. vaxcer ignores a cookie value that does not have the format of a session ID.

### Share sessions across instances

By default, `InMemorySessionStore` keeps sessions in the memory of the process. Sessions are lost when the application restarts, and other instances behind a load balancer cannot read them.

To share sessions, add [`vaxcer-data-redis`](./redis) and register a `RedisSessionStore` Vaxel.

```kotlin
@Configuration
class SessionConfig {
    @Vaxel
    fun sessionStore(redis: Redis): SessionStore = RedisSessionStore(redis)
}
```

Each session is one Redis hash key under `vaxcer:session:` with a time to live. A Lua script applies each change atomically. To use another storage, implement `SessionStore`. Its `update` must check that the session exists and apply the change in one atomic step.

With the `vaxcer { }` builder, add the filter yourself: `filter(SessionFilter(SessionProperties(), InMemorySessionStore()))`.

## CSRF protection {#csrf}

A browser sends the cookies of your site with form and `fetch` requests from other sites too. When a user signed in with a session cookie opens a malicious page, that page can send a request that changes state without the user knowing. This attack is CSRF. An API that authenticates only with the `Authorization: Bearer` header does not need CSRF protection, because the browser does not send the token automatically.

Turn on `vaxcer.csrf.enabled` to require a valid token on every request except `GET`, `HEAD`, `OPTIONS`, `TRACE`, and `QUERY`. The default token store keeps the token in the session, so also turn on [HTTP sessions](#sessions).

```toml
[vaxcer.session]
enabled = true

[vaxcer.csrf]
enabled = true
```

Call `currentCsrfToken()` in a handler and put the token into the page. The client sends the token in the `X-CSRF-Token` header or the `_csrf` form field.

```kotlin
@GetMapping("/profile")
suspend fun profile(): View = View("profile", "csrfToken" to currentCsrfToken())
```

```html
<!-- src/main/resources/templates/profile.html (Thymeleaf) -->
<form method="post" action="/profile">
  <input type="hidden" name="_csrf" th:value="${csrfToken}">
  <button>Save</button>
</form>
```

The token is 256 random bits from `SecureRandom`. vaxcer creates it on first use. If the request has no token header and the body is a form, the filter reads the form to find the token. The parsed form is reused in the request, so the handler can read the same form again.

### Token stores

| `token-store` | Behavior |
|---|---|
| `SESSION` | Keeps the token in the session and compares it with the token of the request (synchronizer token pattern). Requires `vaxcer.session.enabled = true`. |
| `COOKIE` | Sends the token in the `XSRF-TOKEN` cookie and checks that the token in the request header or form field is equal to the cookie value (double-submit cookie pattern). Needs no session. |

With `COOKIE`, a script in the page reads the token from the cookie and sends it in the header, so the cookie is not `HttpOnly`. If a subdomain can set a cookie with the same name, use `SESSION`.

### Origin check and ignored paths

When `check-origin` is on, the filter checks where the request comes from before it compares tokens. It uses the headers that browsers send.

1. If `Origin` is in `trusted-origins`, the request passes.
2. If `Sec-Fetch-Site` is present, the request passes only when the value is `same-origin` or `none`.
3. If `Sec-Fetch-Site` is absent and `Origin` is present, the request passes only when the scheme, host, and port of `Origin` are equal to those of the request (`request.scheme` and `request.host`).
4. If both headers are absent, the request does not come from a browser, so it passes.

If a proxy terminates TLS or changes `Host`, turn on [forwarded header handling](./server#behind-a-reverse-proxy) or add the public address to `trusted-origins`.

Put paths that do not need a CSRF check in `ignored-paths`, for example webhooks that verify their own signature. `*` matches one path segment, and a trailing `**` matches the rest of the path.

```toml
[vaxcer.csrf]
enabled = true
ignored-paths = ["/webhooks/**", "/hooks/*/events"]
```

| Key | Default | Description |
|---|---|---|
| `token-store` | `SESSION` | `SESSION` or `COOKIE` |
| `header-name` | `X-CSRF-Token` | The request header that carries the token |
| `form-field` | `_csrf` | The form field that carries the token when the header is absent |
| `cookie-name` | `XSRF-TOKEN` | The cookie name for `COOKIE` |
| `secure` | `true` | Sends the `COOKIE` cookie only over HTTPS. |
| `same-site` | `LAX` | The `SameSite` value of the `COOKIE` cookie |
| `check-origin` | `true` | Rejects requests from another origin. |
| `trusted-origins` | None | Origins that pass the origin check, for example `https://admin.example.com` |
| `ignored-paths` | None | Paths that the filter does not check |

With the `vaxcer { }` builder, add the filter yourself: `filter(CsrfFilter(CsrfProperties()))`. For `SESSION`, also add a `SessionFilter`.

## Form login {#form-login}

Use form login when users sign in to a small internal tool or an admin console with a user name and a password. Your application supplies the login page and the user lookup. vaxcer checks the password, keeps the user in the session, and applies the access policies.

Form login requires [HTTP sessions](#sessions) and [CSRF protection](#csrf). The application does not start if one of them is off.

```toml
[vaxcer.session]
enabled = true

[vaxcer.csrf]
enabled = true

[vaxcer.form-login]
enabled = true
login-page = "/login"
default-target = "/admin"

[[vaxcer.form-login.routes]]
method = "GET"
path = "/admin"
access = "REQUIRE"
roles = ["admin"]
```

Write the rules in `vaxcer.form-login.routes` in the same format as [route access policies](#route-access-policies), or use [`@AccessPolicy`](#access-policy). A configured rule takes precedence. vaxcer denies access to routes without a policy. The login page and the sign-in and sign-out paths need no rule.

### Look up users

Register a `UserDetailsService` Vaxel. Return `null` if the user does not exist or must not sign in, for example because the account is locked.

```kotlin
data class Account(val id: Long, val passwordHash: String, val role: String)

@Component
class AccountUsers(private val db: DatabaseClient) : UserDetailsService {
    override suspend fun findByUsername(username: String): UserDetails? {
        val account = db.sql("select id, password_hash, role from accounts where username = :username and active = true")
            .bind("username", username).mapTo<Account>().oneOrNull() ?: return null
        val principal = SecurityPrincipal(account.id.toString(), scopes = emptySet(), roles = setOf(account.role))
        return UserDetails(principal, account.passwordHash)
    }
}
```

`currentPrincipalOrNull()` returns this principal on `AUTHENTICATED` and `REQUIRE` routes. The session keeps the scopes and roles from the time of sign-in. If you change a user's roles or lock the account, the change applies at the next sign-in.

Store only password hashes. To create a hash, inject `PasswordEncoder`. Hashing uses the CPU for a long time, so run it in `blocking { }`.

```kotlin
@Service
class Accounts(private val passwords: PasswordEncoder) {
    suspend fun hash(password: String): String = blocking { passwords.encode(password) }
}
```

The default `BCryptPasswordEncoder` uses bcrypt with cost 12. It also reads `$2a$`, `$2b$`, and `$2y$` hashes from other bcrypt libraries. bcrypt reads only the first 72 bytes of a password, so `encode` rejects a longer password. Check the length when a user sets a password. To change the cost, register your own Vaxel. Existing hashes keep working.

```kotlin
@Configuration
class PasswordConfig {
    @Vaxel
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder(cost = 13)
}
```

### Create the login page

The form sends `username`, `password`, and the CSRF token to `processing-path`. After a failed sign-in, vaxcer opens the login page with `?error`.

```kotlin
@GetMapping("/login")
suspend fun login(@RequestParam error: String?): View =
    View("login", "csrfToken" to currentCsrfToken(), "failed" to (error != null))
```

```html
<!-- src/main/resources/templates/login.html (Thymeleaf) -->
<form method="post" action="/login">
  <p th:if="${failed}" role="alert">Check your user name and password.</p>
  <input type="hidden" name="_csrf" th:value="${csrfToken}">
  <label>User name <input name="username" autocomplete="username" required></label>
  <label>Password <input name="password" type="password" autocomplete="current-password" required></label>
  <button>Sign in</button>
</form>
```

To sign out, send a `POST` request with the CSRF token to `logout-path`. vaxcer deletes the session and opens the login page.

### Sign-in behavior

- If a browser opens a protected page without signing in, vaxcer redirects it to the login page. After sign-in, the browser returns to that page. vaxcer saves only targets on the same origin.
- If the `Accept` header of the request does not contain `text/html` or rejects it with `q=0`, vaxcer returns `401` without a redirect.
- After sign-in, vaxcer changes the session ID and discards the CSRF token in the session.
- vaxcer checks a password hash even if the user does not exist, so that the response time does not show which users exist. Password checks run outside the event loop.

vaxcer does not limit failed sign-in attempts. Add a [rate limit](./rate-limiting) to the sign-in path.

| Key | Default | Description |
|---|---|---|
| `login-page` | `/login` | The path of your login page |
| `processing-path` | `/login` | The `POST` path that checks the user name and password |
| `logout-path` | `/logout` | The `POST` path that signs the user out |
| `default-target` | `/` | Where to go after sign-in if the user did not open a protected page first |
| `routes` | None | Access policies by method and path |

You cannot turn on `vaxcer.form-login` and `vaxcer.security` (JWT) together. To use both, register your own `RouteAccess` Vaxel. With the `vaxcer { }` builder, set `routeAccess` and add a `SessionFilter` and a `CsrfFilter`. The builder does not add the sign-in and sign-out routes. Register them in the last `routes { }` block.

```kotlin
val policy = FormLoginRouteAccess(properties, users)

vaxcer {
    routeAccess = policy
    filter(SessionFilter(SessionProperties(), InMemorySessionStore()))
    filter(CsrfFilter(CsrfProperties()))
    routes { get("/login") { loginPage() } }
    // Keep this block last so that it checks the policies of every route.
    routes {
        policy.register(this)
        policy.afterRoutesRegistered()
    }
}
```

## Error responses

| Status | Cause |
|---|---|
| `401` | The token is missing or invalid. The response includes the `WWW-Authenticate: Bearer` header. |
| `401` | With form login, a client that does not accept HTML has not signed in. |
| `403` | The token is valid, or the user is signed in, but lacks the permissions required for the route. |
| `403` | The CSRF token is missing or invalid, or the request comes from another origin. |
| `503` | vaxcer cannot retrieve a key from the public key server. |
