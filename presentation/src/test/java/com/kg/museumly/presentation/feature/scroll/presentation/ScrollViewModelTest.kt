package com.kg.museumly.presentation.feature.scroll.presentation

import app.cash.turbine.test
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.FeedPositionSourceInterface
import com.kg.museumly.domain.LoadOutcome
import com.kg.museumly.domain.SignInPromptSourceInterface
import com.kg.museumly.presentation.testutil.FakeArtworkPrefetcher
import com.kg.museumly.presentation.testutil.FakeFeedWarmup
import com.kg.museumly.presentation.testutil.FakeArtworkRepository
import com.kg.museumly.presentation.testutil.FakeNetworkMonitor
import com.kg.museumly.presentation.testutil.MainDispatcherRule
import com.kg.museumly.domain.model.Section
import com.kg.museumly.presentation.testutil.sampleArtwork
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Protects ScrollViewModel's state machine: the initial load must happen in
 * init (not a LaunchedEffect — README explains why), TailState must move
 * Idle -> Loading -> Idle/Failed/Exhausted and never get stuck, and the
 * overlap guard must stop a second loadMore from starting a second fetch
 * while one is already in flight. Also covers the last-viewed section: the
 * feed opens on whatever getLastSection() returns, nothing loads before that
 * read finishes, and only a user's selectSection() writes it back.
 *
 * repository/prefetcher/networkMonitor are hand-written fakes (real
 * ArtworkRepository/ArtworkPrefetcher/NetworkMonitor interfaces, trivial to
 * hold state for). positionStore is a MockK mock of the
 * FeedPositionSourceInterface interface, because the tests verify exact
 * setFrontier/setLastSection calls with coVerify.
 *
 * Robolectric-backed (rather than isReturnDefaultValues) because
 * ScrollViewModel calls android.util.Log.d directly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ScrollViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var repository: FakeArtworkRepository
    private lateinit var positionStore: FeedPositionSourceInterface
    private lateinit var prefetcher: FakeArtworkPrefetcher
    private lateinit var feedWarmup: FakeFeedWarmup
    private lateinit var networkMonitor: FakeNetworkMonitor
    private lateinit var authRepository: AuthRepository
    private lateinit var signInPromptSource: SignInPromptSourceInterface
    private val signedIn = MutableStateFlow(false)

    @Before
    fun setUp() {
        repository = FakeArtworkRepository()

        positionStore = mockk()
        coEvery { positionStore.getFrontier(any()) } returns 0
        coEvery { positionStore.setFrontier(any(), any()) } just Runs
        // First launch: nothing stored, so the feed opens on EUROPEAN.
        coEvery { positionStore.getLastSection() } returns Section.EUROPEAN
        coEvery { positionStore.setLastSection(any()) } just Runs

        prefetcher = FakeArtworkPrefetcher()
        feedWarmup = FakeFeedWarmup()
        networkMonitor = FakeNetworkMonitor(initiallyOnline = true)

        signedIn.value = false
        authRepository = mockk()
        every { authRepository.isSignedIn } returns signedIn
        signInPromptSource = mockk()
        coEvery { signInPromptSource.hasAsked() } returns false
        coEvery { signInPromptSource.setAsked() } just Runs
    }

    private fun buildViewModel(): ScrollViewModel {
        return ScrollViewModel(
            repository, positionStore, prefetcher, networkMonitor, authRepository, signInPromptSource, feedWarmup
        )
    }

    // uiState is WhileSubscribed — keep a collector alive for the whole test
    // so .value reflects settled state and onPageChanged reads the real section.
    private fun TestScope.collect(viewModel: ScrollViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
    }

    @Test
    fun `initial load happens in init when the repository is empty`() = runTest {
        repository.countValue = 0

        buildViewModel()
        advanceUntilIdle()

        assertEquals(1, repository.loadMoreCallCount)
    }

    // REVERT-HASLOADED: test for the loader-flash fix, delete with it.
    @Test
    fun `state is not loaded before anything is read, loaded once the feed emits`() = runTest {
        repository.countValue = 5

        val viewModel = buildViewModel()
        // No collector yet: the screen would be handed the initial value.
        assertFalse(viewModel.uiState.value.hasLoaded)

        collect(viewModel)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasLoaded)
    }

    @Test
    fun `existing data skips the initial load and tail settles at idle`() = runTest {
        repository.countValue = 5

        val viewModel = buildViewModel()
        advanceUntilIdle()

        assertEquals(0, repository.loadMoreCallCount)
        // uiState is WhileSubscribed(5_000) — its combine() only runs while
        // something is collecting, so .value only reflects settled state
        // once a collector exists. Turbine provides that collector.
        viewModel.uiState.test {
            assertEquals(TailState.Idle, awaitItem().tail)
        }
    }

    @Test
    fun `loadMore transitions tail from idle to loading to idle on success`() = runTest {
        repository.countValue = 5
        repository.loadMoreDelayMs = 100
        repository.loadMoreOutcome = LoadOutcome.Loaded

        val viewModel = buildViewModel()
        advanceUntilIdle()

        viewModel.uiState.test {
            assertEquals(TailState.Idle, awaitItem().tail)

            viewModel.loadMore()
            assertEquals(TailState.Loading, awaitItem().tail)

            advanceUntilIdle()
            assertEquals(TailState.Idle, awaitItem().tail)
        }
    }

    @Test
    fun `loadMore transitions tail to Failed when the repository throws`() = runTest {
        repository.countValue = 5
        repository.loadMoreDelayMs = 100
        repository.loadMoreThrows = IllegalStateException("boom")

        val viewModel = buildViewModel()
        advanceUntilIdle()

        viewModel.uiState.test {
            assertEquals(TailState.Idle, awaitItem().tail)

            viewModel.loadMore()
            assertEquals(TailState.Loading, awaitItem().tail)

            advanceUntilIdle()
            val failed = awaitItem().tail
            assertTrue(failed is TailState.Failed)
        }
    }

    @Test
    fun `a second loadMore call while one is active does not start another fetch`() = runTest {
        repository.countValue = 5
        repository.loadMoreDelayMs = 200

        val viewModel = buildViewModel()
        advanceUntilIdle()

        viewModel.loadMore()
        // loadJob is still active (mid-delay) — this call must be dropped,
        // not queued, per the Job?.isActive overlap guard.
        viewModel.loadMore()
        advanceUntilIdle()

        assertEquals(1, repository.loadMoreCallCount)
    }

    @Test
    fun `a saved position in a gap reopens two works before the next one`() = runTest {
        repository.countValue = 6
        repository.feedPositions = listOf(2, 3, 7, 11, 12, 20)
        // 9 was skipped by the server: the next held work is 11, at index 3.
        coEvery { positionStore.getFrontier(Section.EUROPEAN) } returns 9

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.initialPage)
    }

    @Test
    fun `an empty list resumes at the saved position and places the pager after the load`() = runTest {
        coEvery { positionStore.getFrontier(Section.EUROPEAN) } returns 340
        repository.onLoadMore = {
            repository.feedPositions = listOf(338, 339, 340, 341)
            repository.countValue = 4
        }

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        assertEquals(listOf(340), repository.resumeAts)
        assertEquals(0, viewModel.uiState.value.initialPage)
        assertEquals(listOf(338, 339, 340, 341), viewModel.uiState.value.positions)
    }

    @Test
    fun `reopening after one swipe lands on the same work`() = runTest {
        repository.countValue = 20
        // Same rule as FeedPositionSource: forward only.
        var saved = 12
        coEvery { positionStore.getFrontier(Section.EUROPEAN) } answers { saved }
        coEvery { positionStore.setFrontier(Section.EUROPEAN, any()) } answers {
            saved = maxOf(saved, secondArg<Int>())
        }

        val first = buildViewModel()
        collect(first)
        advanceUntilIdle()
        val landing: Int = first.uiState.value.initialPage!!
        first.onPageChanged(landing)
        first.onPageChanged(landing + 1)
        advanceUntilIdle()

        val second = buildViewModel()
        collect(second)
        advanceUntilIdle()

        assertEquals(landing, second.uiState.value.initialPage)
    }

    @Test
    fun `the earlier page is asked for only near the top`() = runTest {
        repository.countValue = 40
        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        viewModel.onPageChanged(6)
        advanceUntilIdle()
        assertEquals(0, repository.loadBeforeCallCount)

        viewModel.onPageChanged(5)
        advanceUntilIdle()
        assertEquals(1, repository.loadBeforeCallCount)
    }

    @Test
    fun `a failed earlier page is not retried by swiping, only at the top`() = runTest {
        repository.countValue = 40
        repository.loadBeforeOutcome = LoadOutcome.Failed("offline")
        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        viewModel.onPageChanged(4)
        advanceUntilIdle()
        viewModel.onPageChanged(3)
        advanceUntilIdle()
        assertEquals(1, repository.loadBeforeCallCount)

        viewModel.onPageChanged(0)
        advanceUntilIdle()
        assertEquals(2, repository.loadBeforeCallCount)
    }

    @Test
    fun `selecting a section loads that section`() = runTest {
        repository.countValue = 0

        val viewModel = buildViewModel()
        advanceUntilIdle()
        viewModel.selectSection(Section.ASIA)
        advanceUntilIdle()

        assertEquals(listOf(Section.EUROPEAN, Section.ASIA), repository.loadMoreSections)
    }

    @Test
    fun `selecting the section already on screen does nothing`() = runTest {
        repository.countValue = 0

        val viewModel = buildViewModel()
        advanceUntilIdle()
        viewModel.selectSection(Section.EUROPEAN)
        advanceUntilIdle()

        assertEquals(listOf(Section.EUROPEAN), repository.loadMoreSections)
        coVerify(exactly = 0) { positionStore.setLastSection(any()) }
    }

    @Test
    fun `switching sections cancels the old section's in-flight load`() = runTest {
        repository.countValue = 0
        repository.loadMoreDelayMs = 200

        val viewModel = buildViewModel()
        runCurrent()
        // European's load is mid-delay. Without the cancel in selectSection,
        // the overlap guard would drop Asia's load as "already loading".
        viewModel.selectSection(Section.ASIA)
        advanceUntilIdle()

        assertEquals(listOf(Section.EUROPEAN, Section.ASIA), repository.loadMoreSections)
    }

    @Test
    fun `initialPage is only exposed alongside the section it was computed for`() = runTest {
        repository.countValue = 20
        coEvery { positionStore.getFrontier(Section.EUROPEAN) } returns 12
        coEvery { positionStore.getFrontier(Section.ASIA) } returns 0

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()
        assertEquals(Section.EUROPEAN, viewModel.uiState.value.section)
        assertEquals(9, viewModel.uiState.value.initialPage)

        viewModel.selectSection(Section.ASIA)
        advanceUntilIdle()

        // Never European's 9 on Asia's list.
        assertEquals(Section.ASIA, viewModel.uiState.value.section)
        assertEquals(0, viewModel.uiState.value.initialPage)
    }

    @Test
    fun `a saved position past the list reopens two works before the last one`() = runTest {
        repository.countValue = 5
        coEvery { positionStore.getFrontier(Section.EUROPEAN) } returns 12

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.initialPage)
    }

    @Test
    fun `frontier is saved against the section on screen`() = runTest {
        repository.countValue = 5

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()
        viewModel.selectSection(Section.ASIA)
        advanceUntilIdle()

        viewModel.onPageChanged(3)
        advanceUntilIdle()

        coVerify(exactly = 1) { positionStore.setFrontier(Section.ASIA, 4) }
        coVerify(exactly = 0) { positionStore.setFrontier(Section.EUROPEAN, any()) }
    }

    @Test
    fun `launch opens the last viewed section`() = runTest {
        coEvery { positionStore.getLastSection() } returns Section.ASIA
        repository.countValue = 0

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        assertEquals(Section.ASIA, viewModel.uiState.value.section)
        // No European load first — the guessed default never reaches the repository.
        assertEquals(listOf(Section.ASIA), repository.loadMoreSections)
    }

    @Test
    fun `launch does not write back the section it just restored`() = runTest {
        buildViewModel()
        advanceUntilIdle()

        coVerify(exactly = 0) { positionStore.setLastSection(any()) }
    }

    @Test
    fun `selecting a section saves it as the last viewed`() = runTest {
        val viewModel = buildViewModel()
        advanceUntilIdle()
        viewModel.selectSection(Section.ASIA)
        advanceUntilIdle()

        coVerify(exactly = 1) { positionStore.setLastSection(Section.ASIA) }
    }

    @Test
    fun `nothing loads or shows until the saved section is read`() = runTest {
        val saved = CompletableDeferred<Section>()
        coEvery { positionStore.getLastSection() } coAnswers { saved.await() }
        repository.countValue = 0

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.section)
        viewModel.loadMore()
        viewModel.onPageChanged(0)
        advanceUntilIdle()
        assertEquals(0, repository.loadMoreCallCount)
        coVerify(exactly = 0) { positionStore.setFrontier(any(), any()) }

        saved.complete(Section.ASIA)
        advanceUntilIdle()

        assertEquals(Section.ASIA, viewModel.uiState.value.section)
        assertEquals(listOf(Section.ASIA), repository.loadMoreSections)
    }

    @Test
    fun `entering a section prefetches the image of the page the pager opens on`() = runTest {
        // Position 3 opens the pager two works back, on index 0.
        coEvery { positionStore.getFrontier(Section.EUROPEAN) } returns 3
        val artworks = listOf(sampleArtwork("met:1"), sampleArtwork("met:2"), sampleArtwork("met:3"))
        repository.setArtworks(artworks)
        repository.countValue = artworks.size

        buildViewModel()
        advanceUntilIdle()

        assertEquals(listOf(artworks[0].imageUrl), prefetcher.prefetchedBatches.first())
    }

    @Test
    fun tapFavoritesQuicklyForTwoDifferentArtwork() = runTest {
        repository.countValue = 5
        repository.setFavoriteDelayMs = 100
        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()
        // Back to back: the first write is still in its delay when the second tap arrives.
        // The second tap must not cancel it.
        viewModel.setFavorite("met:1", true)
        viewModel.setFavorite("met:2", true)
        advanceUntilIdle()
        assertEquals(setOf("met:1", "met:2"), viewModel.uiState.value.favoriteIds)
    }

    @Test
    fun `setFavorite true puts the id in uiState and false removes it`() = runTest {
        repository.countValue = 5

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        viewModel.setFavorite("met:1", true)
        advanceUntilIdle()
        assertEquals(setOf("met:1"), viewModel.uiState.value.favoriteIds)

        viewModel.setFavorite("met:1", false)
        advanceUntilIdle()
        assertEquals(emptySet<String>(), viewModel.uiState.value.favoriteIds)
    }

    @Test
    fun `first favorite while signed out shows the sign-in sheet and records the ask`() = runTest {
        repository.countValue = 5

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        viewModel.setFavorite("met:1", true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showSignInSheet)
        assertEquals(setOf("met:1"), viewModel.uiState.value.favoriteIds)
        coVerify(exactly = 1) { signInPromptSource.setAsked() }
    }

    @Test
    fun `dismissing or accepting clears the sheet and the next favorite does not reopen it`() = runTest {
        repository.countValue = 5

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        viewModel.setFavorite("met:1", true)
        advanceUntilIdle()
        viewModel.onSignInDismissed()
        advanceUntilIdle()
        assertEquals(false, viewModel.uiState.value.showSignInSheet)

        // The real store now answers true; the mock has to say the same.
        coEvery { signInPromptSource.hasAsked() } returns true
        viewModel.setFavorite("met:2", true)
        advanceUntilIdle()
        assertEquals(false, viewModel.uiState.value.showSignInSheet)

        viewModel.onSignInAccepted()
        advanceUntilIdle()
        assertEquals(false, viewModel.uiState.value.showSignInSheet)
    }

    @Test
    fun `removing a favorite never shows the sheet`() = runTest {
        repository.countValue = 5

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        viewModel.setFavorite("met:1", false)
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.showSignInSheet)
        coVerify(exactly = 0) { signInPromptSource.setAsked() }
    }

    @Test
    fun `signed in users never see the sheet`() = runTest {
        repository.countValue = 5
        signedIn.value = true

        val viewModel = buildViewModel()
        collect(viewModel)
        advanceUntilIdle()

        viewModel.setFavorite("met:1", true)
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.showSignInSheet)
        coVerify(exactly = 0) { signInPromptSource.setAsked() }
    }
}
