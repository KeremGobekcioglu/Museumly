package com.kg.museumly.presentation.feature.auth.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.presentation.R
import com.kg.museumly.presentation.feature.auth.AuthUiState
import com.kg.museumly.presentation.feature.profile.components.DeletingContent
import com.kg.museumly.presentation.feature.profile.components.DeletionResultContent
import com.kg.museumly.presentation.ui.sheet.MuseumlySheet
import com.kg.museumly.presentation.ui.sheet.SheetButtons
import com.kg.museumly.presentation.ui.sheet.SheetContent
import com.kg.museumly.presentation.ui.sheet.SheetControl
import com.kg.museumly.presentation.ui.sheet.SheetDanger
import com.kg.museumly.presentation.ui.sheet.SheetMainButton
import com.kg.museumly.presentation.ui.sheet.SheetMessage
import com.kg.museumly.presentation.ui.sheet.SheetSecondButton
import com.kg.museumly.presentation.ui.sheet.SheetSmallText
import com.kg.museumly.presentation.ui.sheet.SheetText

private sealed interface AuthSheet {
    data class Result(val result: DeletionResult) : AuthSheet
    data object Working : AuthSheet
    data object StillDeleting : AuthSheet
    data object Question : AuthSheet
}

private fun authSheet(state: AuthUiState): AuthSheet? {
    if (state.deletionResult != null) {
        return AuthSheet.Result(state.deletionResult)
    }
    if (state.showWorkingSheet) {
        return AuthSheet.Working
    }
    if (state.showStillDeleting) {
        return AuthSheet.StillDeleting
    }
    if (state.showFinishQuestion) {
        return AuthSheet.Question
    }
    return null
}

/** Like ProfileDeletionSheet: one sheet, so question, working and result follow in place. */
@Composable
internal fun AuthDeletionSheet(
    state: AuthUiState,
    onFinishDeletion: () -> Unit,
    onJustSignIn: () -> Unit,
    onStillDeletingClosed: () -> Unit,
    onWorkingSheetClosed: () -> Unit,
    onDeletionResultClosed: () -> Unit,
) {
    val sheet: AuthSheet = authSheet(state) ?: return
    val closed: () -> Unit = when (sheet) {
        is AuthSheet.Result -> onDeletionResultClosed
        AuthSheet.Working -> onWorkingSheetClosed
        AuthSheet.StillDeleting -> onStillDeletingClosed
        // Never called: only the two buttons close the question.
        AuthSheet.Question -> { {} }
    }
    MuseumlySheet(
        contentKey = sheet,
        onDismiss = closed,
        needsAnswer = sheet == AuthSheet.Question,
    ) { control: SheetControl ->
        val onClose: () -> Unit = { control.closeThen(closed) }
        when (sheet) {
            is AuthSheet.Result -> DeletionResultContent(result = sheet.result, onClose = onClose)
            AuthSheet.Working -> DeletingContent(onClose = onClose)
            AuthSheet.StillDeleting -> StillDeletingContent(onClose = onClose)
            AuthSheet.Question -> FinishDeletionContent(
                onFinish = { control.act(onFinishDeletion) },
                onJustSignIn = { control.closeThen(onJustSignIn) },
            )
        }
    }
}

@Composable
internal fun FinishDeletionContent(onFinish: () -> Unit, onJustSignIn: () -> Unit) {
    SheetContent {
        SheetText(
            title = stringResource(R.string.finish_deletion_title),
            body = stringResource(R.string.finish_deletion_body),
        )
        SheetButtons {
            SheetMainButton(
                text = stringResource(R.string.finish_deletion_confirm),
                onClick = onFinish,
                color = SheetDanger,
            )
            SheetSecondButton(
                text = stringResource(R.string.finish_deletion_sign_in),
                onClick = onJustSignIn,
            )
        }
        SheetSmallText(text = stringResource(R.string.finish_deletion_note))
    }
}

@Composable
internal fun StillDeletingContent(onClose: () -> Unit) {
    SheetMessage(
        title = stringResource(R.string.still_deleting_title),
        body = stringResource(R.string.still_deleting_body),
        onClose = onClose,
    )
}
