package com.kg.museumly.presentation.ui.sheet

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kg.museumly.presentation.R
import com.kg.museumly.presentation.ui.theme.LibreCaslon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// The look of SignInSheet.kt, which keeps its own copy of these values.
internal val SheetBackground: Color = Color(0xFF151413)
internal val SheetShape: RoundedCornerShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
internal val SheetTitleColor: Color = Color(0xFFF4EFE6)
internal val SheetMuted: Color = Color(0xFF9A958C)
/** Everything that deletes: the button and the crosses in the list. */
internal val SheetDanger: Color = Color(0xFFE59A86)
private val SheetHairline: Color = Color(0xFFEDE8DF).copy(alpha = 0.12f)
private val SheetHandleColor: Color = Color(0xFFEDE8DF).copy(alpha = 0.25f)
private val SheetBodyColor: Color = Color(0xFFC9C4BA)
private val SheetScrim: Color = Color.Black.copy(alpha = 0.6f)
private val MainButtonText: Color = Color(0xFF141413)

/**
 * One sheet whose content may change while it is open; [contentKey] says what is inside.
 * [needsAnswer]: only its buttons close it, not a swipe, back or a tap outside.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MuseumlySheet(
    contentKey: Any,
    onDismiss: () -> Unit,
    needsAnswer: Boolean = false,
    content: @Composable (SheetControl) -> Unit,
) {
    val sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope: CoroutineScope = rememberCoroutineScope()
    val control: SheetControl = remember(sheetState, scope) { SheetControl(scope, sheetState) }
    val handle: @Composable (() -> Unit)? = if (needsAnswer) null else { { SheetHandle() } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !needsAnswer,
        shape = SheetShape,
        containerColor = SheetBackground,
        contentColor = SheetTitleColor,
        tonalElevation = 0.dp,
        scrimColor = SheetScrim,
        dragHandle = handle,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = false,
            shouldDismissOnClickOutside = !needsAnswer,
        ),
        modifier = Modifier.sheetBorder(sheetState),
    ) {
        // Not shouldDismissOnBackPress: the sheet reads it only once, when it opens, and its
        // shrinking during a back swipe leaves the border behind.
        BackHandler {
            if (!needsAnswer) {
                control.closeThen(onDismiss)
            }
        }
        content(control)
    }
    ShowAgainForNewContent(contentKey, sheetState)
}

// Modifier.border would stay at the top of the screen: ModalBottomSheet moves the sheet inside
// this modifier, so the border has to follow the sheet's offset.
@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.sheetBorder(sheetState: SheetState): Modifier {
    return this.drawWithContent {
        drawContent()
        val width: Float = 1.dp.toPx()
        translate(top = sheetState.requireOffset()) {
            inset(width / 2f) {
                val outline: Outline = SheetShape.createOutline(size, layoutDirection, this)
                drawOutline(outline = outline, color = SheetHairline, style = Stroke(width))
            }
        }
    }
}

// A sheet that slid down stays down. When a result arrives during that swipe, the user would
// miss it and an invisible sheet would block the screen.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShowAgainForNewContent(contentKey: Any, sheetState: SheetState) {
    var shownKey: Any by remember { mutableStateOf(contentKey) }
    LaunchedEffect(contentKey) {
        if (contentKey != shownKey) {
            shownKey = contentKey
            if (sheetState.targetValue == SheetValue.Hidden) {
                sheetState.show()
            }
        }
    }
}

/**
 * What the buttons use. Both do nothing while the sheet slides down: the second tap of a double
 * tap on "Cancel" would hit the delete button that passes under the finger.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Stable
internal class SheetControl(
    private val scope: CoroutineScope,
    private val sheetState: SheetState,
) {
    /** The sheet stays open for the content that follows. */
    fun act(action: () -> Unit) {
        if (!isClosing()) {
            action()
        }
    }

    fun closeThen(action: () -> Unit) {
        if (isClosing()) {
            return
        }
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            // Still visible: the user caught it, or new content brought it back.
            if (!sheetState.isVisible) {
                action()
            }
        }
    }

    private fun isClosing(): Boolean {
        return sheetState.targetValue == SheetValue.Hidden
    }
}

@Composable
internal fun SheetHandle() {
    Box(
        modifier = Modifier
            .padding(top = 12.dp)
            .size(width = 36.dp, height = 4.dp)
            .background(SheetHandleColor, CircleShape),
    )
}

/** Padding and spacing of every sheet. Scrolls when the sheet is taller than the phone. */
@Composable
internal fun SheetContent(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        content = content,
    )
}

/** A title, a text and "OK". */
@Composable
internal fun SheetMessage(title: String, body: String, onClose: () -> Unit) {
    SheetContent {
        SheetText(title = title, body = body)
        SheetMainButton(text = stringResource(R.string.delete_ok), onClick = onClose)
    }
}

@Composable
internal fun SheetText(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            color = SheetTitleColor,
            style = TextStyle(
                fontFamily = LibreCaslon,
                fontWeight = FontWeight.Normal,
                fontSize = 26.sp,
            ),
        )
        Text(
            text = body,
            color = SheetBodyColor,
            style = TextStyle(fontSize = 15.sp, lineHeight = 22.5.sp),
        )
    }
}

@Composable
internal fun SheetButtons(content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

// Button heights are minimums, so a label that wraps at a large font size is not cut off.
@Composable
internal fun SheetMainButton(text: String, onClick: () -> Unit, color: Color = SheetTitleColor) {
    Button(
        onClick = onClick,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = MainButtonText),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
    ) {
        Text(
            text = text,
            textAlign = TextAlign.Center,
            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
        )
    }
}

@Composable
internal fun SheetSecondButton(text: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        shape = CircleShape,
        colors = ButtonDefaults.textButtonColors(contentColor = SheetBodyColor),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(text = text, textAlign = TextAlign.Center, style = TextStyle(fontSize = 15.sp))
    }
}

@Composable
internal fun SheetSmallText(text: String) {
    Text(
        text = text,
        color = SheetMuted,
        textAlign = TextAlign.Center,
        style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
        modifier = Modifier.fillMaxWidth(),
    )
}
