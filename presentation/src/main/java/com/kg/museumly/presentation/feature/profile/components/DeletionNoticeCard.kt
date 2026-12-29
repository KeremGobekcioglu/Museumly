package com.kg.museumly.presentation.feature.profile.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kg.museumly.presentation.R
import com.kg.museumly.presentation.feature.profile.DeletionNotice

private val CardBody: Color = Color(0xFF4A443B)

/** A deletion that isn't confirmed. Pending: the app is on it, so there is nothing to tap. */
@Composable
internal fun DeletionNoticeCard(
    notice: DeletionNotice,
    onSignIn: () -> Unit,
    onOpenWeb: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape: RoundedCornerShape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TicketPaper)
            .border(width = 1.dp, color = BubbleBorder, shape = shape)
            .padding(18.dp),
    ) {
        Text(
            text = noticeTitle(notice),
            fontFamily = TicketSerif,
            fontSize = 19.sp,
            color = TicketInk,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = noticeBody(notice),
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = CardBody,
        )
        if (!notice.isPending) {
            ReminderButtons(
                showSignIn = notice.isGuest,
                onSignIn = onSignIn,
                onOpenWeb = onOpenWeb,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun noticeTitle(notice: DeletionNotice): String {
    if (notice.isPending) {
        return stringResource(R.string.deletion_pending_title)
    }
    return stringResource(R.string.deletion_reminder_title)
}

@Composable
private fun noticeBody(notice: DeletionNotice): String {
    val email: String = notice.maskedEmail ?: stringResource(R.string.deletion_unknown_account)
    if (notice.isPending) {
        return stringResource(R.string.deletion_pending_body, email)
    }
    if (notice.isGuest) {
        return stringResource(R.string.deletion_reminder_guest, email)
    }
    if (!notice.isSameUser) {
        return stringResource(R.string.deletion_reminder_other_user, email)
    }
    if (notice.maskedEmail == null) {
        return stringResource(R.string.deletion_reminder_same_user_no_email)
    }
    return stringResource(R.string.deletion_reminder_same_user, email)
}

@Composable
private fun ReminderButtons(
    showSignIn: Boolean,
    onSignIn: () -> Unit,
    onOpenWeb: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (showSignIn) {
        Spacer(modifier = Modifier.height(14.dp))
        SignInButton(onClick = onSignIn)
    }
    Spacer(modifier = Modifier.height(16.dp))
    DashedLine()
    Spacer(modifier = Modifier.height(4.dp))
    CardTextButton(text = stringResource(R.string.deletion_web), onClick = onOpenWeb)
    CardTextButton(text = stringResource(R.string.deletion_dismiss), onClick = onDismiss)
}

// Button heights are minimums, so a label that wraps at a large font size is not cut off.
@Composable
private fun SignInButton(onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = TicketInk,
            contentColor = TicketPaper,
        ),
    ) {
        Text(
            text = stringResource(R.string.deletion_sign_in),
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun CardTextButton(text: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = TicketInk),
    ) {
        Text(text = text, textAlign = TextAlign.Center, style = TextStyle(fontSize = 15.sp))
    }
}

// Like the ticket's DashedLines, but as wide as the text.
@Composable
private fun DashedLine() {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp),
    ) {
        val y: Float = size.height / 2f
        drawLine(
            color = TicketInk.copy(alpha = 0.26f),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 2.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
        )
    }
}
