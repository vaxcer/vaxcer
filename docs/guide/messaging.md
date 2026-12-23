---
description: 메시지 발행과 구독, Kafka 소비자 그룹과 오프셋
---

# MQ와 Kafka

RabbitMQ에서 같은 메시지 API를 사용하려면 [RabbitMQ 가이드](./rabbitmq)를 참고하세요.

Kafka로 메시지를 주고받으려면 앱에 `vaxcer-data-kafka`를 추가하세요. 이 모듈은 Kafka 클라이언트와 `vaxcer-core`의 공통 API를 함께 가져옵니다. 메시지 형식과 발행·구독 인터페이스는 `org.vaxcer.messaging` 패키지에 있습니다. 메트릭 모듈도 이 API로 처리 결과와 지연을 측정합니다.

```kotlin
implementation("org.vaxcer:vaxcer-data-kafka:1.5.0")
```

메시징 인터페이스만 쓰는 라이브러리에는 `vaxcer-core`만 추가하세요.

## 브로커 연결

Kafka 모듈을 켜려면 실행 디렉터리의 `config/application.toml`에 `bootstrap-servers`를 지정하세요. 예제에서는 로컬 브로커의 포트가 `9092`입니다.

```toml
[vaxcer.data.kafka]
bootstrap-servers = ["localhost:9092"]
retry-backoff = "250ms"

[vaxcer.data.kafka.producer-properties]
"compression.type" = "lz4"
"linger.ms" = 10

[vaxcer.data.kafka.consumer-properties]
"auto.offset.reset" = "latest"
```

`vaxcer.data.kafka.bootstrap-servers`는 주소 목록이나 쉼표로 구분한 문자열을 받습니다. 공통 TLS·SASL 설정은 `vaxcer.data.kafka.client-properties`에 둡니다. 발행자와 소비자가 서로 다른 자격 증명, 브로커 주소 또는 클라이언트 ID를 쓰면 각 역할의 속성 맵에 Kafka 키를 지정하세요. 같은 키는 역할별 값이 우선합니다. 프로필 파일에서는 바꿀 항목만 지정하면 됩니다.

### 발행 확인과 멱등성

