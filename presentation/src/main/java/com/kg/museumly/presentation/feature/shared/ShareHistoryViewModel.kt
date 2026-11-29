package com.kg.museumly.presentation.feature.shared

// Records a share tap. Lives at nav-graph level so ShareFlowHost stays artwork-agnostic.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kg.museumly.domain.ArtworkRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ShareHistoryViewModel @Inject constructor(
    private val repo: ArtworkRepository
) : ViewModel()
{
    // Counts on tap, even if the sheet is then cancelled (agreed: ACTION_SEND can't confirm a send anyway).
    fun record(artworkId: String)
    {
        viewModelScope.launch { repo.markShared(artworkId) }
    }
}
