package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.remote.museum.ArtworkDto
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LibraryDto(
    val version: Long,
    val favorites: List<LibraryEntryDto>,
    val shares: List<LibraryEntryDto>
)

@Serializable
data class LibraryEntryDto(
    val artwork: ArtworkDto,
    val sectionId: String,
    val at: String
)

@Serializable
enum class ChangeKind {
    @SerialName("favorite") FAVORITE,
    @SerialName("share") SHARE
}

@Serializable
enum class ChangeOp {
    @SerialName("add") ADD,
    @SerialName("remove") REMOVE
}

@Serializable
data class LibraryChangeDto(
    val kind: ChangeKind,
    val op: ChangeOp,
    val source: String,
    val sourceId: String
) {
    init {
        require(kind != ChangeKind.SHARE || op == ChangeOp.ADD)
    }
}

@Serializable
data class LibraryChangesRequest(val changes: List<LibraryChangeDto>) {
    companion object {
        const val MAX_CHANGES = 100
    }

    init {
        require(changes.size in 1..MAX_CHANGES)
    }
}

@Serializable
data class LibraryChangesResponse(
    val version: Long,
    val rejected: List<RejectedChangeDto>
)

@Serializable
data class RejectedChangeDto(
    val index: Int,
    val kind: ChangeKind,
    val op: ChangeOp,
    val source: String,
    val sourceId: String,
    val reason: String
)
