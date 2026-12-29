package com.kg.museumly.presentation.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.ArtworkRepository
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.ProfileRepository
import com.kg.museumly.domain.model.UserProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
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

    val state: StateFlow<ProfileUiState> = combine(
        authRepository.isSignedIn,
        profileRepository.profile,
        artworkRepository.getFavoritesIds(),
        artworkRepository.getSharedIds(),
    ) { signedIn: Boolean, profile: UserProfile?, favoriteIds: Set<String>, sharedIds: Set<String> ->
        toUiState(signedIn, profile, favoriteIds.size, sharedIds.size)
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
            ProfileIntent.DeleteClicked -> TODO("Account deletion, step 4")
            ProfileIntent.DeleteConfirmed -> TODO("Account deletion, step 4")
            ProfileIntent.DeleteCancelled -> TODO("Account deletion, step 4")
            ProfileIntent.WorkingSheetClosed -> TODO("Account deletion, step 4")
            ProfileIntent.DeletionResultClosed -> TODO("Account deletion, step 4")
            ProfileIntent.LoadErrorClosed -> TODO("Account deletion, step 4")
            ProfileIntent.NoticeWebClicked -> TODO("Account deletion, step 4")
            is ProfileIntent.NoticeDismissed -> TODO("Account deletion, step 4")
        }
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
