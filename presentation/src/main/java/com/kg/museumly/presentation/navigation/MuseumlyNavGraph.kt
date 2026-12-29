package com.kg.museumly.presentation.navigation

import android.content.Context
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.kg.museumly.domain.model.Artwork
import com.kg.museumly.domain.model.Era
import com.kg.museumly.domain.model.Section
import com.kg.museumly.presentation.feature.auth.AuthEffect
import com.kg.museumly.presentation.feature.auth.AuthScreen
import com.kg.museumly.presentation.feature.auth.AuthViewModel
import com.kg.museumly.presentation.feature.auth.requestGoogleIdToken
import com.kg.museumly.presentation.feature.detail.DetailScreen
import com.kg.museumly.presentation.feature.detail.DetailUiState
import com.kg.museumly.presentation.feature.detail.DetailViewModel
import com.kg.museumly.presentation.feature.eras.era.EraEffect
import com.kg.museumly.presentation.feature.favorites.FavoritesEffect
import com.kg.museumly.presentation.feature.favorites.FavoritesIntent
import com.kg.museumly.presentation.feature.favorites.FavoritesScreen
import com.kg.museumly.presentation.feature.favorites.FavoritesUIState
import com.kg.museumly.presentation.feature.favorites.FavoritesViewModel
import com.kg.museumly.presentation.feature.shared.SharedViewModel
import com.kg.museumly.presentation.feature.eras.era.EraScreen
import com.kg.museumly.presentation.feature.eras.era.EraViewModel
import com.kg.museumly.presentation.feature.onboarding.OnboardingEffect
import com.kg.museumly.presentation.feature.onboarding.OnboardingScreen
import com.kg.museumly.presentation.feature.onboarding.OnboardingViewModel
import com.kg.museumly.presentation.feature.scroll.presentation.components.WallColor
import com.kg.museumly.presentation.feature.share.ShareFlowHost
import com.kg.museumly.presentation.feature.share.ShareFlowState
import com.kg.museumly.presentation.feature.share.card.artworkShareContent
import com.kg.museumly.presentation.feature.share.rememberShareFlowState
import com.kg.museumly.presentation.feature.shared.ShareHistoryViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@Composable
fun MuseumlyNavGraph(onboardingDone: Boolean) {
    val context: Context = LocalContext.current
    val shareState: ShareFlowState = rememberShareFlowState()
    val shareHistory: ShareHistoryViewModel = hiltViewModel()
    Box(modifier = Modifier.fillMaxSize()) {
        MuseumlyNavHost(
            onboardingDone = onboardingDone,
            onShare = { artwork: Artwork, wallpaperUrl: String ->
                shareHistory.record(artwork.id)
                shareState.open(artworkShareContent(context, artwork, wallpaperUrl))
            },
        )
        // One host for the whole app, above every screen, so the sheet and its snackbar
        // outlive the screen that opened them.
        ShareFlowHost(state = shareState)
    }
}

