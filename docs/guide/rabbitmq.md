---
description: RabbitMQ에서 AMQP 0-9-1 메시지를 발행하고 구독하는 방법
---

# RabbitMQ 메시지 발행과 구독

RabbitMQ 브로커에서 메시지를 주고받으려면 `vaxcer-data-rabbitmq`를 추가하세요. `org.vaxcer.messaging`의 `MessagePublisher`, `MessageSubscription`, `Message`를 사용합니다.

```kotlin
implementation("org.vaxcer:vaxcer-data-rabbitmq:1.5.0")
```

## 브로커에 연결하고 리소스 선언하기

`config/application.toml`에 `vaxcer.messaging.rabbitmq.uri`를 설정하면 모듈이 활성화됩니다. 이 예제에서 `orders` 익스체인지는 `order-work` 큐로 메시지를 보내고, `orders-dead` 익스체인지는 처리에 실패한 메시지를 `order-failed` 큐로 보냅니다.

```toml
[vaxcer.messaging.rabbitmq]
uri = "amqp://localhost:5672"
declare = true

[[vaxcer.messaging.rabbitmq.exchanges]]
name = "orders"

[[vaxcer.messaging.rabbitmq.exchanges]]
name = "orders-dead"

[[vaxcer.messaging.rabbitmq.queues]]
name = "order-work"
dead-letter-exchange = "orders-dead"
dead-letter-routing-key = "failed"

[[vaxcer.messaging.rabbitmq.queues]]
name = "order-failed"

[[vaxcer.messaging.rabbitmq.bindings]]
exchange = "orders"
queue = "order-work"
routing-key = "created"

[[vaxcer.messaging.rabbitmq.bindings]]
exchange = "orders-dead"
queue = "order-failed"
routing-key = "failed"
```

