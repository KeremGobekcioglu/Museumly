package com.kg.museumly.domain

interface LocalAccountDataCleaner {
    /** Removes everything this account keeps on the phone. Safe to run again. photoUrl comes from the deletion record. */
    suspend fun clean(userId: String, photoUrl: String?)
}
