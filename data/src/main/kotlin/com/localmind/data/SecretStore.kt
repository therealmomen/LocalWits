package com.localmind.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** Keys and passwords, encrypted with a key that never leaves the Keystore of the phone. */
@Singleton
class SecretStore @Inject constructor(@ApplicationContext context: Context) {
    private val store = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher("secrets")
    private val _names = MutableStateFlow(store.all.keys.toSet())

    /** What there is a secret for. */
    val names: StateFlow<Set<String>> = _names.asStateFlow()

    /** Null when there is none, or when its key is gone. */
    operator fun get(name: String): String? = store.getString(name, null)?.let {
        try {
            cipher.decrypt(it)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** Null or an empty text deletes the secret. */
    operator fun set(name: String, secret: String?) {
        store.edit { if (secret.isNullOrEmpty()) remove(name) else putString(name, cipher.encrypt(secret)) }
        _names.value = store.all.keys.toSet()
    }

    fun clear() {
        store.edit { clear() }
        _names.value = emptySet()
    }
}

/** Encrypts texts with a key in the Android Keystore. */
internal class KeystoreCipher(private val alias: String) {

    fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.encodeToByteArray()), Base64.NO_WRAP)
    }

    /** Throws [GeneralSecurityException] or [IllegalArgumentException] for a text from another key. */
    fun decrypt(text: String): String {
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        require(bytes.size > IV_BYTES)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
    }

    private fun key(): SecretKey {
        val keys = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keys.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
