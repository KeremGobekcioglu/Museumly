package com.kg.museumly.presentation.navigation

import kotlinx.serialization.Serializable

@Serializable
object ScrollPage

// artworkId is read by name in DetailViewModel via SavedStateHandle — keep
// in sync. DetailViewModelTest fails if they drift.
@Serializable
data class DetailPage(val artworkId: String)

@Serializable
object FavoritesPage

@Serializable
object SharedPage

@Serializable
object MainPage

@Serializable
object AuthPage

@Serializable
data object OnboardingPage
@Serializable
object ErasPage

@Serializable
data object ProfilePage
@Serializable
data class EraPage(val eraId: String, val sectionId: String)