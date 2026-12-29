package com.kg.museumly.presentation.feature.profile.components

import androidx.compose.runtime.Composable
import com.kg.museumly.domain.DeletionResult

// The inside of a bottom sheet, like SignInSheetContent: testable without ModalBottomSheet.

@Composable
internal fun ConfirmDeletionContent(email: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    TODO("Account deletion, step 4")
}

@Composable
internal fun DeletionResultContent(result: DeletionResult, onClose: () -> Unit) {
    TODO("Account deletion, step 4")
}
