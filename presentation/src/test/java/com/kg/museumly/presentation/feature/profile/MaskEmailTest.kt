package com.kg.museumly.presentation.feature.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Protects that the card on Profile never shows the full address of a deleted account. */
class MaskEmailTest {

    // N3
    @Test
    fun usableEmail_showsOnlyTheFirstLetterAndTheDomain() {
        assertEquals("a•••@gmail.com", maskEmail("ali@gmail.com"))
        // Hidden like a longer name, so it can't be told apart from one.
        assertEquals("a•••@x.com", maskEmail("a@x.com"))
    }

    // N3
    @Test
    fun unusableEmail_isNull() {
        for (email: String? in listOf(null, "", "   ", "ali.gmail.com", "@gmail.com", "ali@")) {
            assertNull("'$email'", maskEmail(email))
        }
    }
}
