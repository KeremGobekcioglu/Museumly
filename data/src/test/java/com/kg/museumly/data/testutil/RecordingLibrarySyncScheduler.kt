package com.kg.museumly.data.testutil

import com.kg.museumly.domain.LibrarySyncScheduler

class RecordingLibrarySyncScheduler : LibrarySyncScheduler {
    var nowRequests = 0
        private set
    var afterChangeRequests = 0
        private set

    override fun requestNow() {
        nowRequests++
    }

    override fun requestAfterChange() {
        afterChangeRequests++
        onAfterChange()
    }

    var onAfterChange: () -> Unit = {}
}
