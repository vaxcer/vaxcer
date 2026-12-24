---
description: Flow 응답 (JSON 배열, NDJSON, SSE), 요청 본문 스트리밍, 백프레셔
---

# 스트리밍

## 응답

핸들러가 `Flow<T>`를 반환하면 서버는 각 요소가 준비될 때마다 전송합니다. 형식을 직접 지정하려면 `ResponseEntity<Flow<T>>`에 `Content-Type`을 설정하세요. 예를 들어 `application/x-ndjson`을 지정하면 클라이언트가 JSON 배열을 요청해도 JSON 값을 한 줄에 하나씩 보냅니다. `application/json`이나 `application/vnd.example+json`을 지정하면 JSON 배열을 보냅니다. PDF처럼 인코딩을 마친 바이트는 `Flow<ByteArray>`에 담고 `application/pdf`를 지정하면 그대로 전송합니다. 형식이 고정되어 있으면 헤더 대신 [`@Produces`](./formats)를 쓸 수 있습니다. 객체 스트림은 XML이나 CSV로 보낼 수 없습니다.

응답의 `Content-Type`과 `@Produces`를 모두 생략하면 `Flow<ServerSentEvent<T>>`는 SSE로 전송합니다. 다른 스트림은 `Accept`에 명시된 지원 형식 중 `q` 값이 가장 큰 형식을 사용합니다. 0보다 크고 1 이하인 값만 비교하며, `q`를 생략하면 1입니다. 값이 같으면 먼저 나온 형식을 선택합니다. 요청의 `Accept`를 확인하는 응답에는 `Vary: Accept`를 표시합니다. 기존 `Vary` 값이 있으면 거기에 `Accept`를 추가하고, `*`이면 그대로 둡니다. 같은 핸들러가 본문 없이 반환한 `304 Not Modified`에도 같은 `Vary`를 표시합니다.

| 요청 형식 | 본문 |
|---|---|
| `text/event-stream` | SSE |
| `application/x-ndjson`, `application/jsonl`, `application/json-lines` | 줄마다 JSON 값 하나 |
| `application/json` | JSON 배열 |
| `Flow<String>`에 `text/plain` | 원본 문자열 |
| `Flow<ByteArray>`에 `application/octet-stream` | 원본 바이트 |

서버는 `*/*` 같은 와일드카드를 포함해 `Accept`의 `q` 값을 비교합니다. 한 와일드카드에 여러 형식이 해당하면 요소 타입의 기본 형식을 먼저 선택합니다. `Accept`가 없거나 선택할 형식이 없을 때도 기본 형식을 사용합니다. 예를 들어 `Accept: */*`만 보내면 문자열은 텍스트로, 바이트 배열은 원본 바이트로, 일반 객체는 JSON 배열로 전송합니다. 문자열은 `Content-Type`의 `charset`으로 인코딩하며, `charset`이 없으면 UTF-8을 사용합니다.

JSON을 스트리밍할 때는 원소 타입을 선언하고 `Order`, `Price` 같은 DTO의 [직렬화기를 생성하세요](./json).

```kotlin
@GetMapping("/orders/export")
fun export(): Flow<Order> = orderRepository.streamAll()      // The Accept header selects the response format.

@GetMapping("/prices")
fun prices(): Flow<ServerSentEvent<Price>> =
    priceFeed.map { ServerSentEvent(it, event = "price", id = it.seq.toString()) }
```

`ServerSentEvent(data, event, id, retry, comment)`로 이벤트를 만듭니다. `data`가 문자열이면 서버는 각 줄의 앞쪽 공백을 유지해 텍스트로 보냅니다. 다른 타입은 JSON으로 변환합니다. `comment`만 담은 이벤트로 연결을 유지할 수 있습니다.

- 클라이언트가 데이터를 읽는 속도가 느려 쓰기 버퍼가 차면 `Flow` 수집을 잠시 멈춥니다.
- 클라이언트가 연결을 끊으면 수집을 취소합니다.
- 서버는 `Flow` 수집 전에 상태 코드와 헤더를 보냅니다. 수집 중에 예외가 발생하면 HTTP/1.1 연결 또는 해당 HTTP/2 스트림을 닫습니다. 조회나 검증 오류를 HTTP 오류 응답으로 보내려면 `Flow`를 반환하기 전에 해당 작업을 마치세요.
- 상태와 헤더를 바꾸려면 `ResponseEntity<Flow<T>>`를 반환합니다.

