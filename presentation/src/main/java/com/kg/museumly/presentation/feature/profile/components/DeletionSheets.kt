package com.kg.museumly.presentation.feature.profile.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.presentation.R
import com.kg.museumly.presentation.feature.profile.ProfileIntent
import com.kg.museumly.presentation.feature.profile.ProfileUiState
import com.kg.museumly.presentation.ui.sheet.MuseumlySheet
import com.kg.museumly.presentation.ui.sheet.SheetButtons
import com.kg.museumly.presentation.ui.sheet.SheetContent
import com.kg.museumly.presentation.ui.sheet.SheetControl
import com.kg.museumly.presentation.ui.sheet.SheetDanger
import com.kg.museumly.presentation.ui.sheet.SheetMainButton
import com.kg.museumly.presentation.ui.sheet.SheetMessage
import com.kg.museumly.presentation.ui.sheet.SheetMuted
import com.kg.museumly.presentation.ui.sheet.SheetSecondButton
import com.kg.museumly.presentation.ui.sheet.SheetSmallText
import com.kg.museumly.presentation.ui.sheet.SheetText
import com.kg.museumly.presentation.ui.sheet.SheetTitleColor

private val ListBackground: Color = Color(0xFF0E0D0C)
private val ListText: Color = Color(0xFFEDE8DF)
private val ListBorder: Color = ListText.copy(alpha = 0.09f)
private val ListShape: RoundedCornerShape = RoundedCornerShape(20.dp)

/** What the sheet shows, and what is sent when the user closes it. */
private sealed class ProfileSheet(val closed: ProfileIntent) {
    data object LoadError : ProfileSheet(ProfileIntent.LoadErrorClosed)
    data class Result(val result: DeletionResult) : ProfileSheet(ProfileIntent.DeletionResultClosed)
    data object Working : ProfileSheet(ProfileIntent.WorkingSheetClosed)
    data class Confirm(val email: String) : ProfileSheet(ProfileIntent.DeleteCancelled)
}

private fun profileSheet(state: ProfileUiState): ProfileSheet? {
    if (state.showLoadError) {
        return ProfileSheet.LoadError
    }
    if (state.deletionResult != null) {
        return ProfileSheet.Result(state.deletionResult)
    }
    if (state.showWorkingSheet) {
        return ProfileSheet.Working
    }
    if (state.showDeleteSheet && state.deleteEmail != null) {
        return ProfileSheet.Confirm(state.deleteEmail)
    }
    return null
}

/** One sheet for the whole deletion, so confirm, working and result follow in place. */
@Composable
internal fun ProfileDeletionSheet(state: ProfileUiState, onIntent: (ProfileIntent) -> Unit) {
    val sheet: ProfileSheet = profileSheet(state) ?: return
    MuseumlySheet(contentKey = sheet, onDismiss = { onIntent(sheet.closed) }) { control: SheetControl ->
        val onClose: () -> Unit = { control.closeThen { onIntent(sheet.closed) } }
        when (sheet) {
            ProfileSheet.LoadError -> LoadErrorContent(onClose = onClose)
            is ProfileSheet.Result -> DeletionResultContent(result = sheet.result, onClose = onClose)
            ProfileSheet.Working -> DeletingContent(onClose = onClose)
            is ProfileSheet.Confirm -> ConfirmDeletionContent(
                email = sheet.email,
                onConfirm = { control.act { onIntent(ProfileIntent.DeleteConfirmed) } },
                onCancel = onClose,
            )
        }
    }
}

// The inside of a bottom sheet, like SignInSheetContent: testable without ModalBottomSheet.

@Composable
internal fun ConfirmDeletionContent(email: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    SheetContent {
        SheetText(
            title = stringResource(R.string.delete_confirm_title),
            body = stringResource(R.string.delete_confirm_body, email),
        )
        WhatHappensList()
        SheetButtons {
            SheetMainButton(
                text = stringResource(R.string.delete_account),
                onClick = onConfirm,
                color = SheetDanger,
            )
            SheetSecondButton(text = stringResource(R.string.delete_cancel), onClick = onCancel)
        }
        SheetSmallText(text = stringResource(R.string.delete_confirm_note))
    }
}

@Composable
private fun WhatHappensList() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ListBackground, ListShape)
            .border(width = 1.dp, color = ListBorder, shape = ListShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ListLine(Icons.Rounded.Close, SheetDanger, stringResource(R.string.delete_confirm_data))
        ListLine(Icons.Rounded.Close, SheetDanger, stringResource(R.string.delete_confirm_unsynced))
        ListLine(Icons.Rounded.Check, SheetMuted, stringResource(R.string.delete_confirm_google))
    }
}

@Composable
private fun ListLine(icon: ImageVector, iconColor: Color, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconColor,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = text,
            color = ListText,
            style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
        )
    }
}

@Composable
internal fun DeletingContent(onClose: () -> Unit) {
    SheetContent {
        CircularProgressIndicator(
            color = SheetTitleColor,
            trackColor = SheetTitleColor.copy(alpha = 0.22f),
            strokeWidth = 2.5.dp,
            gapSize = 0.dp,
            modifier = Modifier.size(28.dp),
        )
        SheetText(
            title = stringResource(R.string.delete_working_title),
            body = stringResource(R.string.delete_working_body),
        )
        SheetSecondButton(text = stringResource(R.string.delete_close), onClick = onClose)
    }
}

@Composable
internal fun DeletionResultContent(result: DeletionResult, onClose: () -> Unit) {
    SheetMessage(
        title = stringResource(resultTitle(result)),
        body = stringResource(resultBody(result)),
        onClose = onClose,
    )
}

// No else in both: a new result must not compile without a text.

@StringRes
private fun resultTitle(result: DeletionResult): Int {
    return when (result) {
        DeletionResult.DELETED -> R.string.delete_done_title
        DeletionResult.UNCONFIRMED -> R.string.delete_unconfirmed_title
        DeletionResult.REMOVED_FROM_DEVICE_ONLY -> R.string.delete_device_only_title
        DeletionResult.NEEDS_SIGN_IN -> R.string.delete_needs_sign_in_title
        DeletionResult.OFFLINE -> R.string.delete_offline_title
        DeletionResult.ACCOUNT_CHANGED -> R.string.delete_nothing_title
        DeletionResult.NOT_SAVED -> R.string.delete_nothing_title
    }
}

@StringRes
private fun resultBody(result: DeletionResult): Int {
    return when (result) {
        DeletionResult.DELETED -> R.string.delete_done_body
        DeletionResult.UNCONFIRMED -> R.string.delete_unconfirmed_body
        DeletionResult.REMOVED_FROM_DEVICE_ONLY -> R.string.delete_device_only_body
        DeletionResult.NEEDS_SIGN_IN -> R.string.delete_needs_sign_in_body
        DeletionResult.OFFLINE -> R.string.delete_offline_body
        DeletionResult.ACCOUNT_CHANGED -> R.string.delete_account_changed_body
        DeletionResult.NOT_SAVED -> R.string.delete_not_saved_body
    }
}

@Composable
internal fun LoadErrorContent(onClose: () -> Unit) {
    SheetMessage(
        title = stringResource(R.string.delete_load_error_title),
        body = stringResource(R.string.delete_load_error_body),
        onClose = onClose,
    )
}
