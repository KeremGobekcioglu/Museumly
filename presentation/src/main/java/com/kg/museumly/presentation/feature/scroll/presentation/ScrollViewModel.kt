package com.kg.museumly.presentation.feature.scroll.presentation

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kg.museumly.domain.ArtworkPrefetcher
import com.kg.museumly.domain.ArtworkRepository
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.FeedPositionSourceInterface
import com.kg.museumly.domain.FeedWarmup
import com.kg.museumly.domain.LoadOutcome
import com.kg.museumly.domain.NetworkMonitor
import com.kg.museumly.domain.SignInPromptSourceInterface
import com.kg.museumly.domain.model.Artwork
import com.kg.museumly.domain.model.PlacedArtwork
import com.kg.museumly.domain.model.Section
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds

/***
 * stateIn converts a cold Flow into a hot StateFlow. Cold means each collector
 * triggers its own Room query; hot means one query, shared. It also gives the Flow a current value,
 * which Compose needs — a screen has to render something on first composition,
 * before Room has answered.
 *
 * WhileSubscribed(5_000) means the underlying Room query stays alive for five seconds
 * after the last collector goes away. That's the rotation window:
 * the screen is destroyed and recreated, the new collector reattaches to
 * the still-running query, and no re-query happens. Without it you'd tear down
 * and restart the query on every rotation. With SharingStarted.Eagerly
 * you'd instead never stop observing, burning a query even while the app is backgrounded.
 *
 * initialValue = emptyList() is what the screen sees for the first frame or two.
 * Watch for whether that empty frame is visible as a flash. If it is, the
 * fix is a nullable initial value so you can distinguish "not loaded yet"
 * from "genuinely nothing" — a spinner is usually the wrong answer for a gallery.
 *
 * The init block calls seedIfEmpty() in viewModelScope. It's in the
 * ViewModel rather than the repository's constructor because viewModelScope
 * cancels properly when the screen dies. Do it in an init on a @Singleton
 * and you need your own scope, and cancellation gets murky.
 */
