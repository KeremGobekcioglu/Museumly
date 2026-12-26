@file:Suppress("UnsafeOptInUsageError")
package com.kg.museumly.data.remote.museumly

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
private class ProblemDto(val code: String? = null)

/** The backend's "code" field, or null when the body is not our error format. */
internal fun readProblemCode(json: Json, body: String): String? {
    return try {
        json.decodeFromString(ProblemDto.serializer(), body).code
    } catch (e: SerializationException) {
        null
    }
}