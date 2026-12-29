package com.kg.museumly.presentation.preview

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.kg.museumly.presentation.feature.profile.DeletionNotice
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

// --- Deletions that aren't confirmed ---

private fun notice(
    userId: String = "ali",
    maskedEmail: String? = "a•••@gmail.com",
    isPending: Boolean = false,
    isGuest: Boolean = false,
    isSameUser: Boolean = false,
): DeletionNotice {
    return DeletionNotice(userId, maskedEmail, isPending, isGuest, isSameUser)
}

@Composable
private fun GuestWithNotices(vararg notices: DeletionNotice) {
    ProfilePage(
        state = ProfileUiState(visitDay = "29 Dec", visitYear = "2026", notices = notices.toList()),
        onIntent = {},
    )
}

@Composable
private fun MemberWithNotice(name: String, notice: DeletionNotice) {
    ProfilePage(
        state = ProfileUiState(
            isSignedIn = true,
            name = name,
            memberNumber = "0412",
            memberSince = "December 2026",
            visitDay = "29 Dec",
            visitYear = "2026",
            favoriteCount = 24,
            sharedCount = 7,
            notices = listOf(notice),
        ),
        onIntent = {},
    )
}

@PhonePreviews
@Composable
private fun ReminderGuestPreview() {
    GuestWithNotices(notice(isGuest = true))
}

@PhonePreviews
@Composable
private fun ReminderOtherUserPreview() {
    MemberWithNotice(name = "Bora", notice = notice())
}

@PhonePreviews
@Composable
private fun ReminderSameUserPreview() {
    MemberWithNotice(name = "Ali", notice = notice(isSameUser = true))
}

@PhonePreviews
@Composable
private fun ReminderWithoutEmailPreview() {
    MemberWithNotice(name = "Ali", notice = notice(maskedEmail = null, isSameUser = true))
}

@PhonePreviews
@Composable
private fun DeletionPendingPreview() {
    GuestWithNotices(notice(isPending = true, isGuest = true))
}

@PhonePreviews
@Composable
private fun TwoNoticesPreview() {
    GuestWithNotices(
        notice(isPending = true, isGuest = true),
        notice(userId = "bora", maskedEmail = null, isGuest = true),
    )
}
