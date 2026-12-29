package com.kg.museumly.presentation.feature.profile

/** ali@gmail.com -> a•••@gmail.com. Null when there is no usable email. */
internal fun maskEmail(email: String?): String? {
    if (email == null) {
        return null
    }
    // The last @: everything before it belongs to the name and must stay hidden.
    val at: Int = email.lastIndexOf('@')
    if (at == -1) {
        return null
    }
    val name: String = email.substring(0, at)
    val domain: String = email.substring(at + 1)
    if (name.isBlank() || domain.isBlank()) {
        return null
    }
    // Always three dots, so the card doesn't tell how long the name is.
    return "${name.first()}•••@$domain"
}
