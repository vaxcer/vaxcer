package org.vaxcer.core.json

import kotlinx.serialization.json.Json

private val json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/** Returns the shared JSON format for HTTP bodies and SQL columns. */
public fun defaultJson(): Json = json
