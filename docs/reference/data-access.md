---
description: vaxcer-data의 테이블 매핑, SQL 바인딩, 결과 행과 트랜잭션 동작
---

# vaxcer-data API

`DatabaseClient`로 테이블을 조회하거나 트랜잭션을 관리할 때 참고하세요. 의존성과 연결 설정은 [사용하는 데이터베이스의 가이드](../guide/data/rdb/)에서 확인하세요.

## 데이터 클래스로 CRUD {#table-mapping}

`db.table()`에 테이블 이름과 기본 키 프로퍼티를 전달하고 반환값을 저장소의 프로퍼티에 보관하세요. 저장소의 메서드가 같은 매핑을 사용합니다. 예제의 `books.id`는 DB가 생성하는 기본 키입니다.

```kotlin
data class Book(val id: Long?, val displayName: String, val subtitle: String?)

@Repository
class BookRepository(db: DatabaseClient) {
    private val books = db.table("books", Book::id)

    suspend fun find(id: Long): Book? = books.findById(id)
    suspend fun create(name: String): Long = books.insert(Book(null, name, null))
    suspend fun update(book: Book): Long = books.update(book)
    suspend fun delete(id: Long): Long = books.deleteById(id)
    fun all(): Flow<Book> = books.findAll()
    fun named(name: String): Flow<Book> = books.findBy(Book::displayName, name)

    fun withoutSubtitle(size: Int, offset: Long): Flow<Book> = books.find {
        where(Book::subtitle, null)
        orderBy(Book::displayName)
        limit(size, offset)
    }

    suspend fun rename(id: Long, name: String): Long =
        books.updateById(id, Book::displayName, name)
}
```

### 테이블과 열 매핑 {#columns}

주 생성자의 프로퍼티 하나가 열 하나에 대응합니다. 예를 들어 `displayName`의 기본 열 이름은 `display_name`입니다. 기존 스키마의 열 이름이 다르면 `db.table("catalog.books", Book::id, columns = mapOf(Book::displayName to "title"))`처럼 지정하세요. 테이블 이름의 점은 스키마와 테이블 등 이름의 각 부분을 구분합니다.

### 쓰기와 반환값 {#writes}

- `books.insert(book)`은 저장한 행의 ID를 반환합니다. `book.id`가 있으면 그 값을 저장하고, `null`이면 DB가 생성한 키를 받습니다. ID를 채운 객체가 필요하면 `book.copy(id = id)`로 복사하세요.
- `update`는 ID로 행을 찾아 키를 제외한 매핑 열을 모두 수정합니다. `null`도 저장합니다. `update`와 `deleteById`의 반환값은 드라이버가 보고한 변경 행 수입니다.
- `updateById`는 지정한 열 하나만 수정합니다. `books.updateById(id, Book::subtitle, null)`처럼 값을 지울 수 있습니다.

단일 키와 복합 키 테이블 모두 `insert { ... }`로 열을 지정해 행을 추가할 수 있습니다. 반환값은 영향받은 행 수입니다. 생략한 열에는 DB의 기본값이 적용됩니다. SQL `NULL`을 저장하려면 nullable 프로퍼티에 `null`을 지정하세요. 키가 중복되면 DB가 오류를 반환하고 기존 행은 유지됩니다.

