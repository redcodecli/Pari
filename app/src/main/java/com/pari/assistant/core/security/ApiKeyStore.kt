package com.pari.assistant.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hardware-backed Android Keystore (AES-256-GCM) wrapper for storing the user's Gemini API key.
 * Uses noBackupFilesDir so the encrypted blob never leaves the device via backup/cloud transfer.
 * The plaintext key is NEVER logged and NEVER persisted unencrypted.
 *
 * Bug #22 fix: only deletes the stored blob when the Keystore key is permanently invalidated
 * or the blob is genuinely corrupt/tampered — never on transient I/O or lock-screen errors.
 */
@Singleton
class ApiKeyStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val keyAlias = "pari_gemini_api_key_v1"
    private val file: File = File(context.noBackupFilesDir, "gemini_key.enc")
    private val gcmTagLengthBits = 128

    private val _hasKey = MutableStateFlow(file.exists() && file.length() > 16)
    val hasKey: StateFlow<Boolean> = _hasKey.asStateFlow()

    @Volatile
    private var cachedKey: String? = null

    suspend fun saveKey(rawKey: String) = withContext(Dispatchers.IO) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            clearKey()
            return@withContext
        }
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        file.parentFile?.mkdirs()
        file.writeText(encoded, Charsets.UTF_8)
        cachedKey = trimmed
        _hasKey.value = true
    }

    suspend fun getKey(): String? = withContext(Dispatchers.IO) {
        cachedKey?.let { return@withContext it }
        if (!file.exists()) {
            _hasKey.value = false
            return@withContext null
        }
        return@withContext try {
            val raw = file.readText(Charsets.UTF_8)
            val parts = raw.split(":")
            if (parts.size != 2) {
                clearKey()
                return@withContext null
            }
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(gcmTagLengthBits, iv))
            val plain = String(cipher.doFinal(ciphertext), Charsets.UTF_8).trim()
            if (plain.isNotEmpty()) {
                cachedKey = plain
                _hasKey.value = true
                plain
            } else {
                null
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            clearKey()
            null
        } catch (_: UnrecoverableKeyException) {
            clearKey()
            null
        } catch (_: AEADBadTagException) {
            // Encrypted blob no longer matches keystore key (re-created after device reset)
            clearKey()
            null
        } catch (_: InvalidKeyException) {
            // Transient lock/auth state — preserve blob so user doesn't lose their key
            null
        } catch (_: IllegalArgumentException) {
            // Malformed Base64 blob
            clearKey()
            null
        } catch (_: Exception) {
            // Transient I/O or keystore daemon error — keep encrypted file intact
            null
        }
    }

    suspend fun clearKey() = withContext(Dispatchers.IO) {
        cachedKey = null
        if (file.exists()) {
            file.delete()
        }
        _hasKey.value = false
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