발행기는 기본으로 `acks=all`과 멱등 발행을 사용합니다. 리더의 확인만 기다리려면 `producer-properties`에 `acks = 1`을 넣으세요. 이 경우 Kafka는 기본 멱등 발행을 끕니다. `"enable.idempotence" = true`를 직접 지정하려면 `acks=all` 등 Kafka의 멱등 발행 조건을 충족해야 합니다. [Kafka 발행자 설정](https://kafka.apache.org/44/configuration/producer-configs/)

### 구독의 읽기 위치

일반 구독은 기본으로 커밋된 트랜잭션을 읽습니다. `consumer-properties`에서 `"isolation.level" = "read_uncommitted"`를 지정하면 중단된 트랜잭션의 레코드도 받을 수 있습니다. `"auto.offset.reset" = "latest"`는 유효한 커밋 위치가 없는 일반 구독을 파티션 끝에서 시작합니다. SQL 조회 모델을 갱신하는 구독은 항상 `read_committed`로 읽고 DB 체크포인트에서 재개합니다.

관리형 구독은 구독 객체의 그룹 ID를 사용합니다. 한 번에 레코드 하나를 가져와 처리한 뒤 커밋하므로 구독이 `group.id`, `max.poll.records`, `enable.auto.commit`을 관리합니다.

## 토픽 ID와 오프셋 조회 {#topic-state}

`KafkaTopicInspector`를 주입하면 브로커의 토픽 ID와 모든 파티션의 오프셋 범위를 조회할 수 있습니다. 구독이 없거나 다른 인스턴스가 일부 파티션을 맡고 있어도 호출할 수 있습니다. 모듈은 처음 조회할 때 Admin 클라이언트를 생성합니다. 체크포인트 구독도 같은 클라이언트를 사용하며, 앱이 종료될 때 모듈이 클라이언트를 닫습니다. 소비자의 브로커 주소와 보안 설정을 사용하므로 해당 계정에 토픽의 `DESCRIBE` 권한을 부여하세요.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.data.kafka.KafkaTopicInspector
import org.vaxcer.data.kafka.KafkaTopicState

@Component
class OrderTopic(private val topics: KafkaTopicInspector) {
    suspend fun state(): KafkaTopicState = topics.inspect("orders")
}
```

`state.topicId`는 토픽을 같은 이름으로 다시 생성하면 달라집니다. `state.partitions`의 키는 파티션 번호입니다. 각 값은 보존된 구간의 시작 오프셋(`startOffset`)과 끝 경계(`endOffsetExclusive`)를 담습니다. 끝 경계는 구간에 포함되지 않습니다. 빈 구간에서는 두 값이 같으며, 둘 다 0보다 클 수 있습니다. 오프셋 중간에 빈 번호가 있을 수 있으므로 두 값의 차이로 정확한 레코드 수를 계산할 수는 없습니다.

`inspect`의 기본 격리 수준은 일반 구독 설정과 관계없이 `IsolationLevel.READ_COMMITTED`입니다. 이때 끝 경계는 마지막 안정 오프셋(last stable offset)입니다. 열린 트랜잭션이 있으면 이 값이 고수위 오프셋(high watermark)보다 낮을 수 있습니다. 고수위 오프셋을 조회하려면 `org.apache.kafka.common.IsolationLevel.READ_UNCOMMITTED`를 넘기세요. [Kafka 오프셋 설명](https://kafka.apache.org/44/javadoc/org/apache/kafka/clients/consumer/KafkaConsumer.html)

오프셋 조회 전후에 토픽 ID나 파티션 구성이 달라지면 `IllegalStateException`이 발생합니다. 토픽이 없거나 권한이 부족하면 Kafka 클라이언트 오류가 호출자에게 전달됩니다. 브로커가 토픽 ID와 모든 파티션의 유효한 범위를 반환해야 호출이 성공합니다. 토픽이 바뀌면 처음부터 다시 조회하고 저장해 둔 ID와 비교하세요. 요청 사이에도 레코드 추가나 보존 기간 만료로 오프셋이 변할 수 있어 각 범위의 조회 시점에는 차이가 있습니다.

## 메시지 발행

`MessagePublisher.publish`는 브로커의 확인 응답을 받은 뒤 반환합니다. 기본 발행기는 응답을 기다리므로 `acks=0`을 허용하지 않습니다. `transactional.id`도 지정할 수 없습니다. 트랜잭션을 직접 관리하려면 자체 발행기를 `MessagePublisher` Vaxel로 등록하세요.

기본 파티셔너는 키가 같은 메시지를 같은 파티션으로 보냅니다. 파티션 수가 바뀌면 같은 키도 다른 파티션으로 갈 수 있습니다.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.messaging.Message
import org.vaxcer.messaging.MessagePublisher

@Component
class OrderEvents(private val publisher: MessagePublisher) {
    suspend fun created(orderId: String, json: String) {
        publisher.publish("orders", Message(payload = json.encodeToByteArray(), key = orderId.encodeToByteArray()))
    }
}
```

메시지 본문은 바이트 배열입니다. 헤더 목록은 순서를 유지하며 같은 이름을 여러 번 쓸 수 있습니다. 특정 키의 삭제를 알리는 레코드(tombstone)를 발행하려면 그 키를 지정하고 본문에 `null`을 전달하세요.

파티션을 직접 선택하거나 브로커가 부여한 오프셋을 받으려면 `KafkaPublisher.send(ProducerRecord)`를 사용하세요. 호출을 취소해도 브로커로 이미 보낸 레코드는 남을 수 있습니다.

SQL 트랜잭션을 커밋한 뒤에만 이벤트를 발행해야 한다면 [Kafka 아웃박스](./kafka-outbox)에 이벤트를 함께 기록하세요. 앱이 재시작돼도 남은 이벤트를 발행할 수 있습니다.

## 구독

`MessageSubscription`을 Vaxel로 등록하세요. 같은 토픽을 읽는 같은 그룹의 인스턴스들이 파티션을 나눠 처리합니다. 독립적으로 전체 토픽을 읽을 구독은 다른 그룹 이름을 사용하세요.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.messaging.Message
import org.vaxcer.messaging.MessageSubscription

@Component
class OrderListener(private val orders: Orders) : MessageSubscription {
    override val destination = "orders"
    override val group = "order-fulfillment"

    override suspend fun handle(message: Message) {
        val payload = message.payload ?: return
        orders.apply(payload.decodeToString())
    }
}
```

기본 웹 모드에서는 HTTP 서버가 포트를 연 뒤에 소비자가 시작됩니다. [워커 모드](./application-modes)에서는 HTTP 포트를 열지 않고 컨테이너 초기화 직후 소비자를 시작합니다. 일회성 작업을 실행하는 `runVaxcerContext`는 소비자를 시작하지 않습니다.

각 구독은 한 번에 한 레코드를 처리합니다. 핸들러가 실행되는 동안에도 그룹 재할당을 확인합니다. 일반 구독은 핸들러가 정상 반환한 뒤 다음 오프셋을 커밋합니다.

### 실패와 재시도

핸들러가 실패하면 소비자는 해당 파티션을 `vaxcer.data.kafka.retry-backoff` 동안 멈춘 뒤 같은 레코드를 다시 읽습니다. 기본 대기 시간은 1초입니다. 다른 파티션에서는 이 시간에도 레코드를 처리하고 커밋합니다. 실패한 파티션은 해당 레코드를 처리한 뒤에야 다음 레코드로 넘어갑니다.

재시도 중 파티션을 반납하면 새 소유자가 저장된 위치에서 재개합니다. 처리 직후 프로세스가 종료되거나 파티션이 재할당되면 같은 레코드를 다시 처리할 수 있습니다. 결제처럼 중복 실행을 막아야 하는 외부 작업에는 중복을 판별할 키를 사용하세요.

네트워크 장애, 토픽 메타데이터 조회 시간 초과, 커밋 중 재할당이 발생하면 소비자가 다시 연결합니다. 실행 중인 구독에서 Kafka가 토픽 이름을 거부하면(`InvalidTopicException`) 소비자는 해당 구독을 중지하고 오류를 기록합니다. 인증·인가 오류, 복구할 수 없는 오프셋, 지원하지 않는 브로커 버전도 구독을 중단시킵니다. 핸들러에서 `OutOfMemoryError`나 `InternalError` 같은 JVM 장애가 발생해도 레코드를 커밋하지 않고 구독을 중단합니다. 원인을 바로잡은 뒤 앱을 다시 시작하세요.

재할당으로 처리 중인 파티션을 반납하면 핸들러를 취소합니다. 앱 종료 시에는 진행 중인 핸들러가 `shutdown-timeout` 동안 완료되기를 기다립니다. 이 시간이 지나면 취소하고 정리를 기다립니다. 오래 실행하는 핸들러는 코루틴 취소에 응답해야 합니다.

### 구독 중단 알림 {#subscription-stopped}

`org.vaxcer.messaging.SubscriptionStoppedObserver`를 Vaxel로 등록하면 실행 중인 Kafka 구독이 재시도를 끝내고 중단될 때 `stopped(group, destination, cause)`를 한 번 호출합니다. 첫 레코드를 받기 전의 실패도 전달합니다. 이 콜백에서 운영자에게 알림을 보내거나 앱의 준비 상태를 갱신할 수 있습니다. 정상 종료와 일시적인 재연결은 콜백을 호출하지 않습니다. 다른 구독은 계속 실행됩니다.

### 레코드 정보와 구독 지연

`KafkaSubscription`은 토픽, 파티션, 오프셋, 타임스탬프를 담은 Kafka의 `ConsumerRecord`를 전달합니다. 조회 모델과 읽은 위치를 같은 SQL 트랜잭션에 저장하려면 [Kafka로 SQL 조회 모델 갱신하기](./kafka-projection)를 참고하세요.

처리 결과를 측정하려면 `MessageObserver`를 Vaxel로 등록하세요. `SubscriptionLagObserver`를 등록하면 약 10초마다 파티션별 지연을 받습니다. 이 값은 읽을 수 있는 끝 오프셋에서 마지막으로 처리한 레코드의 다음 오프셋을 뺀 값입니다. 오프셋 사이에는 빈 번호가 있을 수 있습니다. 파티션을 반납하면 관측자는 `null`을 받습니다.

### 파티션 할당과 외부 체크포인트 {#partition-lifecycle}

`KafkaSubscription.rebalanceListener`에 Kafka의 `ConsumerRebalanceListener`를 지정하면 구독별로 파티션 할당, 반납, 소유권 상실을 처리할 수 있습니다. 할당 콜백은 체크포인트를 읽기 전에 실행됩니다. 반납과 소유권 상실 때는 해당 파티션의 실행 중인 핸들러에 취소를 요청한 뒤 콜백을 호출합니다. 콜백은 poll 스레드에서 실행되므로 짧게 유지하세요.

체크포인트 저장소를 직접 관리하려면 `KafkaCheckpointSubscription`을 구현하세요. `nextOffset(partition)`은 다음에 읽을 오프셋을, 첫 할당에서는 필요에 따라 `null`을 반환합니다. `null`이면 보존된 첫 오프셋에서 시작합니다. `handle`은 데이터 변경과 다음 오프셋을 저장한 뒤 반환해야 합니다.

`nextOffset`에서 `InvalidKafkaCheckpointException`을 던지면 소비자가 시작 위치를 커밋하기 전에 해당 구독을 중지합니다. 토픽을 같은 이름으로 다시 만들었는데 저장된 체크포인트가 이전 토픽을 가리킬 때 이 예외를 사용하세요. 체크포인트를 복구한 뒤 앱을 재시작하세요. 저장소 장애가 일시적이면 원래 예외를 전달하세요. 소비자가 다시 연결을 시도합니다.

Kafka의 그룹 지연 모니터링도 사용하려면 해당 구독에서 `commitOffsetsToKafka = true`로 지정하세요. 할당을 받으면 모든 시작 위치를 검증한 뒤 Kafka에 한 번에 커밋합니다. 이후에는 핸들러가 성공할 때마다 다음 오프셋을 커밋합니다. 재시작 때는 계속 외부 저장소에서 위치를 읽습니다.
