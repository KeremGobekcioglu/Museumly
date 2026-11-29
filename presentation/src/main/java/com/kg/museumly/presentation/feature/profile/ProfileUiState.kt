package com.kg.museumly.presentation.feature.profile

// Everything here is already formatted for the ticket; the page doesn't format.
data class ProfileUiState(
    val isSignedIn: Boolean = false,
    val name: String? = null,
    val photoUrl: String? = null,
    val memberNumber: String? = null,
    val memberSince: String? = null,
    val visitDay: String? = null,
    val visitYear: String? = null,
    val favoriteCount: Int = 0,
    val sharedCount: Int = 0,
)

sealed interface ProfileIntent {
    data object SignInClicked : ProfileIntent
    data object FavoritesClicked : ProfileIntent
    data object SharedClicked : ProfileIntent
    data object SignOutClicked : ProfileIntent
}

sealed interface ProfileEffect {
    data object OpenSignIn : ProfileEffect
    data object OpenFavorites : ProfileEffect
    data object OpenShared : ProfileEffect
}