@HiltViewModel
class ScrollViewModel @Inject constructor(
    private val repository: ArtworkRepository,
    private val positionStore: FeedPositionSourceInterface,
    private val prefetcher: ArtworkPrefetcher,
    private val networkMonitor: NetworkMonitor,
    private val authRepository: AuthRepository,
    private val signInPromptSource: SignInPromptSourceInterface,
    private val feedWarmup: FeedWarmup
) : ViewModel() {

    private companion object {
        const val MIN_RETRY_VISIBLE_MS: Long = 600
        // Load the earlier page when the pager is this close to the first held work.
        const val LOAD_BEFORE_AT: Int = 5
        // Reopen this many works early: "ah, I was here", with images already prefetched.
        const val RECAP_WORKS: Int = 2
    }

    private var loadJob: Job? = null
    private var beforeJob: Job? = null
    private var beforeFailed: Boolean = false
    // The work the feed reopened on, until the user moves off it.
    private var landedOn: Int? = null
    private val tail = MutableStateFlow<TailState>(TailState.Loading)
    private val initialPage = MutableStateFlow<Pair<Section, Int>?>(null)
    private val section = MutableStateFlow<Section?>(null)
    private val showSignInSheet = MutableStateFlow(false)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val feed: Flow<Pair<Section, List<PlacedArtwork>>> = section
        .filterNotNull()
        .flatMapLatest { current: Section ->
            repository.feed(current).map { list: List<PlacedArtwork> ->
                Pair(current, list)
            }
        }
    val uiState: StateFlow<ScrollUiState> = combine(
        feed,
        initialPage,
        tail,
        networkMonitor.isOnline,
        repository.getFavoritesIds()
    ) { feedValue: Pair<Section, List<PlacedArtwork>>, page: Pair<Section, Int>?, tailState: TailState, online: Boolean, favorites: Set<String> ->
        val feedSection: Section = feedValue.first
        var matchedPage: Int? = null
        if (page != null && page.first == feedSection) {
            matchedPage = page.second
        }
        ScrollUiState(
            section = feedSection,
            artworks = feedValue.second.map { it.artwork },
            positions = feedValue.second.map { it.position },
            initialPage = matchedPage,
            tail = tailState,
            isOnline = online,
            favoriteIds = favorites
        )
    }.combine(showSignInSheet) { ui: ScrollUiState, showSheet: Boolean ->
        ui.copy(showSignInSheet = showSheet)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        // REVERT-HASLOADED (2/3): was ScrollUiState()
        initialValue = ScrollUiState(hasLoaded = false)
    )

    init {
        viewModelScope.launch {
            val restoredSection = positionStore.getLastSection()
            // Defensive: nothing should set section before this. The section pill
            // only appears once section is set, so the user can't tap first.
            if (section.value == null) {
                section.value = restoredSection
                enter(restoredSection)
            }
        }
        viewModelScope.launch {
            // auto retry
            networkMonitor.isOnline
                .drop(1)
                .collect { online: Boolean ->
                    if (online && tail.value is TailState.Failed) {
                        Log.d("VM", "back online, retrying")
                        loadMore()
                    }
                    if (online && beforeFailed) {
                        beforeFailed = false
                        loadBefore()
                    }
                }
        }
    }

    private var enterJob: Job? = null

    private fun enter(target: Section) {
        enterJob?.cancel()
        enterJob = viewModelScope.launch {
            // First run: onboarding already started this section's first load.
            // Join it, so the count below sees its rows and no second load starts.
            feedWarmup.awaitIfRunning()
            // With nothing stored, loadMore resumes at the saved position and
            // places the pager once the works are in.
            if (placeStart(target)) {
                // Nothing pending; without this the tail would spin forever.
                tail.value = TailState.Idle
            } else {
                loadMore()
            }
        }
    }

    /**
     * Points the pager just before the saved work. False if the list is empty.
     * Positions have gaps, so it looks for the first one at or past the saved one.
     */
    private suspend fun placeStart(target: Section): Boolean {
        val items: List<PlacedArtwork> = repository.feed(target).first()
        if (items.isEmpty()) {
            return false
        }
        val saved: Int = positionStore.getFrontier(target)
        var found: Int = items.indexOfFirst { it.position >= saved }
        if (found < 0) {
            found = items.lastIndex
        }
        val start: Int = maxOf(found - RECAP_WORKS, 0)
        // Before the pager is composed, so the landing page has its image.
        prefetch(listOf(items[start].artwork.imageUrl))
        landedOn = items[start].position
        initialPage.value = Pair(target, start)
        return true
    }

    private fun loadBefore() {
        if (beforeJob?.isActive == true) {
            return
        }
        val target: Section = section.value ?: return
        beforeJob = viewModelScope.launch {
            val outcome: LoadOutcome = try {
                repository.loadBefore(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LoadOutcome.Failed(e.message ?: "Couldn't load earlier artworks")
            }
            beforeFailed = outcome is LoadOutcome.Failed
        }
    }

    fun setFavorite(artworkId: String, isFavorite: Boolean)
    {
        viewModelScope.launch {
            repository.setFavorite(artworkId,isFavorite)
            // Asked once, and only when adding. The favorite is already saved,
            // the sheet only offers to keep it across devices.
            if (isFavorite
                && !signInPromptSource.hasAsked()
                && !authRepository.isSignedIn.first()
            ) {
                signInPromptSource.setAsked()
                showSignInSheet.value = true
            }
        }
    }

    /** Cleared before navigating, so the sheet isn't still open on return from auth. */
    fun onSignInAccepted() {
        showSignInSheet.value = false
    }

    fun onSignInDismissed() {
        showSignInSheet.value = false
    }
    fun selectSection(target: Section) {
        if (target == section.value) {
            return
        }

        loadJob?.cancel()              // an Asia load in flight is Asia's business now
        beforeJob?.cancel()
        beforeFailed = false
        landedOn = null
        initialPage.value = null       // pager must not build until the new page is known
        tail.value = TailState.Loading
        section.value = target
        enter(target)
        viewModelScope.launch {
            positionStore.setLastSection(target)
        }
    }

    fun loadMore() {
        Log.d("VM", "loadMore called, active=${loadJob?.isActive}")
        if (loadJob?.isActive == true) {
            Log.d("VM", "skipped, already loading")
            return
        }
        val target: Section = section.value ?: return

        loadJob = viewModelScope.launch {

            /**
             * previous is saved in a val first so both checks use the same value.
             * Reading tail.value twice could in principle give different answers.
             * isRetry is saved separately because after the if, tail.value has already changed,
             * so you couldn't check it again later.
             *
             */

            val previous: TailState = tail.value
            val isRetry: Boolean = previous is TailState.Failed

            if (previous is TailState.Failed) {
                tail.value = previous.copy(retrying = true)
            } else {
                tail.value = TailState.Loading
            }
            val next: TailState
            if (isRetry) {
                /**
                 * result will come after at lest MIN_RETRY_VISIBLE_MS SECONDS
                 * IF RETRY İS CALLED. at least.
                 */
                next = coroutineScope {
                    val minimumTimeShouldSpentBeforeVisible: Job =
                        launch { delay(MIN_RETRY_VISIBLE_MS.milliseconds) }

                    val result: TailState = runLoad(target)
                    /**
                     * minimum.join() suspends until the timer finishes.
                     * If it already finished, this returns immediately.
                     */
                    minimumTimeShouldSpentBeforeVisible.join()
                    result
                }
            } else {
                next = runLoad(target)
            }
            // The first works of an empty list just arrived.
            if (initialPage.value?.first != target) {
                placeStart(target)
            }
            tail.value = next
        }
    }

    private suspend fun runLoad(target: Section): TailState {
        return try {
            val resumeAt: Int = positionStore.getFrontier(target)
            when (val outcome = repository.loadMore(target, resumeAt = resumeAt)) {
                LoadOutcome.Loaded -> TailState.Idle
                LoadOutcome.Exhausted -> TailState.Exhausted
                is LoadOutcome.Failed -> TailState.Failed(outcome.reason)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TailState.Failed(e.message ?: "Couldn't load more artworks")
        }
    }

    fun onPageChanged(page: Int) {
        val shown = uiState.value.section ?: return
        // The saved position is the work on screen; the loading page has none.
        // Not the landing work: it is 2 back, so saving it would drift every launch.
        val position: Int? = uiState.value.positions.getOrNull(page)
        if (position != null && position != landedOn) {
            landedOn = null
            viewModelScope.launch {
                positionStore.setFrontier(shown, position)
            }
        }
        // A failed load waits until the user is back at the very top.
        if (page <= LOAD_BEFORE_AT && (!beforeFailed || page == 0)) {
            loadBefore()
        }

        val artworks = uiState.value.artworks
        // Offset 0 keeps the current page in the list. The prefetcher cancels
        // anything not in the latest list, and enter() may have just started
        // this page's image — dropping it would throw that head start away.
        val urls = (0..2).mapNotNull { offset ->
            artworks.getOrNull(page + offset)?.imageUrl
        }
        prefetch(urls)
        // <= (not <) so landing directly on the tail placeholder page — e.g. a
        // fast fling that skips past the "within 5 of the end" pages — still
        // triggers a load instead of leaving tail stuck at Idle with nothing
        // ever fetching.

        // A failed tail is retried by its Retry button or by reconnecting, not by
        // swiping. Swipe-retries fire about once a second and keep hitting a server
        // that may be rate-limiting us.
        if (artworks.size - page <= 5 && tail.value !is TailState.Failed) {
            loadMore()
        }
    }

    fun prefetch(urls: List<String>) = prefetcher.prefetch(urls)
}