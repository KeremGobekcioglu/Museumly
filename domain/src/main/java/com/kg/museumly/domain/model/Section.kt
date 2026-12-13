package com.kg.museumly.domain.model

/**
 * This class represents departments in a museum. This is shared between different api s so
 * that they can have same classification. I mean ui should not know about how departments differ
 * in api s, ui should see only one, unified logic.
 */
enum class Section(val id: String)
{
    // Not a department: the backend's "featured" list. First in the feed's picker.
    FEATURED("featured"),
    EGYPT_NEAR_EAST("egypt_near_east"),
    GREEK_ROMAN("greek_roman"),
    ISLAMIC("islamic"),
    MEDIEVAL("medieval"),
    EUROPEAN("european"),
    ASIA("asia"),
    AFRICA_OCEANIA_AMERICAS("africa_oceania_americas");

    companion object {
        /** The section with this id, or null for an unknown one. */
        fun fromId(id: String): Section? {
            for (section in entries) {
                if (section.id == id)
                    return section
            }
            return null
        }
    }
}