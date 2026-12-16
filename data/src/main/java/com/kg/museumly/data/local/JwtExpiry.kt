package com.kg.museumly.data.local

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Base64

fun isJwtUsable(token: String, nowSeconds: Long): Boolean {
    return usableJwtExpiry(token, nowSeconds) != null
}

internal fun usableJwtExpiry(token: String, nowSeconds: Long): Long? {
    return readJwtExpiry(token)?.takeIf { nowSeconds < it }
}

/**
 * Reads the exp claim (seconds since epoch) from a JWT without verifying it.
 * Returns null when the token is not a readable JWT or has no exp.
 */
fun readJwtExpiry(token: String): Long? {
    val exp = readJwtPayload(token)?.get("exp") as? JsonPrimitive
    return exp?.longOrNull
}

/** The account ID for local data. Only the server verifies the JWT signature. */
fun readJwtSubject(token: String): String? {
    val subject = readJwtPayload(token)?.get("sub") as? JsonPrimitive ?: return null
    if (!subject.isString) return null
    return subject.content.takeIf { it.isNotBlank() }
}

private fun readJwtPayload(token: String): JsonObject? {
    val parts: List<String> = token.split('.')
    if (parts.size != 3) {
        return null
    }
    try {
        val payloadBytes: ByteArray = Base64.getUrlDecoder().decode(parts[1])
        val payloadText: String = String(payloadBytes, Charsets.UTF_8)
        return Json.parseToJsonElement(payloadText) as? JsonObject
    } catch (e: IllegalArgumentException) {
        return null
    }
}
