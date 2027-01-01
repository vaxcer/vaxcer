---
description: vaxcer-data의 테이블 매핑, SQL 바인딩, 결과 매핑, 트랜잭션 동작
---

# vaxcer-data API

`DatabaseClient`로 테이블을 읽고 쓰거나 SQL과 트랜잭션을 실행할 때 참고하세요. 의존성과 연결 설정은 [사용하는 데이터베이스의 가이드](../guide/data/rdb/)에서 확인하세요.

예제에서 import를 생략한 vaxcer 타입은 `org.vaxcer.data` 패키지에 있습니다. `@Repository`는 `org.vaxcer.core` 패키지에 있습니다.

## 데이터 클래스로 CRUD {#table-mapping}

`db.table()`에 테이블 이름과 기본 키 프로퍼티를 전달하고, 반환값을 저장소의 프로퍼티에 보관하세요. 예제의 `books.id`는 데이터베이스가 생성하는 기본 키입니다.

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

주 생성자의 프로퍼티 하나가 열 하나에 대응합니다. 예를 들어 `displayName`의 기본 열 이름은 `display_name`입니다. 열 이름이 다르면 `db.table("catalog.books", Book::id, columns = mapOf(Book::displayName to "title"))`처럼 지정하세요. 테이블 이름의 점은 스키마와 테이블 이름을 구분합니다.

