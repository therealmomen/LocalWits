package com.localmind.data.memory

import com.localmind.data.chat.ChatRepository
import com.localmind.data.chat.InvalidExportException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/** The password is wrong or the file is damaged. These two cannot be told apart. */
class WrongPasswordException : Exception()

/** All chats and what is remembered, in one file that only the password opens. */
@Singleton
class Backup @Inject constructor(private val chats: ChatRepository, private val memory: Memory) {
    class Restored(val chats: Int, val facts: Int)

    suspend fun create(password: String): ByteArray {
        val content = Content(chats.export(), memory.all().map { SavedFact(it.text, it.createdAt, it.updatedAt, it.previous) })
        return withContext(Dispatchers.Default) { lock(Json.encodeToString(content).encodeToByteArray(), password) }
    }

    /** Adds what is in the file to what is here. Throws [InvalidExportException] and [WrongPasswordException]. */
    suspend fun restore(file: ByteArray, password: String): Restored {
        val content = withContext(Dispatchers.Default) {
            try {
                json.decodeFromString<Content>(unlock(file, password).decodeToString())
            } catch (_: SerializationException) {
                throw InvalidExportException()
            }
        }
        // The chats come first: when they are not valid, nothing has changed.
        return Restored(chats.import(content.chats), memory.restore(content.facts.map { Fact(text = it.text, createdAt = it.createdAt, updatedAt = it.updatedAt, previous = it.previous) }))
    }

    @Serializable
    private class Content(val chats: String, val facts: List<SavedFact> = emptyList())

    @Serializable
    private class SavedFact(val text: String, val createdAt: Long, val updatedAt: Long, val previous: String = "")

    internal companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val START = "LocalWits1".encodeToByteArray()
        private const val SALT = 16
        private const val NONCE = 12

        /** As OWASP recommends for this method. */
        private const val ROUNDS = 600_000

        fun lock(content: ByteArray, password: String): ByteArray {
            val salt = ByteArray(SALT + NONCE).also { SecureRandom().nextBytes(it) }
            return START + salt + cipher(Cipher.ENCRYPT_MODE, password, salt).doFinal(content)
        }

        fun unlock(file: ByteArray, password: String): ByteArray {
            val begin = START.size + SALT + NONCE
            if (file.size <= begin || !file.copyOf(START.size).contentEquals(START)) throw InvalidExportException()
            return try {
                cipher(Cipher.DECRYPT_MODE, password, file.copyOfRange(START.size, begin)).doFinal(file, begin, file.size - begin)
            } catch (_: GeneralSecurityException) {
                throw WrongPasswordException()
            }
        }

        private fun cipher(mode: Int, password: String, salt: ByteArray): Cipher {
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt.copyOf(SALT), ROUNDS, 256)).encoded
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, salt.copyOfRange(SALT, SALT + NONCE)))
                updateAAD(START)
            }
        }
    }
}
