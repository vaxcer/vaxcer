package org.vaxcer.data.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import org.vaxcer.core.json.defaultJson
import org.vaxcer.data.JsonColumns
import org.vaxcer.data.SqlJson
import kotlin.reflect.KProperty1

/** Registers a JSON column using the property's declared Kotlin type, including generic arguments. */
public inline fun <T : Any, reified V : Any> JsonColumns<T>.json(
    property: KProperty1<T, V?>,
    json: Json = defaultJson(),
) {
    val serializer = json.serializersModule.serializer<V?>()
    json(property, { json.encodeToString(serializer, it) }) { json.decodeFromString(serializer, it) }
}

public inline fun <reified V> V.toSqlJson(json: Json = defaultJson()): SqlJson =
    SqlJson(json.encodeToString(this))

public inline fun <reified V> SqlJson.decode(json: Json = defaultJson()): V =
    json.decodeFromString(text)
