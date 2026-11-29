package com.kg.museumly.presentation.preview

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.kg.museumly.presentation.feature.profile.ProfilePage
import com.kg.museumly.presentation.feature.profile.ProfileUiState

@Preview(name = "Signed out")
@Composable
fun ProfilePageSignedOutPreview()
{
    ProfilePage(
        state = ProfileUiState(visitDay = "29 Nov", visitYear = "2026", favoriteCount = 3),
        onIntent = {},
    )
}

@Preview(name = "Signed in")
@Composable
fun ProfilePageSignedInPreview()
{
    ProfilePage(
        state = ProfileUiState(
            isSignedIn = true,
            name = "Ada Lovelace",
            memberNumber = "3322",
            memberSince = "November 2026",
            visitDay = "29 Nov",
            visitYear = "2026",
            favoriteCount = 24,
        ),
        onIntent = {},
    )
}