다음 예제는 `project_id`와 `name`을 복합 기본 키로 사용합니다. `table`에 두 키의 프로퍼티를 모두 전달하세요. [예제 테이블을 만드는 SQL](../guide/data/flyway#migration-script)

```kotlin
data class Role(val projectId: Long, val name: String, val description: String?)

val roles = db.table("project_roles", primaryKey = listOf(Role::projectId, Role::name))
val inserted = roles.insert {
    set(Role::projectId, 7L)
    set(Role::name, "editor")
}
val deleted = roles.deleteByKey {
    set(Role::projectId, 7L)
    set(Role::name, "editor")
}
```

`deleteByKey`에는 각 키 프로퍼티를 한 번씩 지정하세요. 반환값은 영향받은 행 수이며 해당 키의 행이 없으면 0입니다. 페이지 정렬값이 같으면 모든 키 열로 순서를 정합니다. PostgreSQL에서 키가 중복될 때 지정한 열을 갱신하고 행을 반환하려면 `upsertReturning`을 사용하세요. [복합 키 upsert](../guide/data/postgresql/vaxcer#upsert)

### 조회와 정렬 {#filtering}

- `find`에서 여러 `where` 조건은 `AND`로 묶습니다. `null` 조건은 `IS NULL`로 변환합니다.
- `orderBy`는 호출 순서대로 적용합니다. 내림차순은 `SortOrder.DESC`로 지정하세요. `limit`을 쓸 때 정렬 조건에 기본 키가 없으면 마지막에 기본 키를 추가합니다. 다른 정렬값이 같은 행도 순서가 정해집니다.
- `findAll`과 `find`는 `Flow`를 반환합니다. 트랜잭션 안에서 읽으려면 블록 안에서 수집하세요.

테이블과 제약 조건은 앱이 사용하는 마이그레이션으로 만드세요. 네이티브 이미지를 빌드할 때 리플렉션으로만 접근하는 모델은 주 생성자와 프로퍼티의 리플렉션 메타데이터도 등록해야 합니다. [네이티브 이미지](../guide/native-image)

### 페이지 단위로 조회하기 {#pagination}

다음 페이지가 있는지만 확인하려면 `slice`를 사용하세요. [컨트롤러가 받은 요청](../guide/controllers#pagination)을 그대로 전달하거나 `PageRequest(page = 1, size = 10)`처럼 직접 생성하세요. 첫 페이지 번호는 0입니다.

```kotlin
import org.vaxcer.core.pagination.PageRequest
import org.vaxcer.data.MappedTable
import org.vaxcer.data.Slice

suspend fun withoutSubtitle(books: MappedTable<Book>, request: PageRequest): Slice<Book> =
    books.slice(request) {
        where(Book::subtitle, null)
        orderBy(Book::displayName)
    }
```

`Slice`의 `content`에는 최대 `size`건을 담습니다. 한 행을 더 읽을 수 있으면 `hasNext`가 `true`입니다. 요청한 크기만큼만 남아 있으면 `false`입니다. 전체 개수를 세는 쿼리는 실행하지 않습니다.

전체 개수가 필요하면 같은 블록에 `books.page(request)`를 사용하세요. `Page`는 같은 조건으로 개수를 따로 조회해 `totalElements`와 `totalPages`도 제공합니다. 조회 사이에 데이터가 바뀌면 결과와 개수가 달라질 수 있습니다. 두 쿼리가 같은 시점의 데이터를 읽어야 한다면 적절한 격리 수준의 트랜잭션을 사용하세요.

두 방식 모두 기본 키로 정렬 순서를 확정합니다. `limit`은 블록에서 호출하지 마세요. `slice`에 행 잠금을 적용하면 추가로 읽는 행도 잠글 수 있습니다.

### 조회한 행 잠그기 {#row-locks}

잠금이 필요한 조회는 `db.transactional` 안에서 수집하세요. 여러 트랜잭션이 공유 잠금을 함께 보유해도 되면 `forShare()`, 변경할 행을 잠글 때는 `forUpdate()`를 호출하세요. 트랜잭션이 끝나면 DB가 잠금을 해제합니다.

```kotlin
db.transactional {
    val book = books.find {
        where(Book::id, id)
        forUpdate()
    }.single()
    books.update(book.copy(displayName = newName))
}
```

활성 트랜잭션 밖에서 잠금 조회를 수집하면 예외가 발생합니다. 공유 잠금은 PostgreSQL에서 `FOR SHARE`, MySQL과 MariaDB에서 `LOCK IN SHARE MODE`를 사용합니다. SQL Server는 두 잠금 모두 테이블 힌트를 사용합니다. 그 밖의 DB는 쓰기 잠금에 `FOR UPDATE`를 사용합니다. H2와 Oracle은 `forShare`를 지원하지 않고, Oracle에서는 `forUpdate`와 `limit`을 함께 쓸 수 없습니다.

### 복합 조건과 집계 {#aggregates}

이 예제는 부제가 있는 책만 조회합니다. 그중 이름이 `Kotlin`으로 시작하거나 수량이 10 이상인 주문 행이 하나라도 있는 책을 찾습니다. `count`와 `find`에서 같은 조건을 사용합니다.

```kotlin
data class OrderLine(val id: Long, val bookId: Long, val quantity: Int)

val books = db.table("books", Book::id)
val lines = db.table("order_lines", OrderLine::id)

val eligible: TableWhere<Book>.() -> Unit = {
    where(Book::subtitle, Comparison.NE, null)
    anyOf {
        like(Book::displayName, "Kotlin%")
        whereIn(Book::id, lines, OrderLine::bookId) {
            where(OrderLine::quantity, Comparison.GE, 10)
        }
    }
}

val total = books.count(eligible)
val page = books.find {
    eligible()
    orderBy(Book::displayName)
    limit(20)
}.toList()
```

`allOf`, `anyOf`, `not`으로 조건을 중첩할 수 있습니다. 값 목록은 `whereIn(Book::id, ids)`로 전달하세요. 빈 목록은 어떤 행과도 일치하지 않습니다. 목록에 `null`이 있으면 SQL `NULL`인 행도 포함합니다. 서브쿼리는 같은 데이터베이스에서 실행합니다.

열 값별 건수는 `countBy`로 조회합니다. 아래 예제는 수량이 10 이상인 주문 행을 책별로 집계하고, 해당 행이 3개 이상인 책을 반환합니다.

```kotlin
import org.vaxcer.data.countBy

val frequent = lines.countBy(OrderLine::bookId, minimumCount = 3) {
    where(OrderLine::quantity, Comparison.GE, 10)
}.toList()
```

결과의 `value`에는 그룹을 나눈 열의 값이, `count`에는 그 그룹의 행 수(`Long`)가 들어갑니다. 열이 `null`을 허용하면 SQL `NULL`도 하나의 그룹입니다. `minimumCount`의 기본값은 1이며 결과 순서는 DB에 따릅니다.

### 두 테이블 조인 {#joins}

`innerJoin`과 `leftJoin`에 상대 테이블과 양쪽의 프로퍼티를 전달하세요. 같은 풀에서 타입이 같은 두 열의 값을 비교합니다. 같은 테이블을 양쪽에 전달하면 자기 조인도 할 수 있습니다.

```kotlin
import org.vaxcer.data.innerJoin
import org.vaxcer.data.leftJoin

val purchased: Flow<Pair<Book, OrderLine>> =
    books.innerJoin(lines, Book::id, OrderLine::bookId)

val page: List<Pair<Book, OrderLine?>> = books.leftJoin(lines, Book::id, OrderLine::bookId) {
    filterLeft { like(Book::displayName, "Kotlin%") }
    filterRight { where(OrderLine::quantity, Comparison.GE, 10) }
    orderByLeft(Book::displayName)
    limit(20)
}.toList()
```

각 테이블에 필터를 적용한 뒤 조인합니다. 위 `leftJoin`에서 제목이 `Kotlin`으로 시작하는 책에 수량 10 이상인 주문이 없으면 `book to null`이 남습니다. 조건을 만족하는 주문이 두 건이면 같은 책이 두 행에 나옵니다.

양쪽 모델은 각각의 열 별칭과 JSON 코덱을 사용합니다. `limit`과 `offset`은 조인 결과의 행 수에 적용됩니다. 정렬값이 같으면 양쪽 기본 키로 순서를 정합니다.

세 테이블 이상의 조인이나 CTE를 직접 작성할 때도 테이블의 열 변환을 재사용할 수 있습니다. 반환 열에는 데이터 클래스의 프로퍼티 이름이나 기본 snake_case 이름을 사용하세요. 이름을 별도로 매핑한 열은 SQL에서 별칭을 지정하세요.

```kotlin
val orderedBooks = db.sql("""
    SELECT DISTINCT b.id, b.display_name, b.subtitle
    FROM books b JOIN order_lines l ON l.book_id = b.id
    WHERE l.quantity >= :minimum
""").bind("minimum", 10).map(books.rowMapper).list()
```

### JSON 열 {#json}

`vaxcer-data`의 `SqlJson`은 직렬화된 JSON 문서 하나를 나타냅니다. 프로퍼티, SQL 파라미터, 결과 타입으로 사용할 수 있습니다. Kotlin `null`은 SQL `NULL`이고 `SqlJson("null")`은 JSON 리터럴입니다. 원문의 유효성은 DB의 JSON 열이 검사합니다.

```kotlin
data class Event(val id: Long?, val payload: SqlJson?)

val events = db.table("events", Event::id)
val id = events.insert(Event(null, SqlJson("""{"user":{"name":"Ada"}}""")))
val matches = events.find { whereJsonText(Event::payload, listOf("user", "name"), "Ada") }.toList()
val document = db.sql("select payload from events where id = :id")
    .bind("id", id).mapTo<SqlJson>().one()
```

`whereJsonText`는 객체 키 경로에서 JSON 문자열을 비교합니다. 키와 검색값은 각각 바인딩됩니다. `listOf("a.b")`는 점을 포함하는 키 하나입니다. 숫자, JSON 리터럴 `null`, 누락된 키는 문자열과 일치하지 않습니다. 이 메서드는 PostgreSQL, MySQL, MariaDB에서 사용할 수 있습니다. 다른 DB를 쓰거나 배열 인덱스, DB 전용 JSON 연산자가 필요하면 SQL을 직접 작성하세요.

Kotlin 데이터 클래스나 `List<Tag>` 같은 제네릭 타입을 매핑하려면 `vaxcer-data`의 Jackson 확장 함수를 사용하세요. `vaxcer`에는 Jackson이 포함되어 있습니다. `vaxcer-data`만 쓰는 프로젝트에서 이 함수를 사용하려면 Jackson Kotlin 모듈을 추가하세요.

```kotlin
implementation("tools.jackson.module:jackson-module-kotlin:3.3.0")
```

```kotlin
import org.vaxcer.data.json.json

data class Tag(val name: String)
data class Article(val id: Long?, val tags: List<Tag>?)

val articles = db.table("articles", Article::id) { json(Article::tags) }
val id = articles.insert(Article(null, listOf(Tag("release"))))
val tags: List<Tag>? = articles.findById(id)?.tags
```

앱의 `JsonMapper`를 쓰려면 `json(Article::tags, mapper)`로 전달하세요. 다른 직렬화기를 쓰려면 기본 데이터 모듈의 `json(property, encode, decode)`에 변환 함수를 전달하세요. 이 코덱은 해당 테이블의 삽입, 전체·부분 수정, 조회, `rowMapper`에 적용됩니다.

객체 프로퍼티가 `null`을 허용하면 SQL `NULL`과 Jackson이 `null`로 읽은 JSON 문서 모두 Kotlin `null`이 됩니다. 두 값을 구분해야 하는 필드는 `SqlJson?`으로 선언하세요.

## SQL로 조회 {#sql}

```kotlin
data class User(val id: Long, val userName: String, val email: String?)

@Repository
class UserRepository(private val db: DatabaseClient) {
    suspend fun find(id: Long): User? =
        db.sql("select id, user_name, email from users where id = :id")
            .bind("id", id)
            .mapTo<User>()
            .oneOrNull()

    suspend fun byIds(ids: List<Long>): List<User> =
        db.sql("select * from users where id in (:ids)").bind("ids", ids).mapTo<User>().list()

    fun streamAll(): Flow<User> = db.sql("select * from users").mapTo<User>().flow()

    suspend fun count(): Long = db.sql("select count(*) from users").mapTo<Long>().one()
}
```

Kotlin 인터페이스에 쿼리를 선언하려면 [SQL 저장소](../guide/data/sql-repositories){#sql-repository}를 참고하세요.

### 파라미터 바인딩 {#bindings}

SQL에 `:id`를 쓰면 `.bind("id", id)`로 값을 전달하세요. 드라이버의 `$1`이나 `?`를 쓰면 [위치로 바인딩](#indexed-bindings)하세요.

- SQL에 `:name`으로 파라미터를 쓰면 PostgreSQL에서는 `$1`, SQL Server에서는 `@p0`, 다른 DB에서는 `?`로 변환합니다. 문자열 안의 역슬래시는 각 DB의 기본 설정에 따라 해석합니다.
  - PostgreSQL에서는 달러 인용 문자열(`$$...$$`, `$tag$...$tag$`), 중첩 주석, `::` 캐스트를 인식합니다.
  - MySQL과 MariaDB에서는 `#` 뒤의 줄 주석을 건너뜁니다. MySQL 드라이버는 연속된 `--`를 주석으로 읽으므로 음수를 뺄 때는 `3 - -:value`처럼 쓰세요.
  - H2에서는 `$$...$$` 문자열, `//` 주석, 중첩 주석을 인식합니다. SQL Server에서는 `[...]` 식별자와 중첩 주석을, Oracle에서는 `q'[...]'` 문자열을 인식합니다.
- 컬렉션을 이름으로 바인딩하면 `(:ids)` 자리에 원소 수만큼 파라미터를 넣습니다. enum 원소는 단일 값과 같이 이름으로 바인딩합니다. 빈 컬렉션을 전달하면 예외가 발생합니다.
- `null`을 바인딩하려면 `bindNull("email", String::class)`나 `bindNullable("email", value)`를 사용합니다.

#### 위치 바인딩 {#indexed-bindings}

드라이버의 파라미터 표기에는 0부터 시작하는 인덱스로 값을 바인딩하세요. PostgreSQL의 `$1`은 인덱스 `0`입니다. MySQL, MariaDB, H2, Oracle은 SQL에 나온 `?` 순서를 따릅니다. SQL Server는 `@p0` 같은 이름이 SQL에 나온 순서를 따릅니다. PostgreSQL에서 같은 번호를 여러 번 쓰면 한 번만 바인딩합니다.

```kotlin
db.sql("UPDATE users SET email = $1 WHERE id = $2")
    .bindNullable(0, email)
    .bind(1, id)
    .execute()
```

한 쿼리에서는 위치 바인딩과 이름 바인딩 중 하나를 사용하세요. 위치 바인딩은 SQL을 드라이버에 그대로 전달합니다. SQL 배열에는 드라이버가 지원하는 배열 하나를 바인딩하세요. 값 없이 SQL `NULL`을 전달할 때는 `bindNull(0, String::class)`로 타입을 지정하세요.

`SqlJson`을 위치로 바인딩하면 드라이버에 문자열을 전달합니다. PostgreSQL의 JSONB 열에 쓸 때는 SQL에 `$1::jsonb`처럼 캐스트를 지정하세요.

### 결과 매핑 {#results}

- `mapTo<T>()`에 데이터 클래스를 지정하면 주 생성자 파라미터와 이름이 같은 결과 열을 먼저 찾습니다. 대소문자와 `_`를 무시했을 때 후보가 하나면 `user_name`을 `userName`에 연결합니다. 후보가 여러 개면 SQL 별칭으로 구분하세요.
- `Long`, `String` 등 단순 타입을 지정하면 첫 번째 열의 값을 읽습니다. 정수로 변환할 때 소수부가 남거나 범위를 벗어나면 예외가 발생합니다.
- 직접 매핑하려면 `map { row -> User(row.get("id"), row.get("user_name"), row.getOrNull("email")) }`처럼 각 열을 읽으세요.
- `one()`은 결과가 없으면 `NoSuchElementException`을 일으킵니다. `oneOrNull()`은 이때 `null`을 반환합니다. 두 메서드 모두 결과가 두 행 이상이면 예외를 일으킵니다.

## 변경 {#modify-rows}

변경한 행 수는 `execute()`로 받고, 삽입한 행의 생성 키는 `executeReturningKey`로 받으세요.

```kotlin
val updated: Long = db.sql("update users set email = :email where id = :id")
    .bind("id", id).bindNullable("email", email)
    .execute()                                       // Number of affected rows

val id: Long = db.sql("insert into users(user_name) values (:name)")
    .bind("name", name)
    .executeReturningKey("id", Long::class)          // Generated key
```

## 트랜잭션 {#transactions}

함께 커밋해야 하는 작업을 `db.transactional` 블록에 넣으세요. Vaxcer는 `@Transactional` 어노테이션을 제공하지 않습니다.

```kotlin
suspend fun transfer(from: Long, to: Long, amount: Long) = db.transactional {
    require(amount > 0) { "Amount must be positive" }
    val debited = db.sql("update accounts set balance = balance - :amount where id = :id")
        .bind("amount", amount).bind("id", from).execute()
    check(debited == 1L) { "Source account not found" }

    val credited = db.sql("update accounts set balance = balance + :amount where id = :id")
        .bind("amount", amount).bind("id", to).execute()
    check(credited == 1L) { "Destination account not found" }
}
```

예제에서 `accounts.id`는 기본 키입니다. 계좌가 없으면 `UPDATE`의 변경 행 수는 0입니다. 이때 `check`가 예외를 던지므로 이미 바뀐 잔액도 롤백됩니다.

- 같은 `Database` 풀을 쓰는 클라이언트는 블록 안에서 연결 하나를 공유합니다. 블록에서 호출한 함수에도 트랜잭션이 이어집니다.
- 블록 밖으로 예외가 전파되면 트랜잭션을 롤백하고 호출한 쪽에 예외를 전달합니다.
- 커밋 도중 호출한 코루틴이 취소되면 커밋이 끝날 때까지 기다린 뒤 연결을 반환합니다. 성공한 커밋은 롤백하지 않습니다. 기본 설정에서는 대기 시간에 제한이 없습니다. [커밋 대기 시간 제한](#commit-timeout)
- 다른 풀에서 연 트랜잭션은 독립적으로 커밋하거나 롤백합니다.
- 격리 수준과 읽기 전용 여부는 `transactional(isolation = IsolationLevel.SERIALIZABLE, readOnly = true) { }`처럼 지정합니다. H2와 SQL Server에서는 읽기 전용으로 지정해도 쓰기를 막지 않습니다.
- 한 트랜잭션의 쿼리는 같은 연결에서 순서대로 실행하세요. 여러 코루틴에서 동시에 실행하지 마세요.

### 커밋 대기 시간 제한 {#commit-timeout}

DB나 네트워크가 응답하지 않으면 커밋이 끝나지 않을 수 있습니다. 대기 시간을 제한하려면 `commit-timeout`을 설정하세요. 기본값은 제한 없음입니다.

```toml
[vaxcer.data.datasource]
commit-timeout = "10s"
```

이 시간은 커밋에만 적용합니다. 연결을 얻거나 블록을 실행하는 시간은 포함하지 않습니다. DB가 제한 시간 안에 응답하지 않으면 `db.transactional`이 `UnknownCommitOutcomeException`을 던집니다. 이때 변경 사항이 저장됐는지는 알 수 없습니다. Vaxcer는 롤백하지 않고, 풀에서 빌린 연결을 폐기합니다. 제한 시간 전에 드라이버가 커밋 오류를 보고하면 그 오류를 그대로 전달합니다.

블록을 다시 실행하면 변경 사항이 두 번 반영될 수 있습니다. 트랜잭션에서 고유한 업무 키를 함께 저장하고, 재시도하기 전에 그 키를 조회하세요. 다음 예제의 `orders.request_id`에는 `UNIQUE` 제약 조건이 있습니다.

```kotlin
suspend fun place(requestId: String, item: String) {
    try {
        db.transactional {
            db.sql("insert into orders (request_id, item) values (:requestId, :item)")
                .bind("requestId", requestId).bind("item", item).execute()
        }
    } catch (e: UnknownCommitOutcomeException) {
        val saved = db.sql("select count(*) from orders where request_id = :requestId")
            .bind("requestId", requestId).mapTo<Long>().one()
        if (saved == 0L) throw e
    }
}
```

행이 있으면 커밋이 성공한 것입니다. 행이 없어도 커밋이 나중에 끝날 수 있습니다. 같은 키로 재시도하면 `UNIQUE` 제약 조건이 중복 저장을 막습니다.

이 설정은 `DatabaseClient`가 실행하는 커밋에 적용됩니다. Exposed, Komapper, MongoDB, `withTransactionConnection`을 호출한 쪽이 소유한 트랜잭션에는 적용되지 않습니다.

### 커밋 후 이벤트 리스너 {#after-commit-listeners}

`db.transactional` 블록에서 발행한 이벤트의 [`AFTER_COMMIT` 리스너](../guide/di#after-commit)는 커밋 직후에 시작합니다. `transactional`은 연결을 반환한 뒤 리스너가 끝날 때까지 기다리고 결과를 반환합니다. 리스너가 시작할 때는 아직 연결을 반환하기 전입니다.

- 롤백하거나 커밋이 실패하거나 [커밋 대기 시간을 넘기면](#commit-timeout) 리스너를 실행하지 않습니다.
- 바깥 트랜잭션에 합류한 `transactional`에서 발행한 이벤트는 바깥 트랜잭션이 커밋할 때 실행합니다. 다른 풀의 트랜잭션 안에서 바깥 트랜잭션에 다시 합류해도 같습니다.
- 다른 풀의 트랜잭션을 안에서 열면, 그 안에서 발행한 이벤트는 안쪽 트랜잭션이 커밋할 때 실행합니다.
- 리스너는 어느 트랜잭션도 이어받지 않습니다. 바깥에 어댑터 트랜잭션이 열려 있어도 리스너 안의 `db.transactional`과 `adapter.transaction`은 새 트랜잭션을 엽니다.
- 커밋한 뒤에는 연결 반환이 실패하거나 호출한 코루틴이 취소돼도 리스너를 실행합니다. 이때 `transactional`은 리스너를 기다리지 않고 예외를 던집니다.
- `db.transactional(connection)`은 호출한 쪽이 연결을 가진 채로 리스너를 기다립니다. 풀의 연결이 모두 사용 중이면 새 연결을 빌리는 리스너는 풀의 연결 대기 시간만큼 기다릴 수 있습니다.
- `db.withTransactionConnection`은 이벤트를 기록하지 않습니다. 그 안에서만 발행하면 `AFTER_COMMIT` 리스너를 건너뜁니다.

### R2DBC 연결 직접 사용 {#connections}

드라이버의 statement API나 세션 잠금이 필요하면 `db.withConnection { connection -> … }`으로 R2DBC 연결을 빌리세요. 트랜잭션 안에서는 그 트랜잭션의 연결을 받습니다. 커밋과 롤백은 바깥 `transactional` 블록에 맡기세요.

트랜잭션 밖에서 여러 작업에 같은 세션이 필요하면 콜백이 받은 `connection`으로 모든 작업을 실행하세요. 별도로 호출한 `db.sql`과 `db.transactional`은 풀에서 다른 연결을 빌릴 수 있습니다. 세션 잠금은 콜백 안에서 해제하세요. 콜백이 끝나면 프레임워크가 연결을 풀에 반환합니다. 연결 반납만 실패하면 `withConnection`이 그 예외를 던집니다. 콜백과 반납이 모두 실패하면 콜백 예외를 던지며, 그 예외의 `suppressed` 목록에 반납 오류가 들어갑니다.

빌린 세션에서 이름·위치 바인딩과 결과 매핑을 쓰려면 `db.sql(connection, sql)`을 호출하세요. 커밋, 롤백, 연결 반환은 소유자가 담당합니다. 쿼리를 순서대로 실행하고 콜백이 끝나기 전에 결과를 수집하세요.

세션 잠금을 유지하면서 스냅샷을 한 페이지씩 커밋하려면 `withConnection` 안에서 페이지마다 `db.transactional(connection) { … }`을 호출하세요. 처음에는 자동 커밋 상태인 연결을 전달하세요. 각 호출은 성공하면 커밋하고 실패하면 롤백합니다. 커밋 도중 코루틴이 취소되면 드라이버가 커밋을 마칠 때까지 기다립니다. 다음 페이지에서도 같은 연결을 사용할 수 있습니다. `UnknownCommitOutcomeException`이 발생하면 그 연결을 더 사용하지 마세요. `withConnection` 블록이 끝나면 Vaxcer가 연결을 폐기합니다. 직접 연 연결은 직접 폐기하세요. 이미 이 연결에서 실행 중인 Vaxcer 트랜잭션이 있으면 그 트랜잭션에 참여합니다.

외부 데이터 접근 라이브러리가 기존 R2DBC 연결을 받아 사용할 수 있다면, `db.transactional` 안에서 `withConnection`으로 받은 연결을 전달하세요. 외부 라이브러리도 그 연결에서 작업을 끝내고 커밋과 연결 반환을 Vaxcer에 맡겨야 합니다. 외부 라이브러리가 풀에서 새 연결을 열면 별도 트랜잭션으로 실행됩니다.

직접 어댑터를 만들 때는 외부 라이브러리가 이미 트랜잭션을 시작한 연결을 `db.withTransactionConnection(connection) { … }`에 전달할 수 있습니다. 이 블록의 Vaxcer 쿼리가 해당 연결을 사용합니다. 커밋, 롤백, 연결 반환은 외부 라이브러리가 담당합니다.

### ORM과 Vaxcer의 트랜잭션 공유 {#orm-transactions}

`adapter.transaction`을 바깥에서 시작하세요. 그 안에서 같은 풀의 `db.sql`, `db.table`, `db.transactional`은 ORM의 활성 연결을 사용합니다. 예외가 블록 밖으로 나오면 ORM이 양쪽 변경을 함께 롤백합니다. 한 연결에서는 쿼리를 순서대로 실행하세요.

```kotlin
exposed.transaction {
    val count = Books.selectAll().count()
    db.sql("insert into book_counts (total) values (:total)").bind("total", count).execute()
}
```

기존 `db.transactional` 안에서 다른 소유자의 어댑터 트랜잭션을 시작하면 예외가 발생합니다. 각 어댑터의 `database`로 원래 ORM API에 직접 접근할 수도 있습니다. 원래 API에서 별도의 트랜잭션을 열면 Vaxcer 쿼리가 자동으로 그 연결에 참여하지 않습니다.

#### 어댑터 트랜잭션의 커밋 후 리스너 {#orm-after-commit}

어댑터 트랜잭션 블록에서 발행한 이벤트의 [`AFTER_COMMIT` 리스너](../guide/di#after-commit)는 가장 바깥 어댑터 트랜잭션이 커밋한 뒤 실행합니다. `adapter.transaction`은 리스너가 끝날 때까지 기다린 뒤 결과를 반환합니다. 커밋은 ORM이 처리하므로, 커밋 도중 호출한 코루틴이 취소되면 커밋 결과를 알 수 없고 리스너도 실행하지 않습니다.

Exposed에서는 이벤트가 실제로 롤백된 범위를 따릅니다.

- `rollback()`을 호출하거나 블록이 롤백으로 끝나면, 그 롤백이 되돌린 쓰기와 함께 발행한 이벤트를 버립니다. `useNestedTransactions`가 `true`이면 안쪽 블록의 이벤트만 버립니다. 기본값 `false`에서는 안쪽 블록이 바깥 트랜잭션을 공유하므로, 그때까지 바깥 블록에서 발행한 이벤트도 함께 버립니다.
- 명시적 `commit()` 전에 발행한 이벤트는 블록이 이후 실패하거나 Exposed가 블록을 다시 실행해도 한 번 실행합니다.
- 가장 바깥 트랜잭션에서 `commit()`이나 `rollback()`을 직접 호출하면, Exposed는 그 뒤의 쓰기를 문장마다 바로 커밋합니다. 블록이 나중에 실패해도 이 쓰기는 남으므로, 그 뒤에 발행한 이벤트도 실행합니다. 이후 작업을 함께 롤백하려면 새 `exposed.transaction`으로 나누세요.

Komapper에서는 안쪽에서 합류한 `komapper.transaction`의 이벤트도 바깥 트랜잭션이 커밋할 때 실행합니다. rollback-only로 표시한 트랜잭션은 블록의 결과를 반환하지만 롤백하므로, 그 트랜잭션의 이벤트를 모두 버립니다.
