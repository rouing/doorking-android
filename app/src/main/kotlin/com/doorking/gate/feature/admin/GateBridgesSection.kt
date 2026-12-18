package com.doorking.gate.feature.admin

import androidx.compose.runtime.Composable
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GithubBridgeOtaLatest
import com.doorking.gate.core.network.isValidBridgeServerUrl as coreIsValidBridgeServerUrl
import com.doorking.gate.feature.admin.bridge.GateBridgesSectionContent as ModularGateBridgesSectionContent
import com.doorking.gate.feature.admin.bridge.bridgeUpdateVersion as modularBridgeUpdateVersion
import com.doorking.gate.feature.admin.bridge.defaultBridgeServerUrl as modularDefaultBridgeServerUrl
import com.doorking.gate.feature.admin.bridge.formatClaimCodeInput as modularFormatClaimCodeInput

/** Backwards-compatible forwarder keeping `SystemSettingsScreen.kt` and `GatePickerScreen.kt` callers intact. */
internal fun isValidBridgeServerUrl(url: String): Boolean = coreIsValidBridgeServerUrl(url)

internal fun defaultBridgeServerUrl(bridgeUrl: String?, serverUrl: String): String =
    modularDefaultBridgeServerUrl(bridgeUrl, serverUrl)

internal fun bridgeUpdateVersion(bridge: BridgeDeviceInfo, latest: GithubBridgeOtaLatest?): String? =
    modularBridgeUpdateVersion(bridge, latest)

internal fun formatClaimCodeInput(raw: String): String =
    modularFormatClaimCodeInput(raw)

@Composable
internal fun GateBridgesSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    serverUrl: String,
    bridgeUrl: String? = null,
    gateConnType: String? = null,
    onMessage: (String) -> Unit,
    onGateChanged: suspend () -> Unit = {},
) {
    ModularGateBridgesSectionContent(
        gatePhone = gatePhone,
        api = api,
        serverUrl = serverUrl,
        bridgeUrl = bridgeUrl,
        gateConnType = gateConnType,
        onMessage = onMessage,
        onGateChanged = onGateChanged,
    )
}
