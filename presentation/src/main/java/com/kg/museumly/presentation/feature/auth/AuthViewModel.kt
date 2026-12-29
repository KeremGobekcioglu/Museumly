package com.kg.museumly.presentation.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.LoginResult
import dagger.hilt.android.lifecycle.HiltViewModel
import jakarta.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(AuthUiState())
    val state: StateFlow<AuthUiState> = _uiState.asStateFlow()

    private val _effects = Channel<AuthEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    fun onGoogleIdTokenResult(result: GoogleIdTokenResult) {
        // Every branch below replaces the whole state. That would forget a question or a deletion.
        if (isBusy()) {
            return
        }
        when (result) {
            is GoogleIdTokenResult.Success -> login(result.idToken)
            GoogleIdTokenResult.NoGoogleAccount ->
                _uiState.value = AuthUiState(showNoAccountMessage = true)
            GoogleIdTokenResult.Cancelled ->
                _uiState.value = AuthUiState()
            GoogleIdTokenResult.Failed ->
                _uiState.value = AuthUiState(showError = true)
        }
    }

    /** True while a login, the question, a deletion or its result is open. */
    private fun isBusy(): Boolean {
        val current: AuthUiState = _uiState.value
        // isDeleting on its own too: the working sheet can be closed while the deletion runs.
        return current.isLoading || current.showFinishQuestion || current.isDeleting ||
            current.deletionResult != null
    }

    /** Answer to the question: delete the account. */
    fun onFinishDeletion() {
        if (!_uiState.value.showFinishQuestion) {
            return
        }
        // First close the question, then launch: the second tap of a double tap finds no question.
        _uiState.value = AuthUiState(isDeleting = true, showWorkingSheet = true)
        viewModelScope.launch {
            val result: DeletionResult = authRepository.finishDeletion()
            // Replaces the working sheet, or appears on its own when that one was closed.
            _uiState.value = AuthUiState(deletionResult = result)
        }
    }

    /** Answer to the question: only sign in. The reminder stays in Profile. */
    fun onJustSignIn() {
        if (!_uiState.value.showFinishQuestion) {
            return
        }
        // Before the launch, for the same reason as above.
        _uiState.value = AuthUiState(isLoading = true)
        viewModelScope.launch {
            showLoginResult(authRepository.signInAnyway())
        }
    }

    fun onStillDeletingClosed() {
        _uiState.value = _uiState.value.copy(showStillDeleting = false)
    }

    fun onWorkingSheetClosed() {
        // Only the sheet: isDeleting stays, so the result still appears.
        _uiState.value = _uiState.value.copy(showWorkingSheet = false)
    }

    fun onDeletionResultClosed() {
        // A second call must not close another screen.
        if (_uiState.value.deletionResult == null) {
            return
        }
        _uiState.value = AuthUiState()
        // Never SignedIn: this login was never opened.
        _effects.trySend(AuthEffect.Close)
    }

    private fun login(idToken: String) {
        _uiState.value = AuthUiState(isLoading = true)
        viewModelScope.launch {
            showLoginResult(authRepository.loginWithGoogle(idToken))
        }
    }

    // No else: a new result must not compile without its own answer.
    private fun showLoginResult(result: LoginResult) {
        when (result) {
            LoginResult.SIGNED_IN -> {
                _uiState.value = AuthUiState()
                _effects.trySend(AuthEffect.SignedIn)
            }
            LoginResult.FAILED -> _uiState.value = AuthUiState(showError = true)
            LoginResult.ASK_TO_FINISH -> _uiState.value = AuthUiState(showFinishQuestion = true)
            LoginResult.STILL_DELETING -> _uiState.value = AuthUiState(showStillDeleting = true)
        }
    }
}