@Composable
private fun MuseumlyNavHost(onboardingDone: Boolean, onShare: (Artwork, String) -> Unit) {
    val navController: NavHostController = rememberNavController()
    val startDestination: Any = if (onboardingDone) MainPage else OnboardingPage
    NavHost(
        modifier = Modifier
            .fillMaxSize()
            .background(WallColor),
            startDestination = startDestination,
        navController = navController,
        enterTransition = { fadeIn(tween(250)) },
        exitTransition = { fadeOut(tween(180)) },
        popEnterTransition = { fadeIn(tween(250)) },
        popExitTransition = { fadeOut(tween(180)) },
    ) {
        composable<OnboardingPage> {
            val viewmodel: OnboardingViewModel = hiltViewModel()
            LaunchedEffect(Unit) {
                viewmodel.effects.collect { effect: OnboardingEffect ->
                    when (effect) {
                        OnboardingEffect.Finished -> {
                            // Shell switch: onboarding replaces itself with the shell
                            // that has the navbar, so back from the feed leaves the app.
                            navController.navigate(MainPage) {
                                popUpTo<OnboardingPage> { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                }
            }
            OnboardingScreen(onFinish = viewmodel::finish)
        }

        composable<MainPage>(
            exitTransition = { ExitTransition.KeepUntilTransitionsFinished },
            popEnterTransition = { EnterTransition.None }
        ) {
            MainShell(
                onOpenDetail = { id: String -> navController.navigate(DetailPage(id)) },
                onOpenEra = { section: Section, era: Era ->
                    navController.navigate(EraPage(eraId = era.id, sectionId = section.id)) {
                        launchSingleTop = true
                    }
                },
                onOpenAuth = {
                    navController.navigate(AuthPage) {
                        launchSingleTop = true
                    }
                },
                onShare = { artwork: Artwork -> onShare(artwork,artwork.imageUrl)},
                onOpenFavorites = { navController.navigate(FavoritesPage) { launchSingleTop = true } },
                onOpenShared = { navController.navigate(SharedPage) { launchSingleTop = true } },
            )
        }

        // Favorites and Shared are opened from the profile coupons, so they sit above the
        // shell like Detail: full screen, no navbar, back returns to Profile.
        composable<FavoritesPage>(
            enterTransition = {
                fadeIn(tween(450)) + scaleIn(initialScale = 0.94f, animationSpec = tween(450))
            },
            popExitTransition = {
                fadeOut(tween(350)) + scaleOut(targetScale = 0.94f, animationSpec = tween(350))
            },
        ) {
            val viewmodel: FavoritesViewModel = hiltViewModel()
            val state: FavoritesUIState by viewmodel.uiState.collectAsStateWithLifecycle()
            ArtworkListRoute(
                effects = viewmodel.effects,
                state = state,
                onIntent = viewmodel::onIntent,
                emptyNoun = "favorites",
                navController = navController,
                // Pops only this page, so a double back tap can't pop MainPage (see EraPage).
                onBack = { navController.popBackStack<FavoritesPage>(inclusive = true) },
            )
        }

        composable<SharedPage>(
            enterTransition = {
                fadeIn(tween(450)) + scaleIn(initialScale = 0.94f, animationSpec = tween(450))
            },
            popExitTransition = {
                fadeOut(tween(350)) + scaleOut(targetScale = 0.94f, animationSpec = tween(350))
            },
        ) {
            val viewmodel: SharedViewModel = hiltViewModel()
            val state: FavoritesUIState by viewmodel.uiState.collectAsStateWithLifecycle()
            ArtworkListRoute(
                effects = viewmodel.effects,
                state = state,
                onIntent = viewmodel::onIntent,
                emptyNoun = "shared artworks",
                navController = navController,
                onBack = { navController.popBackStack<SharedPage>(inclusive = true) },
            )
        }

        composable<DetailPage>(
            // Walking up to the work, not a generic screen swap: slower and
            // paired with a slight scale so entering reads as moving closer,
            // not just a screen appearing. Stepping back on exit mirrors it.
            enterTransition = {
                fadeIn(tween(450)) + scaleIn(initialScale = 0.94f, animationSpec = tween(450))
            },
            popExitTransition = {
                fadeOut(tween(350)) + scaleOut(targetScale = 0.94f, animationSpec = tween(350))
            },
        ) {
            val viewmodel: DetailViewModel = hiltViewModel()
            val state: DetailUiState by viewmodel.state.collectAsStateWithLifecycle()
            DetailScreen(
                state = state,
                onBack = { navController.popBackStack() },
                onInspected = viewmodel::onInspected,
                setFavorite = viewmodel::setFavorite,
                onShare = { artwork: Artwork ->
                    val highRes: String? = state.data?.detail?.highResImageUrl
                    onShare(artwork, highRes ?: artwork.imageUrl)
                },
            )
        }

        composable<EraPage> {
            val viewModel: EraViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) {
                viewModel.effects.collect { effect: EraEffect ->
                    when (effect) {
                        EraEffect.Back -> {
                            // Pops only EraPage: a second tap during the exit
                            // finds no EraPage and does nothing, instead of
                            // popping MainPage and leaving a blank screen.
                            navController.popBackStack<EraPage>(inclusive = true)
                        }

                        is EraEffect.OpenDetail -> {
                            navController.navigate(DetailPage(effect.artworkId)) {
                                launchSingleTop = true
                            }
                        }
                    }
                }
            }
            EraScreen(state = state, onIntent = viewModel::onIntent)
        }

        composable<AuthPage> {
            val viewmodel : AuthViewModel = hiltViewModel()
            val state by viewmodel.state.collectAsStateWithLifecycle()
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            var requesting by remember { mutableStateOf(false) }

            // Auth is opened from the feed's sign-in sheet, so both outcomes go
            // back to the feed that is still underneath instead of stacking a new one.
            val closeAuth: () -> Unit = {
                navController.popBackStack<AuthPage>(inclusive = true)
            }
            LaunchedEffect(Unit) {
                viewmodel.effects.collect {
                    when(it)
                    {
                        AuthEffect.SignedIn -> {
                            closeAuth()
                        }
                        AuthEffect.Close -> {
                            closeAuth()
                        }
                    }
                }
            }
            AuthScreen(
                state = state,
                onGoogleLogin = {
                    if (!requesting && !state.isLoading) {
                        requesting = true
                        scope.launch {
                            try {
                                viewmodel.onGoogleIdTokenResult(requestGoogleIdToken(context))
                            } finally {
                                requesting = false
                            }
                        }
                    }
                },
                onNotNow = closeAuth,
                onFinishDeletion = viewmodel::onFinishDeletion,
                onJustSignIn = viewmodel::onJustSignIn,
                onStillDeletingClosed = viewmodel::onStillDeletingClosed,
                onWorkingSheetClosed = viewmodel::onWorkingSheetClosed,
                onDeletionResultClosed = viewmodel::onDeletionResultClosed,
            )
        }
    }
}

// Favorites and Shared share one screen and one effect type; this wires them the same way.
@Composable
private fun ArtworkListRoute(
    effects: Flow<FavoritesEffect>,
    state: FavoritesUIState,
    onIntent: (FavoritesIntent) -> Unit,
    emptyNoun: String,
    navController: NavHostController,
    onBack: () -> Unit,
) {
    LaunchedEffect(Unit) {
        effects.collect { effect: FavoritesEffect ->
            when (effect) {
                is FavoritesEffect.OpenDetail -> navController.navigate(DetailPage(effect.artworkId)) {
                    launchSingleTop = true
                }
            }
        }
    }
    FavoritesScreen(state = state, onIntent = onIntent, onBack = onBack, emptyNoun = emptyNoun)
}
