package com.kg.museumly.presentation.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.ArtworkRepository
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.ProfileRepository
import com.kg.museumly.domain.model.DeletionRecord
import com.kg.museumly.domain.model.DeletionState
import com.kg.museumly.domain.model.UserProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

private val MemberSinceFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)
private val VisitDayFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

/** What the delete button and its sheets need. The functions below change it only on the main thread. */
private data class DeletionUi(
    /** The account on the confirm sheet. Not null: the sheet is open. */
    val askedAccount: UserProfile? = null,
    /** /me is loading, because the sheet needs an email first. */
    val isLoadingAccount: Boolean = false,
    val isDeleting: Boolean = false,
    val showWorkingSheet: Boolean = false,
    val result: DeletionResult? = null,
    val showLoadError: Boolean = false,
)

@HiltViewModel
class ProfileViewModel(
    private val authRepository: AuthRepository,
    private val profileRepository: ProfileRepository,
    artworkRepository: ArtworkRepository,
    private val accountDeletion: AccountDeletion,
    private val clock: Clock,
) : ViewModel() {

    @Inject
    constructor(
        authRepository: AuthRepository,
        profileRepository: ProfileRepository,
        artworkRepository: ArtworkRepository,
        accountDeletion: AccountDeletion,
    ) : this(authRepository, profileRepository, artworkRepository, accountDeletion, Clock.systemDefaultZone())

    private val _effects = Channel<ProfileEffect>(Channel.BUFFERED)
    val effects: Flow<ProfileEffect> = _effects.receiveAsFlow()

    // Its own flow: state stops 5 seconds after the screen is gone, but a deletion goes on.
    private val deletion: MutableStateFlow<DeletionUi> = MutableStateFlow(DeletionUi())

    private val notices: Flow<List<DeletionNotice>> = combine(
        accountDeletion.notices,
        authRepository.signedInUserId,
    ) { records: List<DeletionRecord>, signedInUserId: String? ->
        return@combine toNotices(records, signedInUserId)
    }

    private val ticket: Flow<ProfileUiState> = combine(
        authRepository.isSignedIn,
        profileRepository.profile,
        artworkRepository.getFavoritesIds(),
        artworkRepository.getSharedIds(),
    ) { signedIn: Boolean, profile: UserProfile?, favoriteIds: Set<String>, sharedIds: Set<String> ->
        toUiState(signedIn, profile, favoriteIds.size, sharedIds.size)
    }

    // In two steps, because combine takes at most five typed flows.
    val state: StateFlow<ProfileUiState> = combine(
        ticket,
        deletion,
        notices,
    ) { ticketState: ProfileUiState, deletionUi: DeletionUi, cards: List<DeletionNotice> ->
        return@combine withDeletion(ticketState, deletionUi, cards)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), toUiState(false, null, 0, 0))

    init {
        // The cache shows right away; this only catches changes made on another device.
        viewModelScope.launch {
            if (authRepository.isSignedIn.first()) profileRepository.refresh()
        }
    }

    fun onIntent(intent: ProfileIntent) {
        when (intent) {
            ProfileIntent.SignInClicked -> _effects.trySend(ProfileEffect.OpenSignIn)
            ProfileIntent.FavoritesClicked -> _effects.trySend(ProfileEffect.OpenFavorites)
            ProfileIntent.SharedClicked -> _effects.trySend(ProfileEffect.OpenShared)
            ProfileIntent.SignOutClicked -> {
                viewModelScope.launch {
                    authRepository.signOut()
                }
            }
            ProfileIntent.DeleteClicked -> askToDelete()
            ProfileIntent.DeleteConfirmed -> deleteAskedAccount()
            ProfileIntent.DeleteCancelled -> {
                deletion.value = deletion.value.copy(askedAccount = null)
            }
            ProfileIntent.WorkingSheetClosed -> {
                // Only the sheet: isDeleting stays, so the result still appears.
                deletion.value = deletion.value.copy(showWorkingSheet = false)
            }
            ProfileIntent.DeletionResultClosed -> {
                deletion.value = deletion.value.copy(result = null)
            }
            ProfileIntent.LoadErrorClosed -> {
                deletion.value = deletion.value.copy(showLoadError = false)
            }
            // Opening the page proves nothing about the account, so the card stays.
            ProfileIntent.NoticeWebClicked -> _effects.trySend(ProfileEffect.OpenDeletionPage)
            is ProfileIntent.NoticeDismissed -> {
                viewModelScope.launch {
                    accountDeletion.dismissReminder(intent.userId)
                }
            }
        }
    }

    /** Opens the confirm sheet. It shows an email, so there has to be a profile first. */
    private fun askToDelete() {
        val current: DeletionUi = deletion.value
        // Already asking, loading or deleting: a further tap must not start anything.
        if (current.askedAccount != null || current.isLoadingAccount || current.isDeleting) {
            return
        }
        // Before the launch, so the next tap already sees it.
        deletion.value = current.copy(isLoadingAccount = true)
        viewModelScope.launch {
            val account: UserProfile? = loadAccount()
            // The whole account is kept, its id too: the request must be for the account on the sheet,
            // even when someone else is signed in by the time the user confirms.
            deletion.value = deletion.value.copy(
                askedAccount = account,
                isLoadingAccount = false,
                showLoadError = account == null,
            )
        }
    }

    /** The cached profile, or a fresh one when there is none. Null when /me gave no usable answer. */
    private suspend fun loadAccount(): UserProfile? {
        val cached: UserProfile? = profileRepository.profile.first()
        if (cached != null) {
            return cached
        }
        val loaded: ApiResult<UserProfile> = profileRepository.refresh()
        if (loaded is ApiResult.Success) {
            return loaded.value
        }
        return null
    }

    /** The user confirmed. Works only while the confirm sheet is open. */
    private fun deleteAskedAccount() {
        val account: UserProfile = deletion.value.askedAccount ?: return
        // First close the sheet, then launch: the second tap of a double tap finds no open sheet.
        deletion.value = deletion.value.copy(askedAccount = null, isDeleting = true, showWorkingSheet = true)
        viewModelScope.launch {
            val result: DeletionResult = accountDeletion.request(account.id)
            // Also when the working sheet was closed: the user has to learn how it ended.
            deletion.value = deletion.value.copy(isDeleting = false, showWorkingSheet = false, result = result)
        }
    }

    private fun toNotices(records: List<DeletionRecord>, signedInUserId: String?): List<DeletionNotice> {
        val cards: MutableList<DeletionNotice> = mutableListOf()
        for (record: DeletionRecord in records) {
            cards.add(
                DeletionNotice(
                    userId = record.userId,
                    maskedEmail = maskEmail(record.email),
                    isPending = record.state == DeletionState.DELETION_PENDING,
                    isGuest = signedInUserId == null,
                    // By id, never by email: a new account can have the same email as the deleted one.
                    isSameUser = record.userId == signedInUserId,
                )
            )
        }
        return cards
    }

    private fun withDeletion(
        ticketState: ProfileUiState,
        deletionUi: DeletionUi,
        cards: List<DeletionNotice>,
    ): ProfileUiState {
        // The running deletion has a record of its own. Its card would say "not confirmed" too early.
        var shownCards: List<DeletionNotice> = cards
        if (deletionUi.isDeleting) {
            shownCards = emptyList()
        }
        return ticketState.copy(
            showDeleteSheet = deletionUi.askedAccount != null,
            deleteEmail = deletionUi.askedAccount?.email,
            isDeleting = deletionUi.isDeleting,
            showWorkingSheet = deletionUi.showWorkingSheet,
            deletionResult = deletionUi.result,
            showLoadError = deletionUi.showLoadError,
            notices = shownCards,
        )
    }

    private fun toUiState(signedIn: Boolean, profile: UserProfile?, favoriteCount: Int, sharedCount: Int): ProfileUiState {
        val zone: ZoneId = clock.zone
        val today: LocalDate = LocalDate.now(clock)
        // Signed out hides a cached profile: the token may have been cleared by a 401.
        val shown: UserProfile? = if (signedIn) profile else null
        return ProfileUiState(
            isSignedIn = signedIn,
            name = shown?.displayName,
            photoUrl = shown?.pictureUrl,
            memberNumber = shown?.memberNumber?.toString()?.padStart(4, '0'),
            memberSince = shown?.createdAt?.atZone(zone)?.format(MemberSinceFormat),
            visitDay = today.format(VisitDayFormat),
            visitYear = today.year.toString(),
            favoriteCount = favoriteCount,
            sharedCount = sharedCount,
        )
    }
}
