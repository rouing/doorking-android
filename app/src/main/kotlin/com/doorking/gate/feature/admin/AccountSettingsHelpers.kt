package com.doorking.gate.feature.admin

import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.AiClientSessionDto
import com.doorking.gate.core.network.BiometricKeyInfoDto
import com.doorking.gate.core.network.FcmTokensReply
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.MeProfileDto
import com.doorking.gate.core.network.PasskeyInfoDto
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.network.SocialAccountsResponse
import com.doorking.gate.core.network.SsoIdentityDto
import com.doorking.gate.core.network.WebPushSubDto

internal data class DeviceCapabilities(val canPinWidget: Boolean = false, val biometricAvailable: Boolean = false)

internal data class AccountLoadBundle(
    val me: MeProfileDto,
    val passkeys: List<PasskeyInfoDto>,
    val biometricKeys: List<BiometricKeyInfoDto>,
    val fcm: FcmTokensReply?,
    val webPush: List<WebPushSubDto>,
    val aiClients: List<AiClientSessionDto>,
    val ssoIdentities: List<SsoIdentityDto>,
    val socialAccounts: SocialAccountsResponse?,
    val gatesByPhone: Map<String, GateInfoDto> = emptyMap(),
    val failedSections: List<String> = emptyList()
)

internal suspend inline fun <T> safeAccountCall(block: () -> T): T? = runCatchingNonFatal { block() }.getOrNull()

internal fun requiresPasswordForSocialLink(session: SessionResponse?): Boolean {
    if (session == null) return false
    return session.isResidentOnly &&
        !session.hasHiddenStaffGates &&
        session.authClass != "social_resident" &&
        session.hasPassword &&
        !session.hasPasskey
}
