package com.doorking.gate.core.auth

import android.security.keystore.KeyPermanentlyInvalidatedException
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeystoreTokenCipherTest {

    private fun generateAesKey(): SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256)
    }.generateKey()

    @Test
    fun encryptAndDecryptRoundTripWithGeneratedKey() {
        val key = generateAesKey()
        val cipher = KeystoreTokenCipher(
            keyAlias = "test_alias",
            keyProvider = object : KeystoreTokenCipher.KeyProvider {
                override fun getOrCreateKey(): SecretKey = key
                override fun regenerateKey(): SecretKey = generateAesKey()
            }
        )

        val encrypted = cipher.encrypt("dks_roundtrip_token")
        assertEquals("dks_roundtrip_token", cipher.decrypt(encrypted))
        assertNull(cipher.decrypt("not-valid-base64!!!"))
    }

    @Test
    fun encryptRegeneratesKeyOnceOnKeyPermanentlyInvalidatedException() {
        var getCalls = 0
        var regenCalls = 0
        val freshKey = generateAesKey()
        val cipher = KeystoreTokenCipher(
            keyAlias = "test_alias",
            keyProvider = object : KeystoreTokenCipher.KeyProvider {
                override fun getOrCreateKey(): SecretKey {
                    getCalls += 1
                    throw KeyPermanentlyInvalidatedException("invalidated")
                }

                override fun regenerateKey(): SecretKey {
                    regenCalls += 1
                    return freshKey
                }
            }
        )

        val encrypted = cipher.encrypt("dks_recovered_1")
        assertEquals(1, getCalls)
        assertEquals(1, regenCalls)
        assertEquals("dks_recovered_1", cipher.decrypt(encrypted))
    }

    @Test
    fun encryptRegeneratesKeyOnceOnUnrecoverableKeyException() {
        var regenCalls = 0
        val freshKey = generateAesKey()
        val cipher = KeystoreTokenCipher(
            keyAlias = "test_alias",
            keyProvider = object : KeystoreTokenCipher.KeyProvider {
                override fun getOrCreateKey(): SecretKey = throw UnrecoverableKeyException("corrupted entry")

                override fun regenerateKey(): SecretKey {
                    regenCalls += 1
                    return freshKey
                }
            }
        )

        val encrypted = cipher.encrypt("dks_recovered_2")
        assertEquals(1, regenCalls)
        assertEquals("dks_recovered_2", cipher.decrypt(encrypted))
    }

    @Test(expected = IllegalStateException::class)
    fun encryptDoesNotSwallowOrRetryUnrelatedExceptions() {
        var regenCalls = 0
        val cipher = KeystoreTokenCipher(
            keyAlias = "test_alias",
            keyProvider = object : KeystoreTokenCipher.KeyProvider {
                override fun getOrCreateKey(): SecretKey = error("unexpected keystore outage")
                override fun regenerateKey(): SecretKey {
                    regenCalls += 1
                    return generateAesKey()
                }
            }
        )
        try {
            cipher.encrypt("dks_should_fail")
        } finally {
            assertEquals(0, regenCalls)
        }
    }
}
