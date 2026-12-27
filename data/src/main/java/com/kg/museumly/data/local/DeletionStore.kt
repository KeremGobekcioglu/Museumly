package com.kg.museumly.data.local

import com.google.crypto.tink.Aead
import com.kg.museumly.domain.DeletionStoreInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

// Both backup rule files exclude this name: change them together.
internal const val ACCOUNT_DELETIONS_FILE: String = "account_deletions.json"

internal fun createDeletionStore(
    file: File,
    aead: Aead,
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
): DeletionStoreInterface {
    TODO("Account deletion, step 2")
}
