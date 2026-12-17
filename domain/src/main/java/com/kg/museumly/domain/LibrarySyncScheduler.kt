package com.kg.museumly.domain

interface LibrarySyncScheduler {
    /** Request sync without an added delay after sign-in or foreground entry. */
    fun requestNow()

    /** Request sync after a committed library edit, allowing rapid edits to be grouped. */
    fun requestAfterChange()
}
