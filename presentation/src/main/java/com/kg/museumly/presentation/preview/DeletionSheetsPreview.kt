package com.kg.museumly.presentation.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.presentation.feature.auth.components.FinishDeletionContent
import com.kg.museumly.presentation.feature.auth.components.StillDeletingContent
import com.kg.museumly.presentation.feature.profile.components.ConfirmDeletionContent
import com.kg.museumly.presentation.feature.profile.components.DeletingContent
import com.kg.museumly.presentation.feature.profile.components.DeletionResultContent
import com.kg.museumly.presentation.feature.profile.components.LoadErrorContent
import com.kg.museumly.presentation.ui.sheet.SheetBackground
import com.kg.museumly.presentation.ui.sheet.SheetHandle
import com.kg.museumly.presentation.ui.sheet.SheetShape

// MuseumlySheet opens its own window, which the preview pane doesn't render, so this draws its frame.
@Composable
private fun SheetFrame(hasHandle: Boolean = true, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.background(SheetBackground, SheetShape),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (hasHandle) {
            SheetHandle()
        }
        content()
    }
}

@PhonePreviews
@Composable
private fun ConfirmDeletionPreview() {
    SheetFrame {
        ConfirmDeletionContent(email = "ali@gmail.com", onConfirm = {}, onCancel = {})
    }
}

@PhonePreviews
@Composable
private fun DeletingPreview() {
    SheetFrame {
        DeletingContent(onClose = {})
    }
}

private class DeletionResults : PreviewParameterProvider<DeletionResult> {
    override val values: Sequence<DeletionResult> = DeletionResult.entries.asSequence()
}

@PhonePreviews
@Composable
private fun DeletionResultPreview(
    @PreviewParameter(DeletionResults::class) result: DeletionResult,
) {
    SheetFrame {
        DeletionResultContent(result = result, onClose = {})
    }
}

@PhonePreviews
@Composable
private fun LoadErrorPreview() {
    SheetFrame {
        LoadErrorContent(onClose = {})
    }
}

@PhonePreviews
@Composable
private fun FinishDeletionPreview() {
    SheetFrame(hasHandle = false) {
        FinishDeletionContent(onFinish = {}, onJustSignIn = {})
    }
}

@PhonePreviews
@Composable
private fun StillDeletingPreview() {
    SheetFrame {
        StillDeletingContent(onClose = {})
    }
}
