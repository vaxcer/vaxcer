---
description: Vaxel의 suspend 함수로 GraphQL 쿼리, 뮤테이션, 구독을 제공하는 방법
---

# GraphQL API

`vaxcer-web`은 같은 경로에서 HTTP와 WebSocket으로 GraphQL 요청을 처리합니다. 앱에 `vaxcer`를 추가하면 `vaxcer-web`도 함께 설치됩니다.

앱의 `build.gradle.kts`에 GraphQL Java와 `kotlinx-coroutines-reactive`를 추가하세요. [KSP 플러그인](./ksp)을 적용하면 빌드할 때 리졸버 함수의 선언을 검사하고 Vaxel을 호출하는 코드를 생성합니다.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0")
    implementation("com.graphql-java:graphql-java:26.2")
    runtimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-reactive:1.11.0")
    ksp("org.vaxcer:vaxcer-ksp:1.5.0")
}
```

`profile.toml`에서 GraphQL을 켜세요. 기본 경로는 `/graphql`입니다.

```toml
[vaxcer.graphql]
enabled = true
```

다음 스키마를 GraphQL 스키마 정의 언어(SDL)로 작성해 `src/main/resources/graphql/schema.graphqls`에 저장하세요.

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

루트 필드마다 Vaxel의 `suspend` 멤버 함수에 애너테이션을 붙이세요. `GraphQlContext`에서 SDL 타입으로 변환한 인수와 요청을 읽을 수 있습니다. 필드 이름과 코틀린 함수 이름이 다르면 애너테이션에 `name`을 지정하세요.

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

리졸버에는 매개변수를 생략하거나 `null`을 허용하지 않는 `GraphQlContext` 하나를 선언할 수 있습니다. 구독 리졸버는 `Flow`를 반환합니다. `Flow`와 이벤트 타입은 `null`을 허용하지 않습니다. 앱은 시작할 때 스키마와 리졸버 연결을 검사합니다. 사용자 정의 스칼라, 인터페이스와 유니언의 타입 리졸버, 중첩 필드의 데이터 페처는 `GraphQlWiringCustomizer` Vaxel로 등록할 수 있습니다.

## 쿼리 또는 뮤테이션 보내기

앱을 실행한 후 `POST`로 쿼리를 보내세요.

```bash
curl http://localhost:8080/graphql \
  -H 'Content-Type: application/json' \
  -H 'Accept: application/graphql-response+json' \
  --data '{"query":"{ greeting(name: \"Ada\") }"}'
```

```json
{"data":{"greeting":"Hello, Ada!"}}
```

`GET` 요청에서는 URL에 인코딩한 `query`와 선택 매개변수인 `operationName`, `variables`, `extensions`를 보낼 수 있습니다. `variables`와 `extensions`는 JSON 객체로 인코딩하세요. 뮤테이션은 `POST`로 보내세요. `GET`에서 뮤테이션을 선택하면 서버는 `Allow: POST` 헤더와 함께 405를 반환합니다. 서버의 기본 응답 형식은 `application/graphql-response+json`입니다. 기존 클라이언트가 `application/json`을 요청하면 2xx 응답에만 이 형식을 사용합니다. 422 등 오류 응답에 담은 GraphQL 결과는 `application/graphql-response+json`으로 보냅니다. 형식별 상태 코드 규칙은 [GraphQL over HTTP 명세](https://http-spec.graphql.org/draft/)를 참고하세요.

## WebSocket으로 구독하기

`graphql-transport-ws` 서브프로토콜로 `ws://localhost:8080/graphql`에 연결하세요. `{"type":"connection_init"}`을 보내세요. `connection_ack`를 받으면 아래 구독 메시지를 보내세요.

```json
{"id":"count-1","type":"subscribe","payload":{"query":"subscription { count }"}}
```

서버는 각 값을 `next` 메시지로 보냅니다. Flow가 끝나면 서버는 `complete`를 보냅니다. Flow가 끝나기 전에 수집을 취소하려면 `{"id":"count-1","type":"complete"}`을 보내세요.

## 접근 정책과 실행 제한 설정하기 {#settings}

설정한 경로의 `GET`과 `POST`에 [라우트 접근 정책](./security)이 적용됩니다. WebSocket 업그레이드에도 `GET` 정책이 적용됩니다. 인증 정보는 업그레이드 요청에 넣으세요. 리졸버는 구독 중에도 요청 컨텍스트와 요청 ID를 읽을 수 있습니다. [HTTP 메트릭](./metrics)과 [분산 추적](./tracing)은 HTTP 요청과 WebSocket 핸드셰이크를 기록합니다. GraphQL은 리졸버 예외를 설정한 `ErrorHandler`에 전달합니다. GraphQL은 상태 코드를 오류의 `extensions.status`에 넣습니다. 예상하지 못한 예외의 메시지는 서버에만 남습니다.

| `vaxcer.graphql` 키 | 기본값 | 동작 |
| --- | --- | --- |
| `enabled` | `false` | `true`로 설정하면 엔드포인트를 등록합니다. |
| `path` | `"/graphql"` | HTTP와 WebSocket의 고정 경로입니다. |
| `schema` | `"classpath:graphql/schema.graphqls"` | 클래스패스에 있는 UTF-8 SDL 리소스입니다. |
| `max-depth` | `20` | 필드의 최대 중첩 깊이입니다. |
| `max-complexity` | `500` | 최대 필드 수입니다. 프래그먼트를 펼칠 때마다 포함된 필드를 셉니다. |
| `introspection` | `true` | 운영 환경에서 `__schema`와 `__type`을 끄려면 `false`로 설정하세요. |
| `connection-init-timeout-millis` | `5000` | `connection_init`을 기다리는 시간입니다. 밀리초 단위로 설정하세요. |
| `max-concurrent-operations` | `32` | WebSocket 연결 한 개에서 동시에 실행할 수 있는 작업 수입니다. |
