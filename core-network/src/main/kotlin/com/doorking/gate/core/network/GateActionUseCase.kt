package com.doorking.gate.core.network

import com.doorking.gate.core.auth.SessionStorage

enum class GateActionDecision {
    ALLOWED,
    REQUIRES_UNLOCK,
    REQUIRES_PASSKEY
}

/**
 * Shared gate action policy evaluator enforcing biometric app lock and passkey-gated
 * resident buzz uniformly across Widget, Tile, Car, AppFunctions, and Wear surfaces.
 */
class GateActionUseCase(private val sessionStorage: SessionStorage) {

    fun evaluate(requirePasskey: Boolean = false, isUnlocked: Boolean = false): GateActionDecision = evaluate(
        biometricLockEnabled = sessionStorage.currentState().biometricLockEnabled,
        requirePasskey = requirePasskey,
        isUnlocked = isUnlocked
    )

    companion object {
        fun evaluate(
            biometricLockEnabled: Boolean,
            requirePasskey: Boolean = false,
            isUnlocked: Boolean = false
        ): GateActionDecision = when {
            biometricLockEnabled && !isUnlocked -> GateActionDecision.REQUIRES_UNLOCK
            requirePasskey -> GateActionDecision.REQUIRES_PASSKEY
            else -> GateActionDecision.ALLOWED
        }
    }
}
