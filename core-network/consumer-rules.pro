# Targeted R8 Full Mode rules for @Serializable DTOs wrapped in retrofit2.Response<T>.
# Without these conditional rules, R8 Full Mode strips DTO classes whose Response.body() is
# unread and rewrites Continuation<Response<T>> to Response<Object>, while a wildcard keep
# forces hundreds of unused staff/admin DTOs into :wear.
# Note: kotlinx.serialization.Serializable Companion/serializer rules are provided by
# kotlinx-serialization-r8.pro, so com.doorking.gate.core.wear.** needs no rule here.

-if interface com.doorking.gate.core.network.DoorkingApi { *** getBiometricStepUpChallenge(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.BiometricChallengeResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** eraseBridgeCoredump(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.BridgeCoredumpEraseReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** portalBuzz(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.BuzzResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** deleteMe(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.DeleteAccountReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** verifyGateDomain(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateDomainVerifyReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** testGateEmail(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateEmailTestReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** testGateSsoProvider(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GateSsoTestReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** getGoogleSsoNonce(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.GoogleNonceResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** pulseRelay(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.PulseRelayReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** shareGate(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.ShareGateReply

-if interface com.doorking.gate.core.network.DoorkingApi { *** getSocialGoogleNonce(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SocialGoogleNonceResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** startSocialLink(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.SocialStartResponse

-if interface com.doorking.gate.core.network.DoorkingApi { *** confirmStepUpWithBiometric(...); }
-keep,allowobfuscation @kotlinx.serialization.Serializable class com.doorking.gate.core.network.StepUpResponse
