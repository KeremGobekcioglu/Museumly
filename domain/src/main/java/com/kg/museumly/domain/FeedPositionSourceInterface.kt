package com.kg.museumly.domain

import com.kg.museumly.domain.model.Section

interface FeedPositionSourceInterface {

    /** Always returns a valid section; EUROPEAN on first launch. */
    suspend fun getLastSection(): Section
    suspend fun setLastSection(section: Section)

    /** Furthest server position reached in [section]; 0 if never visited. */
    suspend fun getFrontier(section: Section) : Int

    /** Forward only: a lower [position] than the stored one is ignored. */
    suspend fun setFrontier(section: Section, position: Int)

    /**
     * Whether the user has completed a tap/pinch into inspect mode this
     * session. One-way within the session: once true, InspectHint stops
     * showing until the app is relaunched.
     */
    fun hasInspected(): Boolean
    fun setInspected()
}