앱은 시작할 때 구독과 리소스 선언에 사용할 연결을 엽니다. `declare = true`이면 이 연결을 열 때마다 익스체인지, 큐, 바인딩 순서로 선언합니다. 발행기는 처음 발행할 때 별도 연결을 엽니다. 발행 흐름을 제어하는 동안에도 컨슈머는 메시지를 확인할 수 있습니다. 연결, 선언 또는 구독 시작에 실패하면 앱 시작도 실패합니다. 브로커에서 리소스를 관리한다면 `declare = false`로 두고 앱을 시작하기 전에 큐와 라우팅을 구성하세요. 데드 레터 익스체인지는 RabbitMQ 정책으로도 설정할 수 있습니다. [RabbitMQ 정책](https://www.rabbitmq.com/docs/dlx) · [RabbitMQ 연결 흐름 제어](https://www.rabbitmq.com/docs/connections#flow-control)

TLS로 연결하려면 `amqps://`를 사용하세요. 클라이언트는 호스트 이름을 검증하고 JVM의 신뢰 저장소를 사용합니다. 환경 변수로 URI를 지정하려면 `VAXCER_MESSAGING_RABBITMQ_URI`를 사용하세요.

## 메시지 주고받기

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.messaging.Message
import org.vaxcer.messaging.MessagePublisher
import org.vaxcer.messaging.MessageSubscription

@Component
class OrderEvents(private val publisher: MessagePublisher) {
    suspend fun created(orderId: String) {
        publisher.publish("orders/created", Message(orderId.encodeToByteArray()))
    }
}

@Component
class OrderListener(private val orders: Orders) : MessageSubscription {
    override val destination = "order-work"
    override val group = "fulfillment"

    override suspend fun handle(message: Message) {
        orders.fulfill(requireNotNull(message.payload).decodeToString())
    }
}
```

`publish(destination, message)`에서 첫 번째 `/` 앞은 익스체인지 이름이고 뒤는 라우팅 키입니다. `/`가 없으면 기본 익스체인지를 통해 목적지와 같은 이름의 큐로 발행합니다. 익스체인지와 라우팅 키를 각각 전달하려면 `RabbitMqPublisher.publish(exchange, routingKey, message)`를 사용하세요.

모듈은 발행 채널에서 메시지를 한 건씩 영속 메시지로 보내고 브로커의 발행 확인을 기다립니다. 브로커가 거절하거나, 확인 시간이 초과되거나, 메시지를 라우팅할 수 없으면 호출이 실패합니다. 확인을 기다리는 동안 연결이 끊겨도 브로커가 이미 메시지를 받았을 수 있습니다. 호출을 재시도하면 메시지가 중복될 수 있습니다. [RabbitMQ 발행 확인](https://www.rabbitmq.com/docs/confirms)

본문에는 페이로드 바이트가 들어갑니다. 메시지 헤더는 AMQP 테이블에 담습니다. 이름이 같은 헤더 값은 AMQP 배열로 묶습니다. 서로 다른 이름의 헤더 순서는 바뀔 수 있습니다. 모듈은 바이너리 키에 `x-vaxcer-key`를, `null` 본문과 빈 본문을 구분하는 데 `x-vaxcer-null-payload`를 사용합니다.

`MessageSubscription`의 `destination`은 큐 이름이고 `group`은 메트릭 레이블입니다. 여러 인스턴스가 같은 큐를 구독하면 메시지를 나눠 처리합니다. 다른 구독자가 각 메시지의 사본을 받아야 한다면 별도 큐를 익스체인지에 바인딩하세요. 한 앱에서 큐마다 구독을 하나 등록하세요.

한 앱에서 Kafka도 활성화했다면 RabbitMQ 구독은 `BrokerMessageSubscription`을 구현하고 `broker`를 `"rabbitmq"`로 지정하세요. 브로커를 지정하지 않은 구독은 Kafka로 연결됩니다. 발행할 브로커를 선택하려면 `RabbitMqPublisher` 또는 `KafkaPublisher`를 주입하세요.

## 실패를 처리하고 브로커 상태 확인하기

구독마다 코루틴에서 핸들러를 한 번에 하나씩 실행합니다. RabbitMQ는 확인을 기다리는 메시지 수를 구독당 `prefetch`로 제한합니다. 핸들러가 성공하면 컨슈머가 메시지를 확인합니다. 실패하면 확인을 보류하고 `retry-backoff`만큼 기다린 뒤 같은 코루틴에서 재시도합니다. `max-retries`를 모두 사용하면 메시지를 큐에 다시 넣지 않고 거절합니다. 큐에 데드 레터 익스체인지가 설정되어 있으면 RabbitMQ가 그곳으로 보내고, 설정되어 있지 않으면 메시지를 버립니다.

재시도 횟수는 현재 전달 건의 추가 처리 시도를 셉니다. 앱을 종료하거나 연결이 끊기면 RabbitMQ가 확인하지 않은 메시지를 다시 전달할 수 있습니다. 이때 재시도 횟수를 새로 셉니다. 핸들러를 다시 실행해도 안전하도록 작성하세요. 모듈은 연결이 끊긴 컨슈머를 다시 연결합니다. 브로커가 권한 또는 사전 조건 오류로 구독을 거절하면 모듈은 실행 중인 구독을 중단하고 등록된 `SubscriptionStoppedObserver`에 알립니다. 핸들러에서 `OutOfMemoryError`나 `InternalError` 같은 JVM 장애가 발생해도 똑같이 처리합니다. 이때 확인하지 않은 메시지는 RabbitMQ가 큐로 되돌립니다.

준비 상태 엔드포인트의 `rabbitmq` 검사는 구독이 있으면 기존 소비 세션이 모두 활성 상태인지 확인합니다. 구독이 없으면 앱이 시작할 때 만든 연결을 재사용하고, 연결이 끊긴 경우에만 재연결합니다. `vaxcer-metrics`는 핸들러 시도마다 `vaxcer_message_attempts_total`을 기록합니다. 메시지에 타임스탬프가 있으면 성공 시 `vaxcer_message_age_seconds`도 기록합니다. 레이블에는 구독 그룹과 큐 이름을 사용합니다.

메시지 헤더로 추적 컨텍스트를 전달하려면 [`vaxcer-tracing`](./tracing) 또는 OpenTelemetry Kotlin 확장 라이브러리를 추가하세요. RabbitMQ에서만 컨텍스트를 전달하려면 `build.gradle.kts`에 다음 의존성을 추가하세요.

```kotlin
runtimeOnly("io.opentelemetry:opentelemetry-extension-kotlin:1.68.0")
```

발행기는 현재 컨텍스트를 헤더에 넣습니다. 구독 핸들러는 코루틴이 일시 중단되거나 처리를 재시도해도 수신한 컨텍스트를 유지합니다. 앱 또는 전역 OpenTelemetry에 설정된 전파기를 사용하며, 기본값은 W3C Trace Context입니다. 확장 라이브러리가 없으면 추적 컨텍스트를 넣거나 꺼내지 않고 메시지 헤더를 그대로 전달합니다.

## 설정 {#configuration}

모든 키는 `vaxcer.messaging.rabbitmq` 아래에 둡니다.

| 키 | 기본값 | 동작 |
| --- | --- | --- |
| `uri` | 없음 | 모듈을 활성화합니다. 호스트를 포함한 AMQP 또는 AMQPS URI를 사용합니다 |
| `declare` | `false` | 연결을 열 때 설정한 리소스를 선언합니다 |
| `exchanges` | 빈 목록 | 각 항목의 `name`은 필수입니다. `type`은 `direct`(기본값), `topic`, `fanout` 중 하나입니다. `durable`의 기본값은 `true`입니다 |
| `queues` | 빈 목록 | 각 항목의 `name`은 필수입니다. `durable`의 기본값은 `true`입니다. `dead-letter-exchange`로 데드 레터 익스체인지를 설정합니다. `dead-letter-routing-key`를 지정하면 기존 라우팅 키 대신 사용합니다 |
| `bindings` | 빈 목록 | 각 항목의 `exchange`와 `queue`는 필수입니다. `routing-key`의 기본값은 빈 문자열입니다 |
| `prefetch` | `16` | 구독당 확인을 기다리는 최대 메시지 수입니다. `1`부터 `65535`까지 설정할 수 있습니다 |
| `max-retries` | `3` | 메시지 전달 건당 추가 처리 시도 횟수입니다. `0`이면 첫 실패 후 메시지를 거절합니다 |
| `retry-backoff` | `1s` | 처리 재시도 전 대기 시간입니다. `0` 이상의 유한한 시간입니다 |
| `connection-timeout` | `5s` | TCP 연결, AMQP 핸드셰이크, 채널 RPC 각각의 제한 시간입니다. `1ms`부터 `2147483647ms`까지 설정할 수 있습니다 |
| `confirm-timeout` | `5s` | 발행 후 브로커 확인을 기다리는 시간입니다. `1ms` 이상의 유한한 시간입니다 |
