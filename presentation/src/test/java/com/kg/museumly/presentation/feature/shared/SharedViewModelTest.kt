package com.kg.museumly.presentation.feature.shared

import com.kg.museumly.domain.model.Artwork
import com.kg.museumly.domain.model.Section
import com.kg.museumly.presentation.feature.favorites.FavoritesEffect
import com.kg.museumly.presentation.feature.favorites.FavoritesIntent
import com.kg.museumly.presentation.feature.favorites.FavoritesUIState
import com.kg.museumly.presentation.testutil.FakeArtworkRepository
import com.kg.museumly.presentation.testutil.MainDispatcherRule
import com.kg.museumly.presentation.testutil.sampleArtwork
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** Same contract as FavoritesViewModelTest, but fed by share history. */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeArtworkRepository()
    private val newestFirst: List<Artwork> = listOf(sampleArtwork("met:3"), sampleArtwork("met:2"), sampleArtwork("met:1"))

    private fun ids(artworks: List<Artwork>): List<String> = artworks.map { it.id }

    @Test
    fun `first emission fills the list and ends loading`() = runTest {
        repository.setShared(newestFirst)
        val viewModel = SharedViewModel(repository)
        advanceUntilIdle()

        assertEquals(ids(newestFirst), ids(viewModel.uiState.value.artworks))
        assertFalse(viewModel.uiState.value.isLoading)
    }

    @Test
    fun `oldest first survives a new share`() = runTest {
        repository.setShared(newestFirst)
        val viewModel = SharedViewModel(repository)
        advanceUntilIdle()
        viewModel.onIntent(FavoritesIntent.SortToggled)

        repository.setShared(listOf(sampleArtwork("met:4")) + newestFirst)
        advanceUntilIdle()

        assertEquals(listOf("met:1", "met:2", "met:3", "met:4"), ids(viewModel.uiState.value.artworks))
    }

    @Test
    fun `switching section stops listening to the previous section`() = runTest {
        val european: List<Artwork> = listOf(sampleArtwork("met:eu"))
        repository.setShared(european, Section.EUROPEAN)
        val viewModel = SharedViewModel(repository)
        advanceUntilIdle()

        viewModel.onIntent(FavoritesIntent.SectionPicked(Section.EUROPEAN))
        advanceUntilIdle()
        repository.setShared(listOf(sampleArtwork("met:other")), section = null)
        advanceUntilIdle()

        val state: FavoritesUIState = viewModel.uiState.value
        assertEquals(ids(european), ids(state.artworks))
        assertEquals(Section.EUROPEAN, state.section)
    }

    @Test
    fun `artwork click sends OpenDetail`() = runTest {
        val viewModel = SharedViewModel(repository)
        advanceUntilIdle()

        viewModel.onIntent(FavoritesIntent.ArtworkClicked("met:1"))

        assertEquals(FavoritesEffect.OpenDetail("met:1"), viewModel.effects.first())
    }
}
