# Targeted R8 Full Mode rules for @Serializable DTOs wrapped in retrofit2.Response<T>.
# Without these conditional rules, R8 Full Mode strips DTO classes whose Response.body() is
# unread and rewrites Continuation<Response<T>> to Response<Object>, while a wildcard keep
# forces hundreds of unused staff/admin DTOs into :wear.
# Note: kotlinx.serialization.Serializable Companion/serializer rules are provided by
# kotlinx-serialization-r8.pro, so com.doorking.gate.core.wear.** needs no rule here.

-if interface com.doorking.gate.core.network.DoorkingApi { *** revokeAiClient(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.AiClientsReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** revokeApiKey(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.ApiKeysReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** lookupAuth(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.AuthLookupResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** getBiometricStepUpChallenge(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.BiometricChallengeResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** registerBiometricKey(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.BiometricKeysReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** portalBuzz(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.BuzzResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** testCameras(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.CameraTestReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** createApiKey(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.CreateApiKeyResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteAllSnapshots(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.DeleteSnapshotsReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteGateEmail(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.DeleteGateEmailReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** *FcmToken(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.FcmTokensReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** getGateDomain(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateDomainReply
-if interface com.doorking.gate.core.network.DoorkingApi { *** setGateDomain(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateDomainReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** verifyGateDomain(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateDomainVerifyReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** getGateEmail(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateEmailSettingsReply
-if interface com.doorking.gate.core.network.DoorkingApi { *** updateGateEmail(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateEmailSettingsReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** testGateEmail(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateEmailTestReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** updatePrefs(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GatePrefsDto

-if interface com.doorking.gate.core.network.DoorkingApi { *** applyAllGateSso(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateSsoApplyAllReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** createGateSsoProvider(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateSsoProviderReply
-if interface com.doorking.gate.core.network.DoorkingApi { *** updateGateSsoProvider(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateSsoProviderReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** testGateSsoProvider(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateSsoTestReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** shareGate(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateUsersReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** getGoogleSsoNonce(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GoogleNonceResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** checkInviteAtUrl(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.InviteCheckResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** signIn(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.LoginResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** acceptInvite(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.LoginResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** signInWithPasskey(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.LoginResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** exchangeNativeSso(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.LoginResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** signInWithGoogleIdToken(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.LoginResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** uploadGateLogo(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.LogoActionResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** updateGateLogoSettings(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.LogoActionResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteGateLogo(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.LogoActionResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** updateMe(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.MeProfileDto

-if interface com.doorking.gate.core.network.DoorkingApi { *** requestPasswordReset(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.MessageResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** resendEmailVerification(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** deletePasskey(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** changePassword(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteBiometricKey(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** addGate(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** saveCameras(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteCameras(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** runSnapshots(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** startPull(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** revertHistory(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** restorePullArchive(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteSchedule(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** runScheduleNow(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteWebhook(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** resolveSuspiciousReport(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** reviewResidentRequest(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** reportSuspiciousActivity(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteGateDomain(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteGateSsoProvider(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.OkResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** addPasskey(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.PasskeysReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** portalRerollCode(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.PortalRerollResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** setPortalVisibility(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.PortalVisibilityReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** setRelays(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.RelaysReply
-if interface com.doorking.gate.core.network.DoorkingApi { *** cancelRelayTimer(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.RelaysReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** createSchedule(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.ScheduleDto
-if interface com.doorking.gate.core.network.DoorkingApi { *** updateSchedule(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.ScheduleDto

-if interface com.doorking.gate.core.network.DoorkingApi { *** saveSettings(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SettingsSaveReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** startSso(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SsoStartResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** startSocial(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SocialStartResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** startSocialLink(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SocialStartResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** exchangeSocialNative(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SocialNativeExchangeResponse
-if interface com.doorking.gate.core.network.DoorkingApi { *** verifySocialGoogleIdToken(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SocialNativeExchangeResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** getSocialGoogleNonce(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SocialGoogleNonceResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** unlinkSocialIdentity(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SocialUnlinkResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** confirmStepUp*(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.StepUpResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** sendTestAllPush(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.TestPushReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteWebPushSubscription(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.WebPushReply
