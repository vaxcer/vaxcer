package org.vaxcer.data

import io.mockk.every
import io.mockk.mockk
import org.vaxcer.data.r2dbc.withR2dbcTransaction
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class TableMappingTest {
    private data class Book(val title: String, val bookId: Long?, val ISBNCode: String?) {
        val label get() = title.uppercase()
    }

    private data class Subscription(val accountId: Long, val channelId: Long, val settings: SqlJson, val changedAt: Long)

    @Test
    fun `plain inserts include only assigned columns and use default row syntax for no assignments`() {
        for (dialect in Dialect.entries) {
            val mapping = TableMapping(dialect, "books", Book::class, Book::bookId, mapOf(Book::ISBNCode to "isbn"))
            val values = InsertValues(mapping)
            assertEquals(defaultRow(dialect, "books", "book_id"), values.sql())
            values.set(Book::ISBNCode, null)
            assertEquals(dialect.quoted("INSERT INTO |books| (|isbn|) VALUES (:p2)"), values.sql())
        }
    }

    private fun defaultRow(dialect: Dialect, table: String, key: String) = dialect.quoted(when (dialect) {
        Dialect.MYSQL, Dialect.MARIADB -> "INSERT INTO |$table| () VALUES ()"
        Dialect.ORACLE -> "INSERT INTO |$table| (|$key|) VALUES (DEFAULT)"
        else -> "INSERT INTO |$table| DEFAULT VALUES"
    })

    @Test
    fun `delete keys accept each mapped key exactly once in any order`() {
        val mapping = TableMapping(Dialect.POSTGRESQL, "subscriptions", Subscription::class,
            listOf(Subscription::accountId, Subscription::channelId), mapOf(Subscription::channelId to "channel"))
        val key = TableKey(mapping)
        key.set(Subscription::channelId, 9L)
        assertFailsWith<IllegalArgumentException> { key.bind { _, _, _ -> error("Bound an incomplete key") } }
        assertFailsWith<IllegalArgumentException> { key.set(Subscription::changedAt, 123L) }
        assertFailsWith<IllegalArgumentException> { key.set(Subscription::channelId, 10L) }
        key.set(Subscription::accountId, 4L)
        val bound = mutableMapOf<String, Any?>()
        key.bind { name, value, _ -> bound[name] = value }
        assertEquals(mapOf<String, Any?>("p0" to 4L, "p1" to 9L), bound)
        assertEquals("""DELETE FROM "subscriptions" WHERE "account_id" = :p0 AND "channel" = :p1""", mapping.deleteById)
    }

    @Test
    fun `when upserting a composite key then writes omit generated columns and return the full mapped projection`() {
        val keys = listOf(Subscription::accountId, Subscription::channelId)
        val mapping = TableMapping(
            Dialect.POSTGRESQL, "subscription", Subscription::class, keys, mapOf(Subscription::settings to "options"),
        )
        val insert = InsertValues(mapping).apply {
            set(Subscription::accountId, 4L)
            set(Subscription::channelId, 9L)
            set(Subscription::settings, SqlJson("{}"))
        }
        val sql = insert.upsertSql(listOf(Subscription::settings), keys)
        assertEquals(
            """INSERT INTO "subscription" AS target ("account_id", "channel_id", "options") VALUES (:p0, :p1, :p2) """ +
                """ON CONFLICT ("account_id", "channel_id") DO UPDATE SET "options" = EXCLUDED."options" """ +
                """RETURNING "account_id" AS "accountId", "channel_id" AS "channelId", "options" AS "settings", "changed_at" AS "changedAt"""",
            sql,
        )
        val page = TableSelect(mapping).apply {
            limit(2)
            forShare()
        }
        assertEquals("""${mapping.selectAll} ORDER BY "account_id" ASC, "channel_id" ASC LIMIT :limit OFFSET :offset FOR SHARE""", page.sql())
    }

    @Test
    fun `when upsert columns are missing duplicated or change a key then the write is rejected`() {
        val keys = listOf(Book::bookId)
        for (dialect in Dialect.entries) {
            val mapping = TableMapping(dialect, "books", Book::class, keys, emptyMap())
            val insert = InsertValues(mapping).apply {
                set(Book::bookId, 1L)
                set(Book::title, "sample")
            }
            if (dialect != Dialect.POSTGRESQL) {
                assertFailsWith<IllegalArgumentException> { insert.upsertSql(listOf(Book::title), keys) }
            }
            assertFailsWith<IllegalArgumentException> { insert.set(Book::title, "duplicate") }
            assertFailsWith<IllegalArgumentException> { insert.upsertSql(listOf(Book::ISBNCode), keys) }
            assertFailsWith<IllegalArgumentException> { insert.upsertSql(listOf(Book::bookId), keys) }
            assertFailsWith<IllegalArgumentException> { insert.upsertSql(listOf(Book::title), listOf(Book::ISBNCode)) }
        }
    }

    @Test
    fun `when a locking read is collected then the dialect selects its lock and an active transaction is required`() = runBlocking {
        for (dialect in Dialect.entries) {
            val mapping = TableMapping(dialect, "books", Book::class, Book::bookId, emptyMap())
            val selection = TableSelect(mapping)
            val share = when (dialect) {
                Dialect.POSTGRESQL -> "FOR SHARE"
                Dialect.MYSQL, Dialect.MARIADB -> "LOCK IN SHARE MODE"
                Dialect.SQLSERVER -> "WITH (REPEATABLEREAD, ROWLOCK)"
                Dialect.H2, Dialect.ORACLE -> null
            }
            if (share == null) {
                assertFailsWith<IllegalArgumentException> { selection.forShare() }
            } else {
                selection.forShare()
                assertEquals("${mapping.selectAll} $share", selection.sql())
                assertFailsWith<IllegalArgumentException> { selection.forUpdate() }
            }
            val update = if (dialect == Dialect.SQLSERVER) "WITH (UPDLOCK, ROWLOCK)" else "FOR UPDATE"
            assertEquals("${mapping.selectAll} $update", TableSelect(mapping).apply { forUpdate() }.sql())
        }
        val db = DatabaseClient(mockk<Database> { every { dialect } returns Dialect.POSTGRESQL })
        val locked = db.table("books", Book::bookId).find { forUpdate() }
        assertFailsWith<IllegalStateException> { locked.toList() }
        Unit
    }

    @Test
    fun `when a table uses a mapped key then CRUD statements quote its identifiers for the dialect`() {
        for (dialect in Dialect.entries) {
            val mapping = TableMapping(dialect, "catalog.order", Book::class, Book::bookId, mapOf(Book::bookId to "Key"))
            fun expected(sql: String) = dialect.quoted(sql)
            val select = expected("SELECT |title| AS |title|, |Key| AS |bookId|, |isbn_code| AS |ISBNCode| FROM |catalog|.|order|")
            val where = expected("WHERE |Key| = :id")
            assertEquals(select, mapping.selectAll)
            assertEquals("$select $where", mapping.selectById)
            assertEquals(expected("DELETE FROM |catalog|.|order| $where"), mapping.deleteById)
            assertEquals(expected("UPDATE |catalog|.|order| SET |title| = :p0, |isbn_code| = :p2 $where"), mapping.updateById)
            assertEquals(expected("INSERT INTO |catalog|.|order| (|title|, |Key|, |isbn_code|) VALUES (:p0, :id, :p2)"), mapping.insertAssigned)
            val output = if (dialect == Dialect.SQLSERVER) " OUTPUT INSERTED.|Key|" else ""
            assertEquals(expected("INSERT INTO |catalog|.|order| (|title|, |isbn_code|)$output VALUES (:p0, :p2)"), mapping.insertGenerated)
            assertEquals(expected("|Key|"), mapping.idColumn)
        }
    }

    @Test
    fun `when an entity contains a null field then write bindings retain its type and omit non-writable fields`() {
        val mapping = TableMapping(Dialect.MYSQL, "books", Book::class, Book::bookId, emptyMap())
        val values = mutableListOf<Triple<String, Any?, KClass<*>>>()
        mapping.forEachValue(Book("First", 25, null)) { name, value, type -> values.add(Triple(name, value, type)) }
        val expected: List<Triple<String, Any?, KClass<*>>> = listOf(
            Triple("p0", "First", String::class),
            Triple("p2", null, String::class),
        )
        assertEquals(expected, values)
    }

    private data class Ticket(val id: Long? = null)

    @Test
    fun `when a mapping defines a JSON codec then only its column uses it and SQL null stays null`() {
        val json = JsonColumns<Book>().apply {
            json(Book::ISBNCode, { code -> "[\"$code\"]" }, { text -> text.removeSurrounding("[\"", "\"]") })
        }
        val mapping = TableMapping(Dialect.POSTGRESQL, "books", Book::class, Book::bookId, emptyMap(), json.codecs)
        val column = mapping.column(Book::ISBNCode)
        assertEquals(SqlJson::class, column.storageType)
        assertEquals(SqlJson("[\"abc\"]"), column.encode("abc"))
        assertNull(column.encode(null))
        assertEquals("abc", json.codecs.getValue(Book::ISBNCode).decode("[\"abc\"]"))
        val other = TableMapping(Dialect.POSTGRESQL, "books", Book::class, Book::bookId, emptyMap())
        assertEquals("abc", other.column(Book::ISBNCode).encode("abc"))
        assertFailsWith<IllegalArgumentException> { json.json(Book::ISBNCode, { it }, { it }) }
    }

    @Test
    fun `when a selection has tied sort values then bound predicates and the mapped key produce stable pages`() {
        for (dialect in Dialect.entries) {
            val mapping = TableMapping(dialect, "books", Book::class, Book::bookId, mapOf(Book::title to "name"))
            val selection = TableSelect(mapping).apply {
                where(Book::ISBNCode, null)
                where(Book::title, "item")
                orderBy(Book::title, SortOrder.DESC)
                limit(5, 10)
            }
            assertEquals(
                mapping.selectAll + dialect.quoted(" WHERE |isbn_code| IS NULL AND |name| = :f0 ORDER BY |name| DESC, |book_id| ASC ${dialect.pageSql}"),
                selection.sql(),
            )
            val bindings = mutableMapOf<String, Any?>()
            selection.bind { name, value, _ -> bindings[name] = value }
            assertEquals(mapOf<String, Any?>("f0" to "item", "limit" to 5, "offset" to 10L), bindings)
        }
    }

    @Test
    fun `when a page has no rows then reads and joins finish without a query but a lock still requires a transaction`() = runBlocking {
        val db = DatabaseClient(mockk<Database> { every { dialect } returns Dialect.SQLSERVER })
        val tickets = db.table("tickets", Ticket::id)
        assertEquals(emptyList(), tickets.find { limit(0) }.toList())
        assertEquals(emptyList(), tickets.innerJoin(tickets, Ticket::id, Ticket::id) { limit(0) }.toList())
        assertEquals(emptyList(), tickets.leftJoin(tickets, Ticket::id, Ticket::id) { limit(0) }.toList())
        assertFailsWith<IllegalStateException> { tickets.find { forUpdate(); limit(0) }.toList() }
        db.withR2dbcTransaction(mockk()) {
            assertEquals(emptyList(), tickets.find { forUpdate(); limit(0) }.toList())
        }
    }

    @Test
    fun `when a page is locked then SQL Server hints the table and Oracle rejects the query`() {
        fun page(dialect: Dialect) = TableSelect(TableMapping(dialect, "tickets", Ticket::class, Ticket::id, emptyMap())).apply {
            where(Ticket::id, 1L)
            limit(1)
            forUpdate()
        }
        assertEquals(
            "SELECT [id] AS [id] FROM [tickets] WITH (UPDLOCK, ROWLOCK) WHERE [id] = :f0" +
                " ORDER BY [id] ASC OFFSET :offset ROWS FETCH NEXT :limit ROWS ONLY",
            page(Dialect.SQLSERVER).sql(),
        )
        assertFailsWith<IllegalArgumentException> { page(Dialect.ORACLE).sql() }
    }

    @Test
    fun `when a page is sorted then the key provides a stable order without a duplicate key sort`() {
        val mapping = TableMapping(Dialect.POSTGRESQL, "books", Book::class, Book::bookId, emptyMap())
        val selection = TableSelect(mapping)
        assertEquals(mapping.selectAll, selection.sql())
        selection.limit(0)
        assertEquals("${mapping.selectAll} ORDER BY ${mapping.idColumn} ASC LIMIT :limit OFFSET :offset", selection.sql())
        selection.orderBy(Book::bookId, SortOrder.DESC)
        assertEquals("${mapping.selectAll} ORDER BY ${mapping.idColumn} DESC LIMIT :limit OFFSET :offset", selection.sql())
        assertFailsWith<IllegalArgumentException> { selection.limit(-1) }
        assertFailsWith<IllegalArgumentException> { selection.limit(1, -1) }
    }

    @Test
    fun `when an update selects columns then mapped names are used and invalid assignments fail`() {
        val mapping = TableMapping(Dialect.MYSQL, "books", Book::class, Book::bookId, mapOf(Book::ISBNCode to "ISBN"))
        val isbn = mapping.column(Book::ISBNCode)
        isbn.checkValue(null)
        assertEquals("UPDATE `books` SET `ISBN` = :value WHERE `book_id` = :id", mapping.updateColumn(isbn))
        assertFailsWith<IllegalArgumentException> { mapping.updateColumn(mapping.column(Book::bookId)) }
        assertFailsWith<IllegalArgumentException> { mapping.column(Book::label) }
        assertFailsWith<IllegalArgumentException> { mapping.column(Book::title).checkValue(null) }
        assertFailsWith<IllegalArgumentException> { isbn.checkValue(42) }
    }

    @Test
    fun `when only the generated key is mapped then insertion uses the dialect default row syntax`() {
        for (dialect in Dialect.entries) {
            val table = TableMapping(dialect, "tickets", Ticket::class, Ticket::id, emptyMap())
            val expected = if (dialect == Dialect.SQLSERVER) "INSERT INTO [tickets] OUTPUT INSERTED.[id] DEFAULT VALUES"
                else defaultRow(dialect, "tickets", "id")
            assertEquals(expected, table.insertGenerated)
            assertEquals(if (dialect == Dialect.H2) "id" else table.idColumn, table.generatedKey)
            assertNull(table.updateById)
        }
    }

    @Test
    fun `when a column mapping is invalid then construction rejects the mapping`() {
        val dialect = Dialect.POSTGRESQL
        for (name in listOf("", "books.", "catalog..books", "catalog.\u0000")) {
            assertFailsWith<IllegalArgumentException> { TableMapping(dialect, name, Book::class, Book::bookId, emptyMap()) }
        }
        for (columns in listOf(mapOf(Book::title to " "), mapOf(Book::title to "book_id"), mapOf(Book::label to "caption"))) {
            assertFailsWith<IllegalArgumentException> { TableMapping(dialect, "books", Book::class, Book::bookId, columns) }
        }
        assertFailsWith<IllegalArgumentException> { TableMapping(dialect, "books", Book::class, Book::label, emptyMap()) }
    }

    @Test
    fun `when custom identifiers contain delimiters then quoting preserves the identifier text`() {
        for (dialect in Dialect.entries) {
            val delimiter = dialect.quoted("|x|").last()
            val mapping = TableMapping(
                dialect, "book store", Ticket::class, Ticket::id, mapOf(Ticket::id to "book${delimiter}key:no"),
            )
            assertEquals(dialect.quoted("|book${delimiter}${delimiter}key:no|"), mapping.idColumn)
            val rendered = NamedSql(mapping.selectById, dialect).render(mapOf("id" to NamedSql.Binding.Value(5L)))
            assertEquals(1, rendered.arguments.size)
        }
    }
}