복합 기본 키는 `primaryKey`에 프로퍼티 목록으로 전달하세요. 복합 키 테이블에서 사용할 수 있는 함수는 [쓰기](#writes)와 [조회](#filtering)의 표에서 확인하세요.

테이블과 제약 조건은 앱이 사용하는 마이그레이션으로 만드세요. 네이티브 이미지에서는 리플렉션으로만 접근하는 모델의 주 생성자와 프로퍼티를 리플렉션 메타데이터에 등록해야 합니다. [네이티브 이미지](../guide/native-image)

### 쓰기와 반환값 {#writes}

| 함수 | 기본 키 | 동작 | 반환값 |
| --- | --- | --- | --- |
| `insert(entity)` | 단일 | ID가 있으면 그 값을 저장합니다. ID가 `null`이면 데이터베이스가 키를 생성합니다. | 저장한 행의 ID |
| `insert { set(…) }` | 단일, 복합 | 지정한 열만 저장합니다. 생략한 열에는 데이터베이스의 기본값이 적용됩니다. | 변경한 행 수 |
| `update(entity)` | 단일 | ID가 같은 행에서 키를 제외한 매핑 열을 모두 수정합니다. `null`도 저장합니다. | 변경한 행 수 |
| `updateById(id, property, value)` | 단일 | 열 하나만 수정합니다. | 변경한 행 수 |
| `deleteById(id)` | 단일 | ID가 같은 행을 삭제합니다. | 변경한 행 수 |
| `deleteByKey { set(…) }` | 단일, 복합 | 키가 같은 행을 삭제합니다. 각 키 프로퍼티를 한 번씩 지정해야 합니다. | 변경한 행 수 |
| `upsertReturning(update) { set(…) }` | 단일, 복합 | 행을 추가합니다. 키가 중복되면 `update`에 지정한 열을 수정합니다. PostgreSQL에서만 사용할 수 있습니다. [복합 키 upsert](../guide/data/postgresql/vaxcer#upsert) | 저장된 행 |

변경한 행 수는 드라이버가 보고한 값입니다. `insert`에서 키가 중복되면 데이터베이스 오류가 발생하고 기존 행은 바뀌지 않습니다. ID를 채운 객체가 필요하면 `insert`가 반환한 ID로 `book.copy(id = id)`를 호출하세요.

다음 예제는 `project_id`와 `name`을 복합 기본 키로 사용합니다. [예제 테이블을 만드는 SQL](../guide/data/flyway#migration-script)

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

### 조회와 정렬 {#filtering}

| 함수 | 기본 키 | 읽는 행 | 반환값 |
| --- | --- | --- | --- |
| `findById(id)` | 단일 | ID가 같은 행 | `T?` |
| `findAll()` | 단일, 복합 | 모든 행 | `Flow<T>` |
| `findBy(property, value)` | 단일, 복합 | 열의 값이 같은 행 | `Flow<T>` |
| `find { }` | 단일, 복합 | 블록의 조건과 일치하는 행 | `Flow<T>` |
| [`slice(request) { }`](#pagination) | 단일, 복합 | 한 페이지 | `Slice<T>` |
| [`page(request) { }`](#pagination) | 단일, 복합 | 한 페이지와 전체 개수 | `Page<T>` |
| `count { }` | 단일 | 조건과 일치하는 행 수 | `Long` |
| [`countBy(property) { }`](#aggregates) | 단일 | 열 값별 행 수 | `Flow<GroupCount<V>>` |
| [`innerJoin`, `leftJoin`](#joins) | 단일 | 두 테이블의 행 쌍 | `Flow<Pair<L, R>>`, `Flow<Pair<L, R?>>` |

- 여러 `where` 조건은 `AND`로 묶습니다. 값이 `null`이면 `IS NULL`로 비교합니다.
- `orderBy`는 호출한 순서대로 적용합니다. 내림차순은 `SortOrder.DESC`로 지정하세요.
- `limit`을 쓰면 정렬 조건 끝에 빠진 기본 키 열을 추가합니다. 다른 정렬값이 같은 행도 순서가 정해집니다.
- `Flow`를 트랜잭션 안에서 읽으려면 트랜잭션 블록 안에서 수집하세요.

### 페이지 단위 조회 {#pagination}

다음 페이지가 있는지만 확인하려면 `slice`를 사용하세요. [컨트롤러가 받은 요청](../guide/controllers#pagination)을 전달하거나 `PageRequest(page = 1, size = 10)`처럼 직접 생성하세요. 첫 페이지 번호는 0입니다.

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

`Slice`의 `content`에는 최대 `size`개의 행이 들어갑니다. 쿼리는 한 행을 더 읽어 `hasNext`를 정하며, 전체 개수는 세지 않습니다.

전체 개수가 필요하면 같은 블록으로 `books.page(request)`를 호출하세요. `Page`에는 `totalElements`와 `totalPages`도 들어 있습니다. 개수는 같은 조건의 별도 쿼리로 세므로, 두 쿼리 사이에 데이터가 바뀌면 `content`와 맞지 않을 수 있습니다. 같은 시점의 데이터를 읽어야 하면 적절한 격리 수준의 트랜잭션을 사용하세요.

두 함수의 블록에서 `limit`을 호출하면 예외가 발생합니다. 행을 잠그는 `slice`는 추가로 읽는 행도 잠글 수 있습니다.

### 행 잠금 {#row-locks}

행을 잠그는 조회는 `db.transactional` 안에서 수집하세요. 변경할 행에는 `forUpdate()`를, 여러 트랜잭션이 함께 잠가도 되는 행에는 `forShare()`를 호출하세요. 트랜잭션이 끝나면 데이터베이스가 잠금을 해제합니다.

```kotlin
db.transactional {
    val book = books.find {
        where(Book::id, id)
        forUpdate()
    }.single()
    books.update(book.copy(displayName = newName))
}
```

트랜잭션 밖에서 수집하면 `IllegalStateException`이 발생합니다. 데이터베이스마다 사용하는 잠금은 [데이터베이스별 지원 범위](#database-support)에서 확인하세요.

### 복합 조건과 집계 {#aggregates}

다음 예제는 부제가 있는 책 중에서 이름이 `Kotlin`으로 시작하거나 수량이 10 이상인 주문 행이 있는 책을 찾습니다. `count`와 `find`에 같은 조건을 사용합니다.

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

조건은 `allOf`, `anyOf`, `not`으로 중첩하세요. 조건이 없는 블록을 전달하면 예외가 발생합니다. 값 목록은 `whereIn(Book::id, ids)`로 전달하세요. 빈 목록은 어떤 행과도 일치하지 않습니다. 목록에 `null`이 있으면 SQL `NULL`인 행도 일치합니다. 서브쿼리에는 같은 풀을 쓰는 단일 키 테이블을 전달해야 합니다.

열 값별 행 수는 `countBy`로 조회합니다. 다음 예제는 수량이 10 이상인 주문 행을 책별로 세고, 그런 행이 3개 이상인 책을 반환합니다.

```kotlin
import org.vaxcer.data.countBy

val frequent = lines.countBy(OrderLine::bookId, minimumCount = 3) {
    where(OrderLine::quantity, Comparison.GE, 10)
}.toList()
```

결과의 `value`는 열의 값이고, `count`는 그 값을 가진 행 수(`Long`)입니다. 열이 `null`을 허용하면 SQL `NULL`도 하나의 그룹입니다. `minimumCount`의 기본값은 1입니다. 결과 순서는 데이터베이스가 정합니다.

### 두 테이블 조인 {#joins}

`innerJoin`과 `leftJoin`에 상대 테이블과 양쪽의 프로퍼티를 전달하세요. 두 테이블은 같은 풀을 사용해야 하고, 비교하는 두 열은 타입이 같아야 합니다. 자기 조인을 하려면 같은 테이블을 양쪽에 전달하세요.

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

각 테이블에 필터를 적용한 뒤 조인합니다. 위 `leftJoin`에서 이름이 `Kotlin`으로 시작하는 책에 수량이 10 이상인 주문 행이 없으면 결과는 `book to null`입니다. 그런 주문 행이 두 개이면 같은 책이 두 번 나옵니다.

`limit`과 `offset`은 조인한 행에 적용됩니다. `limit`을 쓰면 정렬 조건 끝에 양쪽 기본 키를 추가합니다.

세 테이블 이상을 조인하거나 공통 테이블 식(CTE)을 쓰려면 SQL을 직접 작성하고 `rowMapper`로 결과를 매핑하세요. 결과 열의 이름은 프로퍼티 이름이나 snake_case 이름이어야 합니다. `columns`로 이름을 바꾼 열에는 SQL 별칭을 지정하세요.

```kotlin
val orderedBooks = db.sql("""
    SELECT DISTINCT b.id, b.display_name, b.subtitle
    FROM books b JOIN order_lines l ON l.book_id = b.id
    WHERE l.quantity >= :minimum
""").bind("minimum", 10).map(books.rowMapper).list()
```

### JSON 열 {#json}

`SqlJson`은 직렬화된 JSON 문서 하나를 나타냅니다. 프로퍼티, SQL 파라미터, 결과 타입으로 사용하세요. Kotlin `null`은 SQL `NULL`이고, `SqlJson("null")`은 JSON `null`입니다. JSON 문법은 데이터베이스의 JSON 열이 검사합니다.

```kotlin
data class Event(val id: Long?, val payload: SqlJson?)

val events = db.table("events", Event::id)
val id = events.insert(Event(null, SqlJson("""{"user":{"name":"Ada"}}""")))
val matches = events.find { whereJsonText(Event::payload, listOf("user", "name"), "Ada") }.toList()
val document = db.sql("select payload from events where id = :id")
    .bind("id", id).mapTo<SqlJson>().one()
```

`whereJsonText`는 객체 키 경로에 있는 JSON 문자열을 비교합니다. `listOf("a.b")`는 점이 들어간 키 하나입니다. 숫자, JSON `null`, 없는 키는 일치하지 않습니다. 이 함수는 PostgreSQL, MySQL, MariaDB에서만 사용할 수 있습니다. 다른 데이터베이스를 쓰거나 배열 인덱스로 비교하려면 SQL을 직접 작성하세요.

JSON 열을 데이터 클래스나 `List<Tag>` 같은 제네릭 타입에 매핑하려면 `json` 확장 함수를 사용하세요. `Tag`를 선언한 모듈에는 [직렬화 플러그인](../guide/json)을 적용하세요. `Article`에는 `@Serializable`이 필요 없습니다.

```kotlin
import kotlinx.serialization.Serializable
import org.vaxcer.data.json.json

@Serializable
data class Tag(val name: String)
data class Article(val id: Long?, val tags: List<Tag>?)

val articles = db.table("articles", Article::id) { json(Article::tags) }
val id = articles.insert(Article(null, listOf(Tag("release"))))
val tags: List<Tag>? = articles.findById(id)?.tags
```

`Json` 설정을 바꾸려면 `json(Article::tags, format)`처럼 `Json` 인스턴스를 전달하세요. 다른 라이브러리를 쓰려면 `json(property, encode, decode)`에 변환 함수를 전달하세요. 이 변환은 테이블의 쓰기와 조회, `rowMapper`에 적용됩니다.

객체 프로퍼티가 `null`을 허용하면 SQL `NULL`과 JSON `null` 모두 Kotlin `null`이 됩니다. 두 값을 구분하려면 프로퍼티를 `SqlJson?`으로 선언하세요.

### 데이터베이스별 지원 범위 {#database-support}

다음 함수는 데이터베이스에 따라 동작이 다릅니다. 지원하지 않는 함수를 호출하면 `IllegalArgumentException`이 발생합니다.

| 함수 | PostgreSQL | MySQL, MariaDB | H2 | SQL Server | Oracle |
| --- | --- | --- | --- | --- | --- |
| `forUpdate` | `FOR UPDATE` | `FOR UPDATE` | `FOR UPDATE` | `WITH (UPDLOCK, ROWLOCK)` | `FOR UPDATE`. `limit`, `slice`, `page`와 함께 쓸 수 없음 |
| `forShare` | `FOR SHARE` | `LOCK IN SHARE MODE` | 지원하지 않음 | `WITH (REPEATABLEREAD, ROWLOCK)` | 지원하지 않음 |
| `whereJsonText` | 지원 | 지원 | 지원하지 않음 | 지원하지 않음 | 지원하지 않음 |
| `upsertReturning` | 지원 | 지원하지 않음 | 지원하지 않음 | 지원하지 않음 | 지원하지 않음 |
| `transactional(readOnly = true)` | 쓰기를 막음 | 쓰기를 막음 | 쓰기를 막지 않음 | 쓰기를 막지 않음 | 쓰기를 막음 |

[H2](../guide/data/h2#differences), [SQL Server](../guide/data/sqlserver#differences), [Oracle](../guide/data/oracle#differences)의 그 밖의 차이는 각 가이드에서 확인하세요.

## SQL로 조회 {#sql}

`db.sql()`에 SQL을 전달하고, 파라미터를 바인딩한 뒤 결과를 매핑하세요.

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

인터페이스에 쿼리를 선언하고 구현을 생성하려면 [SQL 저장소](../guide/data/sql-repositories){#sql-repository}를 사용하세요.

### 파라미터 바인딩 {#bindings}

SQL에 `:id`를 쓰고 `.bind("id", id)`로 값을 전달하세요. 드라이버의 `$1`이나 `?`를 쓰면 [위치로 바인딩](#indexed-bindings)하세요.

- `null`은 `bindNull("email", String::class)`나 `bindNullable("email", value)`로 바인딩하세요.
- `Collection`이나 `Array`를 이름으로 바인딩하면 `(:ids)` 자리에 원소 수만큼 파라미터를 넣습니다. 비어 있거나 `null` 원소가 있으면 예외가 발생합니다.
- enum은 상수 이름으로 바인딩합니다. 컬렉션의 원소도 같습니다.
- vaxcer는 `:name`을 PostgreSQL에서는 `$1`, SQL Server에서는 `@p0`, 다른 데이터베이스에서는 `?`로 바꿉니다. 문자열과 주석 안의 `:name`은 바꾸지 않습니다. 문자열 안의 역슬래시는 각 데이터베이스의 기본 설정에 따라 해석합니다.
  - PostgreSQL에서는 달러 인용 문자열(`$$...$$`, `$tag$...$tag$`), 중첩 주석, `::` 캐스트를 인식합니다.
  - MySQL과 MariaDB에서는 `#` 뒤의 줄 주석을 건너뜁니다. MySQL 드라이버는 연속된 `--`를 주석으로 읽으므로 음수를 뺄 때는 `3 - -:value`처럼 쓰세요.
  - H2에서는 `$$...$$` 문자열, `//` 주석, 중첩 주석을 인식합니다. SQL Server에서는 `[...]` 식별자와 중첩 주석을, Oracle에서는 `q'[...]'` 문자열을 인식합니다.

### 위치 바인딩 {#indexed-bindings}

드라이버의 파라미터 표기를 그대로 쓴 SQL에는 0부터 시작하는 인덱스로 값을 바인딩하세요.

- PostgreSQL의 `$1`은 인덱스 `0`입니다. 같은 번호를 여러 번 써도 한 번만 바인딩하세요.
- MySQL, MariaDB, H2, Oracle에서는 `?`가 SQL에 나온 순서를 따릅니다.
- SQL Server에서는 `@p0` 같은 이름이 SQL에 나온 순서를 따릅니다.

```kotlin
db.sql("UPDATE users SET email = $1 WHERE id = $2")
    .bindNullable(0, email)
    .bind(1, id)
    .execute()
```

한 쿼리에서 위치 바인딩과 이름 바인딩을 함께 쓰면 예외가 발생합니다. 위치로 바인딩한 배열은 원소로 나누지 않고 값 하나로 전달하므로, SQL 배열에는 위치 바인딩을 사용하세요. `null`은 `bindNull(0, String::class)`로도 바인딩할 수 있습니다.

위치로 바인딩한 `SqlJson`은 문자열로 전달됩니다. PostgreSQL의 JSONB 열에 쓰려면 SQL에 `$1::jsonb`처럼 캐스트를 지정하세요.

### 결과 매핑 {#results}

- `mapTo<T>()`에 데이터 클래스를 지정하면 주 생성자의 파라미터와 이름이 같은 결과 열을 찾습니다. 없으면 대소문자와 `_`를 무시하고 찾으므로 `user_name`은 `userName`에 매핑됩니다. 이때 후보가 여러 개면 예외가 발생하므로 SQL 별칭으로 구분하세요.
- 일치하는 열이 없으면 파라미터의 기본값을 사용합니다. 기본값이 없고 `null`을 허용하면 `null`을 넣습니다. 둘 다 아니면 예외가 발생합니다.
- `Long`, `String` 같은 단순 타입을 지정하면 첫 번째 열을 읽습니다. 정수로 변환할 때 소수부가 남거나 범위를 벗어나면 예외가 발생합니다.
- 직접 매핑하려면 `map { row -> User(row.get("id"), row.get("user_name"), row.getOrNull("email")) }`처럼 각 열을 읽으세요.

결과를 받는 함수는 행 수에 맞게 고르세요.

| 함수 | 결과가 0행일 때 | 결과가 여러 행일 때 |
| --- | --- | --- |
| `one()` | `NoSuchElementException` | `IllegalStateException` |
| `oneOrNull()` | `null` | `IllegalStateException` |
| `list()` | 빈 목록 | 전체 행 |
| `flow()` | 값을 보내지 않고 종료 | 한 행씩 전달. 수집할 때마다 쿼리를 실행 |

## SQL로 변경 {#modify-rows}

`execute()`는 변경한 행 수를 반환하고, `executeReturningKey`는 `INSERT`에서 데이터베이스가 생성한 키를 반환합니다.

```kotlin
val updated: Long = db.sql("update users set email = :email where id = :id")
    .bind("id", id).bindNullable("email", email)
    .execute()                                       // Number of affected rows

val id: Long = db.sql("insert into users(user_name) values (:name)")
    .bind("name", name)
    .executeReturningKey("id", Long::class)          // Generated key
```

## 트랜잭션 {#transactions}

함께 커밋해야 하는 작업을 `db.transactional` 블록에 넣으세요. `@Transactional` 어노테이션은 제공하지 않습니다.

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

예제에서 `accounts.id`는 기본 키입니다. 계좌가 없으면 `UPDATE`가 변경한 행 수는 0입니다. 이때 `check`에서 예외가 발생하고 이미 바뀐 잔액도 롤백됩니다.

- 예외가 블록 밖으로 나오면 vaxcer가 트랜잭션을 롤백하고 그 예외를 호출한 쪽에 전달합니다.
- 같은 풀을 쓰는 클라이언트는 블록 안에서 연결 하나를 공유합니다. 블록에서 호출한 함수도 같은 트랜잭션에 참여합니다.
- 한 트랜잭션의 쿼리는 순서대로 실행하세요. 여러 코루틴에서 동시에 실행하지 마세요.
- 다른 풀에서 연 트랜잭션은 따로 커밋하거나 롤백합니다.
- 격리 수준과 읽기 전용 여부는 `transactional(isolation = TransactionIsolation.SERIALIZABLE, readOnly = true) { }`처럼 지정합니다. `TransactionIsolation`의 값은 `READ_UNCOMMITTED`, `READ_COMMITTED`, `REPEATABLE_READ`, `SERIALIZABLE`입니다. [읽기 전용을 지원하는 데이터베이스](#database-support)
- 현재 코루틴이 이 데이터베이스의 트랜잭션 안에서 실행 중인지는 `db.isInTransaction()`으로 확인합니다.

### 취소와 롤백 {#cancellation}

호출한 코루틴이 취소됐을 때의 동작은 트랜잭션을 연 함수에 따라 다릅니다.

| 상황 | `db.transactional` | `exposed.transaction` | `komapper.transaction` |
| --- | --- | --- | --- |
| 연결을 기다리는 중 취소 | 바로 끝남 | 연결을 얻거나 `pool.max-acquire-time`이 지난 뒤 끝남 | 바로 끝남 |
| 블록 실행 중 취소 | 롤백한 뒤 끝남 | 롤백한 뒤 끝남 | 롤백한 뒤 끝남 |
| 롤백을 기다리는 시간 | 최대 5초 | 제한 없음 | 제한 없음 |
| 커밋 도중 취소 | 커밋이 끝날 때까지 기다림 | 커밋 결과를 알 수 없음 | 커밋이 끝날 때까지 기다림 |
| [`commit-timeout`](#commit-timeout) | 적용 | 적용하지 않음 | 적용하지 않음 |
| 커밋 도중 취소된 뒤의 `AFTER_COMMIT` 리스너 | 커밋이 성공하면 실행 | 실행하지 않음 | 커밋이 성공하면 실행 |

- 커밋 도중 취소되면 커밋이 성공해도 호출은 `CancellationException`으로 끝날 수 있습니다. 취소 예외만으로 롤백됐다고 판단하지 마세요.
- `db.transactional`의 롤백이 5초 안에 끝나지 않으면 vaxcer가 연결을 폐기하고 원래 예외를 전달합니다. 연결이 닫히면 데이터베이스가 트랜잭션을 종료합니다.
- 트랜잭션 밖에서 `db.sql`로 실행한 쿼리가 `withTimeout`이나 `Flow` 수집 중 발생한 예외로 중간에 멈추면, 데이터베이스가 응답할 때까지 그 연결을 재사용하지 않습니다. 5초 안에 응답이 없으면 연결을 폐기합니다.

### 커밋 대기 시간 제한 {#commit-timeout}

데이터베이스나 네트워크가 응답하지 않으면 커밋이 끝나지 않을 수 있습니다. 대기 시간을 제한하려면 `commit-timeout`을 설정하세요. 기본으로는 제한이 없습니다.

```toml
[vaxcer.data.datasource]
commit-timeout = "10s"
```

이 시간은 커밋에만 적용됩니다. 연결을 얻거나 블록을 실행하는 시간은 포함하지 않습니다. 데이터베이스가 제한 시간 안에 응답하지 않으면 `db.transactional`에서 `UnknownCommitOutcomeException`이 발생합니다. 이때 변경 사항이 저장됐는지는 알 수 없습니다. vaxcer는 롤백하지 않고 풀에서 빌린 연결을 폐기합니다. 제한 시간 전에 드라이버가 커밋 오류를 보고하면 그 오류를 그대로 전달합니다.

이 설정은 `DatabaseClient`가 실행하는 커밋에 적용됩니다. Exposed, Komapper, MongoDB의 트랜잭션과 `withR2dbcTransaction`에 전달한 트랜잭션에는 적용되지 않습니다.

블록을 다시 실행하면 변경 사항이 두 번 반영될 수 있습니다. 트랜잭션에서 고유한 업무 키를 함께 저장하고, 재시도하기 전에 그 키를 조회하세요. 다음 예제의 `orders.request_id`에는 `UNIQUE` 제약 조건이 있습니다.

```kotlin
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

suspend fun place(requestId: String, item: String) {
    try {
        db.transactional {
            db.sql("insert into orders (request_id, item) values (:requestId, :item)")
                .bind("requestId", requestId).bind("item", item).execute()
        }
    } catch (e: UnknownCommitOutcomeException) {
        val saved = withTimeoutOrNull(5.seconds) {
            db.sql("select count(*) from orders where request_id = :requestId")
                .bind("requestId", requestId).mapTo<Long>().one()
        }
        if (saved != 1L) throw e
    }
}
```

행이 있으면 커밋이 성공한 것입니다. 행이 없어도 커밋이 나중에 끝날 수 있으므로 같은 키로 재시도하세요. 그러면 `UNIQUE` 제약 조건이 중복 저장을 막습니다.

`commit-timeout`은 이 조회에 적용되지 않으므로 예제는 `withTimeoutOrNull`로 시간을 따로 제한합니다. 조회도 시간 안에 끝나지 않으면 커밋 결과는 여전히 알 수 없습니다.

### 커밋 후 이벤트 리스너 {#after-commit-listeners}

`db.transactional` 블록에서 발행한 이벤트의 [`AFTER_COMMIT` 리스너](../guide/di#after-commit)는 커밋 직후, 연결을 반환하기 전에 시작합니다. `transactional`은 연결을 반환하고 리스너가 끝날 때까지 기다린 뒤 결과를 반환합니다.

- 롤백하거나 커밋이 실패하거나 [커밋 대기 시간을 넘기면](#commit-timeout) 리스너를 실행하지 않습니다.
- 커밋한 뒤 연결 반환이 실패하거나 호출한 코루틴이 취소되면 `transactional`은 리스너를 기다리지 않고 예외로 끝납니다. 리스너는 계속 실행합니다.
- 바깥 트랜잭션에 합류한 `transactional`에서 발행한 이벤트의 리스너는 바깥 트랜잭션이 커밋할 때 실행합니다. 다른 풀의 트랜잭션 안에서 다시 합류해도 같습니다.
- 블록 안에서 다른 풀의 트랜잭션을 열면, 그 안에서 발행한 이벤트의 리스너는 안쪽 트랜잭션이 커밋할 때 실행합니다.
- 리스너는 호출한 쪽의 트랜잭션에 참여하지 않습니다. 리스너 안의 `db.transactional`과 `adapter.transaction`은 새 트랜잭션을 엽니다.
- `session.transactional`은 [세션](#connections)이 연결을 가진 채로 리스너를 기다립니다. 풀의 연결이 모두 사용 중이면, 연결을 빌리는 리스너는 `pool.max-acquire-time`까지 기다릴 수 있습니다.
- `db.withR2dbcTransaction`은 이벤트를 기록하지 않습니다. 이 블록에서만 발행한 이벤트의 `AFTER_COMMIT` 리스너는 실행하지 않습니다.

### 한 연결을 사용하는 세션 {#connections}

세션 잠금을 유지할 때처럼 여러 쿼리에 같은 연결이 필요하면 `db.withSession { session -> … }`을 사용하세요. 세션은 풀에서 연결 하나를 빌리고 블록이 끝나면 반환합니다. 다음 함수는 사용하는 연결과 커밋하는 시점이 다릅니다.

| 함수 | 사용하는 연결 | 커밋이나 롤백 |
| --- | --- | --- |
| `db.transactional { }` | 풀에서 빌린 연결 | 블록이 끝날 때 |
| `session.sql(sql)` | 세션의 연결 | 쿼리마다. 트랜잭션 안에서는 바깥 `transactional`이 끝날 때 |
| `session.transactional { }` | 세션의 연결 | 블록이 끝날 때. 중첩해 호출하면 바깥 `transactional`이 끝날 때 |

트랜잭션 안에서 연 세션은 그 트랜잭션의 연결을 사용합니다. 세션에서 실행한 쿼리는 바깥 트랜잭션과 함께 커밋되거나 롤백됩니다.

세션을 사용할 때는 다음을 지키세요.

- 같은 연결이 필요한 작업은 모두 `session.sql`과 `session.transactional`로 실행하세요. `session.transactional` 안에서는 `db.sql`도 세션의 연결을 사용합니다. 트랜잭션 밖에서 `db.sql`이나 `db.transactional`을 호출하면 다른 연결을 빌릴 수 있습니다.
- 쿼리는 순서대로 실행하고, 블록이 끝나기 전에 결과를 수집하세요. 세션 잠금도 블록 안에서 해제하세요. 블록이 끝난 뒤 세션이나 세션에서 만든 쿼리를 사용하면 `IllegalStateException`이 발생합니다.
- SQL로 직접 시작한 트랜잭션은 블록 안에서 커밋하세요. 블록이 끝날 때 열려 있는 트랜잭션은 vaxcer가 롤백합니다.

블록 안에서 쿼리의 시간 초과를 처리하면, vaxcer는 데이터베이스가 응답한 뒤에 연결을 풀에 반환합니다. 5초 안에 응답이 없으면 연결을 폐기합니다.

연결 반환만 실패하면 `withSession`에서 그 예외가 발생합니다. 블록과 반환이 모두 실패하면 블록의 예외가 발생하고, 반환 오류는 그 예외의 `suppressed` 목록에 들어갑니다.

### 한 연결의 연속 트랜잭션 {#session-transactions}

세션 잠금을 유지하면서 한 페이지씩 커밋하려면 `withSession` 안에서 페이지마다 `session.transactional { … }`을 호출하세요. 각 호출은 성공하면 커밋하고 실패하면 롤백합니다. 실패를 블록 안에서 처리하면 세션을 계속 사용할 수 있습니다. 중첩해 호출하면 실행 중인 트랜잭션에 합류합니다.

커밋하는 도중 취소돼도 데이터베이스의 응답을 기다립니다. 이 시간에는 [`commit-timeout`](#commit-timeout)이 적용됩니다.

다음 경우에는 연결의 상태를 알 수 없으므로 세션을 더 사용할 수 없습니다. 이후의 호출에서는 `IllegalStateException`이 발생하고, 블록이 끝나면 vaxcer가 연결을 폐기합니다. 작업을 계속하려면 새 세션을 여세요.

- `UnknownCommitOutcomeException`이 발생한 경우
- 트랜잭션이 시작되기를 기다리는 동안 호출이 취소되거나 시간을 초과한 경우
- 롤백이나 자동 커밋 복원이 5초 안에 끝나지 않은 경우. `R2dbcTimeoutException`이 원래 예외의 `suppressed` 목록에 들어갑니다. 이미 커밋했다면 `session.transactional`에서 `R2dbcTimeoutException`이 발생합니다.

### 다른 R2DBC 라이브러리와 연결 공유 {#external-connections}

`org.vaxcer.data.r2dbc` 패키지의 확장은 트랜잭션이나 연결 풀을 다른 R2DBC 라이브러리와 함께 사용할 때만 import하세요. 그 밖의 작업에는 `db.sql`과 [세션](#connections)을 사용하세요.

| 확장 | 설명 | 연결을 닫는 쪽 |
| --- | --- | --- |
| `db.currentR2dbcConnection()` | 현재 트랜잭션의 연결을 반환합니다. 트랜잭션이 없으면 `null`을 반환합니다. | vaxcer |
| `db.withR2dbcTransaction(connection) { }` | 라이브러리가 트랜잭션을 시작한 연결에서 블록의 vaxcer 쿼리를 실행합니다. | 라이브러리 |
| `db.database.r2dbcConnectionFactory` | vaxcer의 연결 풀입니다. 여기서 연 연결은 vaxcer의 트랜잭션에 참여하지 않습니다. | 연결을 연 쪽 |

vaxcer가 시작한 트랜잭션에 라이브러리의 작업을 넣으려면 `db.transactional` 안에서 `db.currentR2dbcConnection()`이 반환한 연결을 전달하세요. 라이브러리는 그 연결에서 작업을 끝내야 하고, 커밋하거나 연결을 닫지 않아야 합니다. 라이브러리가 풀에서 새 연결을 열면 별도 트랜잭션으로 실행됩니다.

라이브러리가 트랜잭션을 시작한다면 그 연결을 `db.withR2dbcTransaction(connection) { … }`에 전달하세요. 블록 안의 vaxcer 쿼리가 같은 연결을 사용합니다. 커밋, 롤백, 연결 반환은 라이브러리가 맡습니다.

vaxcer는 `r2dbcConnectionFactory`에서 연 연결의 쿼리를 추적하지 않습니다. 취소한 쿼리가 끝나기 전에 연결을 닫으면 풀이 그 연결을 다시 사용할 수 있습니다.

### ORM과 vaxcer의 트랜잭션 공유 {#orm-transactions}

[Exposed](../guide/data/postgresql/exposed)나 [Komapper](../guide/data/postgresql/komapper)와 함께 커밋하려면 어댑터의 `transaction`을 바깥에서 시작하세요. 그 안에서 같은 풀의 `db.sql`, `db.table`, `db.transactional`은 ORM의 연결을 사용합니다. 예외가 블록 밖으로 나오면 ORM이 양쪽의 변경을 함께 롤백합니다. 쿼리는 순서대로 실행하세요.

```kotlin
exposed.transaction {
    val count = Books.selectAll().count()
    db.sql("insert into book_counts (total) values (:total)").bind("total", count).execute()
}
```

`db.transactional`을 바깥에서 시작하고 그 안에서 어댑터의 `transaction`을 호출하면 `IllegalStateException`이 발생합니다. 어댑터의 `database`로 별도 트랜잭션을 열면 vaxcer 쿼리는 그 트랜잭션에 참여하지 않습니다.

[취소와 롤백](#cancellation)에서 두 어댑터의 취소 동작을 확인하세요.

### 어댑터 트랜잭션의 커밋 후 리스너 {#orm-after-commit}

어댑터 트랜잭션에서 발행한 이벤트의 [`AFTER_COMMIT` 리스너](../guide/di#after-commit)는 가장 바깥 어댑터 트랜잭션이 커밋한 뒤 실행합니다. `transaction`은 리스너가 끝날 때까지 기다린 뒤 결과를 반환합니다.

Exposed에서는 롤백한 범위에 따라 이벤트를 버리거나 유지합니다.

- `rollback()`을 호출하거나 블록이 롤백으로 끝나면, 롤백한 쓰기와 함께 발행한 이벤트를 버립니다. `useNestedTransactions`가 `true`이면 안쪽 블록의 이벤트만 버립니다. 기본값 `false`에서는 안쪽 블록이 바깥 트랜잭션을 공유하므로, 그때까지 바깥 블록에서 발행한 이벤트도 버립니다.
- `commit()`을 직접 호출하기 전에 발행한 이벤트의 리스너는 한 번 실행합니다. 블록이 나중에 실패하거나 Exposed가 블록을 다시 실행해도 같습니다.
- 가장 바깥 트랜잭션에서 `commit()`이나 `rollback()`을 직접 호출하면, Exposed는 그 뒤의 쓰기를 문장마다 바로 커밋합니다. 블록이 나중에 실패해도 이 쓰기는 남고, 그 뒤에 발행한 이벤트의 리스너도 실행합니다. 이후 작업을 함께 롤백하려면 새 `exposed.transaction`에서 실행하세요.

Komapper에서는 rollback-only로 표시한 트랜잭션이 블록의 결과를 반환하지만 롤백합니다. 이 트랜잭션의 이벤트는 모두 버립니다.
