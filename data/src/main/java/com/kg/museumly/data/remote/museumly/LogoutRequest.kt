@file:Suppress("UnsafeOptInUsageError")
package com.kg.museumly.data.remote.museumly

import kotlinx.serialization.Serializable

// Not a data class: a generated toString would print the token.
@Serializable
class LogoutRequest(val refreshToken: String)
