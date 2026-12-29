package com.kg.museumly.data.testutil

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/** Waits for [wanted]. When [work] ends first, its own failure is thrown: that says more than a timeout. */
suspend fun <T> awaitDuring(work: Deferred<*>, wanted: suspend () -> T): T {
    return coroutineScope {
        val waiting: Deferred<T> = async { wanted() }
        val result: T = select {
            waiting.onAwait { value: T -> value }
            work.onAwait { error("The work ended before the awaited moment") }
        }
        return@coroutineScope result
    }
}
