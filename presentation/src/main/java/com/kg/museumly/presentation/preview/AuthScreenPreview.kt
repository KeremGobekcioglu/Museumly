package com.kg.museumly.presentation.preview

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.kg.museumly.presentation.feature.auth.AuthScreen
import com.kg.museumly.presentation.feature.auth.AuthUiState

@Composable
private fun AuthPreview(state: AuthUiState) {
    AuthScreen(
        state = state,
        onGoogleLogin = {},
        onNotNow = {},
        onFinishDeletion = {},
        onJustSignIn = {},
        onStillDeletingClosed = {},
        onWorkingSheetClosed = {},
        onDeletionResultClosed = {},
    )
}

@Preview(name = "Auth · Idle", widthDp = 411, heightDp = 891)
@Composable
private fun AuthScreenIdlePreview() = AuthPreview(AuthUiState())

@Preview(name = "Auth · Loading", widthDp = 411, heightDp = 891)
@Composable
private fun AuthScreenLoadingPreview() = AuthPreview(AuthUiState(isLoading = true))
@Preview(name = "Auth · No Google account", widthDp = 411, heightDp = 891)
@Composable
private fun AuthScreenNoAccountPreview() = AuthPreview(AuthUiState(showNoAccountMessage = true))

@Preview(name = "Auth · Error", widthDp = 411, heightDp = 891)
@Composable
private fun AuthScreenErrorPreview() = AuthPreview(AuthUiState(showError = true))

@Preview(name = "Auth · Short phone", widthDp = 360, heightDp = 560)
@Composable
private fun AuthScreenShortPreview() = AuthPreview(AuthUiState(showNoAccountMessage = true))
