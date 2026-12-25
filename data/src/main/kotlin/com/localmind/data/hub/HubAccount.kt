package com.localmind.data.hub

import android.content.Context
import androidx.core.content.edit
import com.localmind.data.KeystoreCipher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.GeneralSecurityException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The Hugging Face account of the user. The token is stored encrypted, and the key for it never leaves the
 * Keystore of the phone.
 */
@Singleton
class HubAccount @Inject constructor(@ApplicationContext context: Context) {
    private val store = context.getSharedPreferences("hugging-face", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher("hugging-face")
    private val _user = MutableStateFlow<String?>(null)

    var token: String? = null
        private set

    /** The name of the account; null without one. */
    val user: StateFlow<String?> = _user.asStateFlow()

    init {
        val secret = store.getString(TOKEN, null)
        if (secret != null) {
            try {
                token = cipher.decrypt(secret)
                _user.value = store.getString(USER, null)
            } catch (_: GeneralSecurityException) {
                signOut() // The key is gone, for example after the app was moved to another phone.
            } catch (_: IllegalArgumentException) {
                signOut()
            }
        }
    }

    fun signIn(token: String, user: String) {
        store.edit {
            putString(TOKEN, cipher.encrypt(token))
            putString(USER, user)
        }
        this.token = token
        _user.value = user
    }

    fun signOut() {
        store.edit { clear() }
        token = null
        _user.value = null
    }

    private companion object {
        const val TOKEN = "token"
        const val USER = "user"
    }
}
