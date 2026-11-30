package com.doorking.gate.core.auth

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

data class RegisteredKeyMaterial(
    val keyId: String,
    val publicKeySpkiBase64: String,
    val label: String,
)

/**
 * Manages device-bound ECDSA P-256 keypairs inside Android Keystore with `AUTH_BIOMETRIC_STRONG`.
 * Each server `keyId` is bound to its own Keystore alias (`doorking_bio_<keyId>`) so generating a
 * fresh keypair never overwrites an existing registered key before server registration succeeds.
 */
object BiometricKeyManager {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val LEGACY_KEY_ALIAS = "doorking_biometric_stepup_ec_v1"
    private const val KEY_ALIAS_PREFIX = "doorking_bio_"

    fun aliasForKeyId(keyId: String): String = "$KEY_ALIAS_PREFIX$keyId"

    fun deviceLabel(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val combined = if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model".trim()
        return combined.ifBlank { "Android" }.take(80)
    }

    /**
     * Generates a fresh hardware-backed ECDSA P-256 signing key under its own unique alias
     * (`doorking_bio_<keyId>`) without disturbing any previously registered keypair.
     */
    suspend fun generateFreshKey(): RegisteredKeyMaterial = withContext(Dispatchers.IO) {
        val keyId = "and-${UUID.randomUUID()}"
        val alias = aliasForKeyId(keyId)
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (ks.containsAlias(alias)) {
            ks.deleteEntry(alias)
        }
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            .setInvalidatedByBiometricEnrollment(true)
            .build()
        kpg.initialize(spec)
        val keyPair = kpg.generateKeyPair()
        val spki = Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)
        RegisteredKeyMaterial(
            keyId = keyId,
            publicKeySpkiBase64 = spki,
            label = deviceLabel(),
        )
    }

    /**
     * Prepares a `SHA256withECDSA` `Signature` bound to the hardware private key for [keyId]
     * (falling back to the legacy single alias only when no per-keyId alias exists yet).
     * Returns `null` if the key does not exist or was invalidated by a new biometric enrollment.
     */
    suspend fun initSigningCrypto(keyId: String? = null): Signature? = withContext(Dispatchers.IO) {
        val cleanId = keyId?.trim()?.takeIf { it.isNotBlank() }
        val candidates = buildList {
            if (cleanId != null) add(aliasForKeyId(cleanId))
            add(LEGACY_KEY_ALIAS)
        }
        val ks = runCatching { KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) } }.getOrNull()
            ?: return@withContext null
        for (alias in candidates) {
            if (!ks.containsAlias(alias)) continue
            try {
                val entry = ks.getEntry(alias, null) as? KeyStore.PrivateKeyEntry ?: continue
                val privateKey: PrivateKey = entry.privateKey
                return@withContext Signature.getInstance("SHA256withECDSA").apply {
                    initSign(privateKey)
                }
            } catch (err: Throwable) {
                if (err is KeyPermanentlyInvalidatedException) {
                    runCatching { ks.deleteEntry(alias) }
                }
            }
        }
        null
    }

    /** Signs a server-issued UTF-8 challenge using the `Signature` unlocked by `BiometricPrompt`. */
    suspend fun signChallenge(unlockedSignature: Signature, challenge: String): String = withContext(Dispatchers.IO) {
        unlockedSignature.update(challenge.toByteArray(Charsets.UTF_8))
        val derSignature = unlockedSignature.sign()
        Base64.encodeToString(derSignature, Base64.NO_WRAP)
    }

    /** Deletes the local hardware key for [keyId], or all DoorKing biometric keys if [keyId] is null. */
    suspend fun deleteLocalKey(keyId: String? = null) {
        withContext(Dispatchers.IO) {
            runCatching {
                val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
                val cleanId = keyId?.trim()?.takeIf { it.isNotBlank() }
                if (cleanId != null) {
                    val alias = aliasForKeyId(cleanId)
                    if (ks.containsAlias(alias)) ks.deleteEntry(alias)
                    return@runCatching
                }
                val aliases = ks.aliases().toList()
                for (alias in aliases) {
                    if (alias == LEGACY_KEY_ALIAS || alias.startsWith(KEY_ALIAS_PREFIX)) {
                        runCatching { ks.deleteEntry(alias) }
                    }
                }
            }
        }
    }
}
