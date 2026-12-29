package com.kg.museumly.presentation.feature.profile

import com.kg.museumly.domain.DeletionResult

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
    val showDeleteSheet: Boolean = false,
    /** The account on the confirm sheet, unmasked. */
    val deleteEmail: String? = null,
    /** From the confirmation until the result, also when the working sheet was closed. */
    val isDeleting: Boolean = false,
    val showWorkingSheet: Boolean = false,
    /** Not null: the result sheet is open. */
    val deletionResult: DeletionResult? = null,
    /** /me failed, so the confirm sheet could not open. */
    val showLoadError: Boolean = false,
    val notices: List<DeletionNotice> = emptyList(),
)

/** One card on Profile. */
data class DeletionNotice(
    val userId: String,
    /** Null when the record has no usable email. */
    val maskedEmail: String?,
    /** DELETION_PENDING: information only. Otherwise a REMINDER. */
    val isPending: Boolean,
    /** Nobody is signed in. */
    val isGuest: Boolean,
    /** The account of this record is the one that is signed in. */
    val isSameUser: Boolean,
)

sealed interface ProfileIntent {
    data object SignInClicked : ProfileIntent
    data object FavoritesClicked : ProfileIntent
    data object SharedClicked : ProfileIntent
    data object SignOutClicked : ProfileIntent
    data object DeleteClicked : ProfileIntent
    data object DeleteConfirmed : ProfileIntent
    data object DeleteCancelled : ProfileIntent
    data object WorkingSheetClosed : ProfileIntent
    data object DeletionResultClosed : ProfileIntent
    data object LoadErrorClosed : ProfileIntent
    data object NoticeWebClicked : ProfileIntent
    data class NoticeDismissed(val userId: String) : ProfileIntent
}

sealed interface ProfileEffect {
    data object OpenSignIn : ProfileEffect
    data object OpenFavorites : ProfileEffect
    data object OpenShared : ProfileEffect
    data object OpenDeletionPage : ProfileEffect
}
