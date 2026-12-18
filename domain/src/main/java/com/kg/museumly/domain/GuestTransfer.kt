package com.kg.museumly.domain

interface GuestTransfer {
    /** Move guest favorites and shares to the active account on startup and sign-in. */
    suspend fun observeSignIns()
}
