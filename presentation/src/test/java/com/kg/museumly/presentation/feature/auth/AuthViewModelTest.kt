package com.kg.museumly.presentation.feature.auth

import app.cash.turbine.test
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.LoginResult
import com.kg.museumly.presentation.testutil.FakeAuthRepository
import com.kg.museumly.presentation.testutil.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Protects what the sign-in screen does with each login result, and that no answer is sent twice. */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeAuthRepository()

    private fun TestScope.signIn(vm: AuthViewModel): AuthUiState {
        vm.onGoogleIdTokenResult(GoogleIdTokenResult.Success("google token"))
        runCurrent()
        return vm.state.value
    }

    /** The question is on screen. */
    private fun TestScope.askedToFinish(): AuthViewModel {
        repository.calls.clear()
        repository.loginAnswer = { LoginResult.ASK_TO_FINISH }
        val vm = AuthViewModel(repository)
        signIn(vm)
        repository.calls.clear()
        return vm
    }

    // Q1
    @Test
    fun signedIn_leavesTheScreen() = runTest {
        val vm = AuthViewModel(repository)
        vm.effects.test {
            assertEquals(AuthUiState(), signIn(vm))
            assertEquals(AuthEffect.SignedIn, awaitItem())
            expectNoEvents()
        }
    }

    // Q1
    @Test
    fun failed_showsTheError() = runTest {
        repository.loginAnswer = { LoginResult.FAILED }
        val vm = AuthViewModel(repository)
        vm.effects.test {
            assertEquals(AuthUiState(showError = true), signIn(vm))
            expectNoEvents()
        }
    }

    // Q2
    @Test
    fun askToFinish_showsOnlyTheQuestion() = runTest {
        repository.loginAnswer = { LoginResult.ASK_TO_FINISH }
        val vm = AuthViewModel(repository)
        vm.effects.test {
            assertEquals(AuthUiState(showFinishQuestion = true), signIn(vm))
            expectNoEvents()
        }
    }

    // Q2
    @Test
    fun stillDeleting_showsItsOwnMessage() = runTest {
        repository.loginAnswer = { LoginResult.STILL_DELETING }
        val vm = AuthViewModel(repository)
        vm.effects.test {
            assertEquals(AuthUiState(showStillDeleting = true), signIn(vm))

            vm.onStillDeletingClosed()
            runCurrent()

            assertEquals(AuthUiState(), vm.state.value)
            expectNoEvents()
        }
    }

    // Q3
    @Test
    fun finishDeletion_runsOnceAndClosesTheScreenAfterItsResult() = runTest {
        for (result: DeletionResult in DeletionResult.entries) {
            val letAnswer = CompletableDeferred<DeletionResult>()
            repository.finishAnswer = { letAnswer.await() }
            val vm: AuthViewModel = askedToFinish()
            vm.effects.test {
                vm.onFinishDeletion()
                vm.onFinishDeletion()
                runCurrent()
                assertEquals(listOf("finish deletion"), repository.calls)
                assertFalse(vm.state.value.showFinishQuestion)
                assertTrue(vm.state.value.showWorkingSheet)
                assertTrue(vm.state.value.isDeleting)

                vm.onWorkingSheetClosed()
                runCurrent()
                assertFalse(vm.state.value.showWorkingSheet)
                assertTrue(vm.state.value.isDeleting)
                assertNull(vm.state.value.deletionResult)

                letAnswer.complete(result)
                runCurrent()
                assertEquals(result, vm.state.value.deletionResult)
                assertFalse(vm.state.value.isDeleting)
                // The result has to be read first.
                expectNoEvents()

                vm.onDeletionResultClosed()
                assertEquals("$result", AuthEffect.Close, awaitItem())
                expectNoEvents()
            }
        }
    }

    // Q3
    @Test
    fun finishDeletion_resultReplacesTheOpenWorkingSheet() = runTest {
        repository.finishAnswer = { DeletionResult.DELETED }
        val vm: AuthViewModel = askedToFinish()

        vm.onFinishDeletion()
        runCurrent()

        assertEquals(AuthUiState(deletionResult = DeletionResult.DELETED), vm.state.value)
    }

    // Q4
    @Test
    fun justSignIn_runsOnceAndEndsLikeALogin() = runTest {
        for (result: LoginResult in listOf(LoginResult.SIGNED_IN, LoginResult.FAILED)) {
            val letAnswer = CompletableDeferred<LoginResult>()
            repository.anywayAnswer = { letAnswer.await() }
            val vm: AuthViewModel = askedToFinish()
            vm.effects.test {
                vm.onJustSignIn()
                vm.onJustSignIn()
                runCurrent()
                assertEquals(listOf("sign in anyway"), repository.calls)
                assertEquals(AuthUiState(isLoading = true), vm.state.value)

                letAnswer.complete(result)
                runCurrent()
                if (result == LoginResult.SIGNED_IN) {
                    assertEquals(AuthEffect.SignedIn, awaitItem())
                    assertEquals(AuthUiState(), vm.state.value)
                } else {
                    assertEquals(AuthUiState(showError = true), vm.state.value)
                }
                expectNoEvents()
            }
        }
    }

    // Q5
    @Test
    fun newGoogleResult_startsNoSecondLogin() = runTest {
        repository.loginAnswer = { CompletableDeferred<LoginResult>().await() }
        val loggingIn = AuthViewModel(repository)
        signIn(loggingIn)
        signIn(loggingIn)
        assertEquals("During a login", listOf("login"), repository.calls)

        val asking: AuthViewModel = askedToFinish()
        assertTrue("The question was closed", signIn(asking).showFinishQuestion)
        assertEquals("While the question is open", emptyList<String>(), repository.calls)

        repository.finishAnswer = { CompletableDeferred<DeletionResult>().await() }
        val deleting: AuthViewModel = askedToFinish()
        deleting.onFinishDeletion()
        // Closed, so nothing on screen shows the running deletion.
        deleting.onWorkingSheetClosed()
        assertTrue("The deletion was forgotten", signIn(deleting).isDeleting)
        assertEquals("During a deletion", listOf("finish deletion"), repository.calls)
    }

    // Q5
    @Test
    fun googleResultWithoutALogin_changesNothingWhileSomethingIsOpen() = runTest {
        val open: Map<String, () -> AuthViewModel> = mapOf(
            "a login" to {
                repository.loginAnswer = { CompletableDeferred<LoginResult>().await() }
                val vm = AuthViewModel(repository)
                signIn(vm)
                vm
            },
            "the question" to { askedToFinish() },
            "a deletion" to {
                repository.finishAnswer = { CompletableDeferred<DeletionResult>().await() }
                val vm: AuthViewModel = askedToFinish()
                vm.onFinishDeletion()
                vm
            },
            "its result" to {
                repository.finishAnswer = { DeletionResult.DELETED }
                val vm: AuthViewModel = askedToFinish()
                vm.onFinishDeletion()
                vm
            },
        )
        val results: List<GoogleIdTokenResult> = listOf(
            GoogleIdTokenResult.Cancelled,
            GoogleIdTokenResult.Failed,
            GoogleIdTokenResult.NoGoogleAccount,
        )
        for ((name: String, start: () -> AuthViewModel) in open) {
            for (result: GoogleIdTokenResult in results) {
                val vm: AuthViewModel = start()
                runCurrent()
                val before: AuthUiState = vm.state.value

                vm.onGoogleIdTokenResult(result)
                runCurrent()

                assertEquals("$result during $name", before, vm.state.value)
            }
        }
    }
}
