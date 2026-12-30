package com.doorking.gate.core.auth

import android.os.Trace
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts short secrets (session tokens) using a hardware-backed AES-256-GCM key in AndroidKeyStore.
 * Format: Base64(12-byte IV || ciphertext || 16-byte GCM tag).
 */
interface TokenCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String?
}

class KeystoreTokenCipher internal constructor(
    private val keyAlias: String = "doorking_session_aes_gcm",
    private val keyProvider: KeyProvider
) : TokenCipher {

    constructor(keyAlias: String = "doorking_session_aes_gcm") : this(
        keyAlias = keyAlias,
        keyProvider = AndroidKeyStoreProvider(keyAlias)
    )

    internal interface KeyProvider {
        fun getOrCreateKey(): SecretKey
        fun regenerateKey(): SecretKey
    }

    @Volatile
    private var cachedKey: SecretKey? = null

    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = try {
            getOrCreateKey()
        } catch (_: KeyPermanentlyInvalidatedException) {
            regenerateKey()
        } catch (_: UnrecoverableKeyException) {
            regenerateKey()
        }
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } catch (_: KeyPermanentlyInvalidatedException) {
            cipher.init(Cipher.ENCRYPT_MODE, regenerateKey())
        } catch (_: UnrecoverableKeyException) {
            cipher.init(Cipher.ENCRYPT_MODE, regenerateKey())
        }
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return Base64.getEncoder().encodeToString(combined)
    }

    override fun decrypt(ciphertext: String): String? {
        val traceCookie = decryptTraceCookie.getAndIncrement()
        runCatchingNonFatal { Trace.beginAsyncSection("Doorking:KeystoreTokenCipher.decrypt", traceCookie) }
        return try {
            runCatchingNonFatal {
                val combined = Base64.getDecoder().decode(ciphertext)
                if (combined.size <= IV_BYTES) return null
                val iv = combined.copyOfRange(0, IV_BYTES)
                val body = combined.copyOfRange(IV_BYTES, combined.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
                String(cipher.doFinal(body), Charsets.UTF_8)
            }.onFailure {
                cachedKey = null
            }.getOrNull()
        } finally {
            runCatchingNonFatal { Trace.endAsyncSection("Doorking:KeystoreTokenCipher.decrypt", traceCookie) }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            return keyProvider.getOrCreateKey().also { cachedKey = it }
        }
    }

    private fun regenerateKey(): SecretKey = synchronized(this) {
        cachedKey = null
        keyProvider.regenerateKey().also { cachedKey = it }
    }

    private class AndroidKeyStoreProvider(private val keyAlias: String) : KeyProvider {
        override fun getOrCreateKey(): SecretKey {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = ks.getKey(keyAlias, null) as? SecretKey
            return existing ?: generateKey()
        }

        override fun regenerateKey(): SecretKey {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(keyAlias)) {
                ks.deleteEntry(keyAlias)
            }
            return generateKey()
        }

        private fun generateKey(): SecretKey {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }
    }

    private companion object {
        val decryptTraceCookie = AtomicInteger(1)
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
