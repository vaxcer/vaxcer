package org.vaxcer.data

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlin.reflect.KProperty1

/** The mapped group value and the number of rows in that group. */
@Serializable
public data class GroupCount<V>(val value: V, val count: Long)

/** Groups matching rows by a scalar property. SQL NULL forms a group of its own. */
public fun <T : Any, V> EntityTable<T, *>.countBy(
    property: KProperty1<T, V>,
    minimumCount: Long = 1,
    filter: TableWhere<T>.() -> Unit = {},
): Flow<GroupCount<V>> {
    val where = TableWhere(mapping, client.database).apply(filter)
    val column = mapping.column(property)
    val query = client.sql(where.groupCountSql(column, minimumCount))
    where.bindConditions(query::bindColumn)
    if (minimumCount > 1) query.bind("minimumCount", minimumCount)
    return query.map { row ->
        val key = row.getOrNull(0, column.type)
        check(key != null || property.returnType.isMarkedNullable) { "The group value for ${property.name} is NULL" }
        @Suppress("UNCHECKED_CAST")
        GroupCount(key as V, row.get<Long>("group_count"))
    }.flow()
}

internal fun <T : Any> TableWhere<T>.groupCountSql(column: TableMapping.Column<T>, minimumCount: Long): String {
    require(minimumCount >= 1) { "Minimum group count must be positive" }
    require(column.storageType != SqlJson::class) { "Use explicit SQL to group by JSON" }
    val count = mapping.dialect.countRows
    val having = if (minimumCount > 1) " HAVING $count >= :minimumCount" else ""
    return "SELECT ${column.sql} AS group_value, $count AS group_count FROM ${mapping.tableSql}" +
        whereSql() + " GROUP BY ${column.sql}$having"
}