바이트 청크를 직접 보낼 때는 `HttpResponse.stream(chunks, contentType)`을 사용하세요. `Content-Length`를 지정하면 스트림이 생성하는 전체 바이트 수와 일치해야 합니다. 바이트 수가 다르면 서버가 전송을 중단합니다.

`Content-Length`가 없는 스트림은 HTTP/1.1에서 청크 방식으로 전송합니다. HTTP/1.0에서는 연결을 닫아 본문의 끝을 알립니다. 길이를 지정하면 HTTP/1.0에서도 클라이언트가 `Connection: keep-alive`를 요청한 연결을 재사용할 수 있습니다. 서버는 HTTP/1.0 스트리밍 응답을 압축하지 않습니다.

## 요청 본문

본문이 도착하는 대로 읽으려면 `@RequestBody` 파라미터에 다음 타입 중 하나를 지정하세요.

| 타입 | 값 |
|---|---|
| `Flow<ByteArray>` | 받은 청크 |
| `Flow<String>` | UTF-8 줄. 빈 줄은 건너뜁니다 |
| `Flow<T>` | NDJSON. 줄마다 `T`로 역직렬화 |
| `RequestBodyStream` | 청크와 `contentLength` |

스트리밍 본문에는 별도 한도인 `vaxcer.server.max-streaming-content-length`가 적용됩니다. 기본값은 무제한이고, 지정한 한도를 넘으면 413으로 응답합니다. `vaxcer.server.max-content-length`는 일반 요청 본문에만 적용됩니다.

```kotlin
@PostMapping("/files/{name}")
suspend fun upload(@PathVariable name: String, @RequestBody body: Flow<ByteArray>): Stored =
    storage.save(name, body)

@PostMapping("/events")   // Content-Type: application/x-ndjson
suspend fun ingest(@RequestBody @Valid events: Flow<Event>): Int {
    var count = 0
    events.collect { repository.insert(it); count++ }
    return count
}
```

- `Flow<T>`로 NDJSON을 받을 때 `Content-Type` 헤더는 생략하거나 `application/x-ndjson`, `application/jsonl`, `application/json-lines` 중 하나로 지정합니다. 그 밖의 값은 415 응답으로 처리합니다.
- 서버는 빈 줄을 건너뛰고 첫 레코드부터 1번으로 셉니다. 세 번째 레코드의 JSON 문법이 잘못되면 기본 오류 응답은 HTTP 400이고 메시지에 `Request body line 3`이 표시됩니다. JSON을 읽은 뒤 [필드 검증](./validation)에 실패하면 `[3].name`처럼 같은 번호가 필드 경로에 표시됩니다.
- 아직 줄바꿈을 만나지 못한 데이터가 버퍼에 10 MiB를 넘게 차면 서버는 413으로 응답합니다.
- 본문은 한 번만 수집할 수 있습니다.
- 작은 본문을 한 번에 읽으려면 `stream.readAll(maxBytes)`를 호출하세요. 지정한 크기를 넘으면 413으로 응답합니다.

람다 라우트에서는 `post(path, streamingBody = true) { request -> request.bodyStream!! ... }`처럼 스트리밍을 켜고 본문을 읽습니다.

### 백프레셔

버퍼에 쌓인 요청 본문이 1 MiB를 넘으면 서버는 소켓 읽기를 멈춥니다. 핸들러가 본문을 소비해 남은 양이 256 KiB 아래로 줄면 다시 읽습니다.

### 본문을 다 읽지 않고 응답할 때

남은 본문이 2 MiB 이하이면 서버는 나머지를 읽어 버리고 연결을 유지합니다. `Content-Length`로 계산한 남은 양이 2 MiB를 넘으면 응답을 보낸 뒤 연결을 닫습니다.

청크 전송에서는 추가로 받은 본문이 2 MiB를 넘거나 5초 안에 전송이 끝나지 않으면 연결을 닫습니다.

업로드 도중 클라이언트가 연결을 끊으면 본문을 읽던 코드에서 `IOException`이 발생합니다. `Expect: 100-continue`도 지원합니다.
