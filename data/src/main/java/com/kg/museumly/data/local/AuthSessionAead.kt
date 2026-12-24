package com.kg.museumly.data.local

import android.content.Context
import android.util.Log
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.integration.android.AndroidKeystoreKmsClient

// Both backup rule files exclude this SharedPreferences file: change them together.
private const val KEYSET_PREFS: String = "auth_session_keyset"
private const val KEYSET_NAME: String = "keyset"
private const val MASTER_KEY_URI: String = "android-keystore://museumly_auth_session_master_key"
private const val TAG: String = "AuthSessionAead"

/** Built on first use, because Keystore is slow and DataStore calls this off the main thread. */
internal class AuthSessionAead(private val context: Context) : Aead {
    private val delegate: Aead by lazy { buildAead() }

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): ByteArray {
        return delegate.encrypt(plaintext, associatedData)
    }

    override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray?): ByteArray {
        return delegate.decrypt(ciphertext, associatedData)
    }

    private fun buildAead(): Aead {
        AeadConfig.register()
        // Normal case: the saved key opens, or a first one is created.
        val firstTry: Aead? = tryKeystoreAead()
        if (firstTry != null) {
            return firstTry
        }
        // A lost master key can't be recovered, so start over with new keys.
        resetKeys()
        val secondTry: Aead? = tryKeystoreAead()
        if (secondTry != null) {
            return secondTry
        }
        // Keystore is broken on this phone: leave no unlocked key on disk.
        // The session then lasts only until the process ends.
        resetKeys()
        Log.w(TAG, "Keystore unavailable, using an in-memory key")
        val handle: KeysetHandle =
            KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM, RegistryConfiguration.get())
        return handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private fun tryKeystoreAead(): Aead? {
        try {
            val manager: AndroidKeysetManager = AndroidKeysetManager.Builder()
                .withSharedPref(context, KEYSET_NAME, KEYSET_PREFS)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
            // Without Keystore, Tink silently stores the keyset in plain text. Don't accept that.
            if (!manager.isUsingKeystore) {
                Log.w(TAG, "Tink could not use Keystore")
                return null
            }
            return manager.keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        } catch (e: Exception) {
            // Broad on purpose: Keystore also fails with vendor-specific runtime exceptions.
            Log.w(TAG, "Keyset unusable: ${e.javaClass.simpleName}")
            return null
        }
    }

    private fun resetKeys() {
        context.getSharedPreferences(KEYSET_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        try {
            AndroidKeystoreKmsClient().deleteKey(MASTER_KEY_URI)
        } catch (e: Exception) {
            Log.w(TAG, "Master key not deleted: ${e.javaClass.simpleName}")
        }
    }
}
