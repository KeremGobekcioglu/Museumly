package com.kg.museumly.presentation.preview

import androidx.compose.ui.tooling.preview.Preview

/** A normal phone, a large font, and a small phone (360 x 640 dp) with both font sizes. */
@Preview(name = "Phone", widthDp = 390)
@Preview(name = "Large font", widthDp = 390, fontScale = 1.5f)
@Preview(name = "Small phone", widthDp = 360, heightDp = 640)
@Preview(name = "Small phone, large font", widthDp = 360, heightDp = 640, fontScale = 1.5f)
internal annotation class PhonePreviews
