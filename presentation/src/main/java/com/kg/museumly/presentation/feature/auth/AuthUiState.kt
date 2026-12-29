package com.kg.museumly.presentation.feature.auth

import com.kg.museumly.domain.DeletionResult

data class AuthUiState(
    val isLoading: Boolean = false,
    val showNoAccountMessage: Boolean = false,
    val showError: Boolean = false,
    /** A reminder exists: finish the deletion, or just sign in? */
    val showFinishQuestion: Boolean = false,
    val showStillDeleting: Boolean = false,
    val isDeleting: Boolean = false,
    val showWorkingSheet: Boolean = false,
    val deletionResult: DeletionResult? = null,
)

sealed interface AuthEffect {
    data object SignedIn : AuthEffect
    /** Leave the sign-in screen without being signed in. */
    data object Close : AuthEffect
}
