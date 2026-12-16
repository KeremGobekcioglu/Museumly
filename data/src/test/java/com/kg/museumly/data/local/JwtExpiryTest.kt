package com.kg.museumly.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

private fun b64(text: String): String {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
}

internal fun tokenWithPayload(payloadJson: String): String {
    return b64("""{"alg":"none"}""") + "." + b64(payloadJson) + ".sig"
}

/**
 * Protects readJwtExpiry's contract: anything that is not a readable JWT with a
 * numeric exp yields null, which AuthRepositoryImpl treats as "not signed in".
 */
class JwtExpiryTest {

    @Test
    fun subject_returnsAccountId() {
        assertEquals("user-42", readJwtSubject(tokenWithPayload("""{"sub":"user-42"}""")))
    }

    @Test
    fun missingSubject_returnsNull() {
        assertNull(readJwtSubject(tokenWithPayload("""{"exp":1000}""")))
    }

    @Test
    fun invalidSubject_returnsNull() {
        assertNull(readJwtSubject(tokenWithPayload("""{"sub":" "}""")))
        assertNull(readJwtSubject(tokenWithPayload("""{"sub":null}""")))
        assertNull(readJwtSubject(tokenWithPayload("""{"sub":42}""")))
    }

    @Test
    fun unreadableToken_returnsNoSubject() {
        assertNull(readJwtSubject("not-a-jwt"))
        assertNull(readJwtSubject("header.!!!.sig"))
        assertNull(readJwtSubject(tokenWithPayload("not json")))
        assertNull(readJwtSubject(tokenWithPayload("[]")))
    }

    @Test
    fun garbage_returnsNull() {
        assertNull(readJwtExpiry("not-a-jwt"))
    }

    @Test
    fun twoParts_returnsNull() {
        assertNull(readJwtExpiry(b64("""{"alg":"none"}""") + "." + b64("""{"exp":1}""")))
    }

    @Test
    fun payloadWithoutExp_returnsNull() {
        assertNull(readJwtExpiry(tokenWithPayload("""{"sub":"user"}""")))
    }

    @Test
    fun nowEqualToExp_isNotUsable() {
        assertFalse(isJwtUsable(tokenWithPayload("""{"exp":1000}"""), 1000L))
    }

    @Test
    fun payloadWithExp_returnsIt() {
        assertEquals(4102444800L, readJwtExpiry(tokenWithPayload("""{"exp":4102444800}""")))
    }
}
