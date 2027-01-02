package org.vaxcer.data

import org.vaxcer.core.pagination.PageRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1

/** Mapped reads and writes for single or composite primary keys. */
public open class MappedTable<T : Any> @PublishedApi internal constructor(
    internal val client: DatabaseClient,
    type: KClass<T>,
    name: String,
    primaryKey: List<KProperty1<T, *>>,
    columns: Map<out KProperty1<T, *>, String>,
    json: JsonColumns<T>,
) {
    internal val mapping = TableMapping(client.dialect, name, type, primaryKey, columns, json.codecs)

    /** Maps a SQL projection with constructor property names and this table's JSON codecs. */
    public val rowMapper: RowMapper<T> = if (json.codecs.isEmpty()) RowMappers.forType(type)
        else RowMappers.create(type, json.codecs.mapKeys { it.key.name })

    /** Streams all rows in database order. Use an explicit ORDER BY when order matters. */
    public fun findAll(): Flow<T> = client.sql(mapping.selectAll).map(rowMapper).flow()

    public fun <V> findBy(property: KProperty1<T, V>, value: V): Flow<T> = find { where(property, value) }

    /** Streams rows that match all conditions in [configure]. */
    public fun find(configure: TableSelect<T>.() -> Unit): Flow<T> =
        rows(TableSelect(mapping, client.database).apply(configure))

    /** Reads up to one extra row to determine whether another page exists. Omit `limit` in [configure]. */
    public suspend fun slice(request: PageRequest, configure: TableSelect<T>.() -> Unit = {}): Slice<T> {
        val selection = TableSelect(mapping, client.database).apply(configure)
        selection.pageLimit(request.size + 1, request.offset)
        return list(selection).toSlice(request)
    }

    /** Reads one page and counts all matching rows in a separate query. Omit `limit` in [configure]. */
    public suspend fun page(request: PageRequest, configure: TableSelect<T>.() -> Unit = {}): Page<T> {
        val selection = TableSelect(mapping, client.database).apply(configure)
        selection.pageLimit(request.size, request.offset)
        val content = list(selection)
        return Page(content, request.page, request.size, countRows(selection))
    }

    internal suspend fun countRows(where: TableWhere<T>): Long {
        val query = client.sql("SELECT ${mapping.dialect.countRows} FROM ${mapping.tableSql}" + where.whereSql())
        where.bindConditions(query::bindColumn)
        return query.mapTo<Long>().one()
    }

    private fun rows(selection: TableSelect<T>): Flow<T> {
        val rows = query(selection)?.flow() ?: emptyFlow()
        if (!selection.locked) return rows
        return flow {
            checkLock(selection)
            emitAll(rows)
        }
    }

    private suspend fun list(selection: TableSelect<T>): List<T> {
        val query = query(selection)
        checkLock(selection)
        return query?.list().orEmpty()
    }

    /** Returns null for a page of zero rows. SQL Server rejects such a page, and no database needs a query to return one. */
    private fun query(selection: TableSelect<T>): MappedQuery<T>? {
        val query = client.sql(selection.sql())
        selection.bind(query::bindColumn)
        return if (selection.empty) null else query.map(rowMapper)
    }

    private suspend fun checkLock(selection: TableSelect<T>) {
        check(!selection.locked || client.isInTransaction()) { "Collect a locking query inside a transaction" }
    }

    /** Inserts one row and returns the affected row count. Omitted columns use database defaults. */
    public suspend fun insert(values: InsertValues<T>.() -> Unit): Long {
        val insert = InsertValues(mapping).apply(values)
        val query = client.sql(insert.sql())
        insert.bind(query)
        return query.execute()
    }

    /** Deletes one row by its complete primary key. Returns zero when the row does not exist. */
    public suspend fun deleteByKey(values: TableKey<T>.() -> Unit): Long {
        val key = TableKey(mapping).apply(values)
        val query = client.sql(mapping.deleteById)
        key.bind(query::bindColumn)
        return query.execute()
    }

    /**
     * Inserts the supplied values or copies the selected [update] columns from the proposed row on conflict.
     * PostgreSQL returns all mapped columns, including defaults and changes made by BEFORE triggers.
     */
    public suspend fun upsertReturning(
        update: List<KProperty1<T, *>>,
        conflict: List<KProperty1<T, *>> = mapping.keys.map { it.property },
        values: InsertValues<T>.() -> Unit,
    ): T {
        val insert = InsertValues(mapping).apply(values)
        val query = client.sql(insert.upsertSql(update, conflict))
        insert.bind(query)
        return query.map(rowMapper).one()
    }
}

/** Column values supplied to an insert. Omitted columns use database defaults. */
@TableDsl
public class InsertValues<T : Any> internal constructor(private val mapping: TableMapping<T>) {
    private val entries = linkedMapOf<TableMapping.Column<T>, Any?>()

    public fun <V> set(property: KProperty1<T, V>, value: V) {
        val column = mapping.column(property)
        column.checkValue(value)
        require(column !in entries) { "Duplicate insert value for ${property.name}" }
        entries[column] = column.encode(value)
    }

    internal fun sql(): String = mapping.insertSql(entries.keys)

    internal fun upsertSql(update: List<KProperty1<T, *>>, conflict: List<KProperty1<T, *>>): String {
        require(mapping.dialect == Dialect.POSTGRESQL) { "upsertReturning requires PostgreSQL" }
        val target = conflict.map(mapping::column)
        val assignments = update.map(mapping::column)
        require(target.isNotEmpty() && target.distinct().size == target.size && target.all { it in entries }) {
            "Specify distinct conflict columns with insert values"
        }
        require(assignments.isNotEmpty() && assignments.distinct().size == assignments.size &&
            assignments.all { it in entries && it !in target && it !in mapping.keys }) {
            "Specify distinct update columns with insert values outside the conflict and primary keys"
        }
        return buildString {
            // Qualify the target with an alias in case its actual name is excluded.
            append("INSERT INTO ").append(mapping.tableSql).append(" AS target")
            append(entries.keys.joinToString(prefix = " (", postfix = ")") { it.sql })
            append(entries.keys.joinToString(prefix = " VALUES (", postfix = ")") { ":${it.parameter}" })
            append(target.joinToString(prefix = " ON CONFLICT (", postfix = ")") { it.sql })
            append(assignments.joinToString(prefix = " DO UPDATE SET ") { "${it.sql} = EXCLUDED.${it.sql}" })
            append(" RETURNING ").append(mapping.projection)
        }
    }

    internal fun bind(query: Query) {
        entries.forEach { (column, value) -> query.bindColumn(column.parameter, value, column.storageType) }
    }
}

/** Values of all primary key columns for one mapped row. */
@TableDsl
public class TableKey<T : Any> internal constructor(private val mapping: TableMapping<T>) {
    private val values = mutableMapOf<TableMapping.Column<T>, Any>()

    public fun <V : Any> set(property: KProperty1<T, V?>, value: V) {
        val column = mapping.column(property)
        require(column in mapping.keys) { "Property ${property.name} is not a primary key column" }
        column.checkValue(value)
        require(column !in values) { "Duplicate primary key value for ${property.name}" }
        values[column] = value
    }

    internal fun bind(bind: (String, Any?, KClass<*>) -> Unit) {
        require(values.size == mapping.keys.size) { "Specify a value for every primary key column" }
        mapping.keys.forEach { column -> bind(column.parameter, values.getValue(column), column.storageType) }
    }
}
