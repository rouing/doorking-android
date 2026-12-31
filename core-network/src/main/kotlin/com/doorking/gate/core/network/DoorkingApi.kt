package com.doorking.gate.core.network

import kotlinx.serialization.json.JsonObject
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

/**
 * Retrofit contract mirroring the `webapp/` Fastify REST API (`docs7/openapi.json` + `web/routes/`).
 */
interface DoorkingApi {

    // --- Session & Auth ---

    @GET("api/session")
    suspend fun getSession(@Query("gate") gate: String? = null): SessionResponse

    @GET
    @Headers("X-Doorking-Explicit-Url: 1")
    suspend fun getSessionAtUrl(@Url url: String): SessionResponse

    @POST("api/auth/lookup")
    suspend fun lookupAuth(@Body body: AuthLookupRequest): AuthLookupResponse

    @POST("api/session")
    suspend fun signIn(@Body body: LoginRequest): LoginResponse

    @POST("api/setup")
    @Headers("X-Client-Auth: bearer")
    suspend fun firstSetup(@Body body: FirstSetupRequest): LoginResponse

    @HTTP(method = "DELETE", path = "api/session", hasBody = true)
    suspend fun signOut(@Body body: LogoutRequest = LogoutRequest()): OkResponse

    @POST("api/session/watch-token")
    suspend fun mintWatchToken(@Body body: JsonObject = JsonObject(emptyMap())): WatchTokenReply

    @GET("api/version")
    suspend fun getVersion(): VersionReply

    @PUT("api/session/gate")
    suspend fun openGate(@Body body: OpenGateRequest): OkResponse

    @DELETE("api/session/gate")
    suspend fun closeGate(): OkResponse

    @GET("api/me")
    suspend fun getMe(): MeProfileDto

    @HTTP(method = "DELETE", path = "api/me", hasBody = true)
    suspend fun deleteMe(@Body body: DeleteAccountRequest = DeleteAccountRequest()): Response<DeleteAccountReply>

    @GET("api/me/share-invites")
    suspend fun listMyShareInvites(): ShareInvitesReply

    @POST("api/me/share-invites/{id}/accept")
    suspend fun acceptShareInvite(
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): ShareInviteReply

    @POST("api/me/share-invites/{id}/decline")
    suspend fun declineShareInvite(
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): ShareInviteReply

    @PUT("api/me")
    suspend fun updateMe(@Body body: JsonObject): MeProfileDto

    @PUT("api/me")
    suspend fun updateMe(@Body body: UpdateMeRequest): MeProfileDto

    @POST("api/me/email/resend")
    suspend fun resendEmailVerification(@Body body: JsonObject = JsonObject(emptyMap())): OkResponse

    @GET("api/me/passkeys")
    suspend fun listPasskeys(): PasskeysReply

    @POST("api/me/passkeys/options")
    suspend fun getPasskeyRegistrationOptions(@Body body: JsonObject = JsonObject(emptyMap())): JsonObject

    @POST("api/me/passkeys")
    suspend fun addPasskey(@Body body: PasskeyRegistrationRequest): PasskeysReply

    @DELETE("api/me/passkeys/{id}")
    suspend fun deletePasskey(@Path("id") id: String): OkResponse

    @POST("api/me/passkeys/approval")
    suspend fun createPasskeyApprovalCode(@Body body: JsonObject = JsonObject(emptyMap())): PasskeyApprovalCodeReply

    // --- Single Sign-On Linked Identities ---

    @GET("api/me/sso")
    suspend fun getSsoIdentities(): SsoIdentitiesReply

    @DELETE("api/me/sso/{provider}/{subject}")
    suspend fun unlinkSsoIdentity(
        @Path("provider") provider: String,
        @Path("subject") subject: String
    ): SsoIdentitiesReply

    // --- Social Login (Resident Portal) Linked Identities ---

    @GET("api/me/social")
    suspend fun getSocialAccounts(): SocialAccountsResponse

    @POST("api/me/social/start")
    suspend fun startSocialLink(@Body body: SocialLinkStartRequest): Response<SocialStartResponse>

    @DELETE("api/me/social/{provider}/{subject}")
    suspend fun unlinkSocialIdentity(
        @Path("provider") provider: String,
        @Path("subject") subject: String
    ): SocialUnlinkResponse

    // --- Push-Notification Passkey Approval ---

    @GET("api/me/passkey-approval-requests/pending")
    suspend fun getPendingPasskeyApprovals(): PendingPasskeyApprovalsReply

    @POST("api/me/passkey-approval-requests/{id}/respond")
    suspend fun respondPasskeyApproval(
        @Path("id") id: String,
        @Body body: RespondPasskeyApprovalRequest
    ): Response<JsonObject>

    // --- Android FCM Push Notifications ---

    @GET("api/me/fcm")
    suspend fun getFcmTokens(): FcmTokensReply

    @POST("api/me/fcm")
    suspend fun registerFcmToken(@Body body: RegisterFcmRequest): FcmTokensReply

    @POST("api/me/fcm/unregister")
    suspend fun unregisterFcmToken(@Body body: UnregisterFcmRequest): FcmTokensReply

    @DELETE("api/me/fcm/{id}")
    suspend fun deleteFcmToken(@Path("id") id: String): FcmTokensReply

    // --- Web Push Subscriptions (browsers, desktop PWAs) ---

    @GET("api/me/push")
    suspend fun getWebPushSubscriptions(): WebPushReply

    @DELETE("api/me/push/{id}")
    suspend fun deleteWebPushSubscription(@Path("id") id: String): WebPushReply

    @POST("api/me/push/test")
    suspend fun sendTestAllPush(@Body body: JsonObject = JsonObject(emptyMap())): TestPushReply

    @PUT("api/me/password")
    suspend fun changePassword(@Body body: ChangePasswordRequest): OkResponse

    @POST("api/password-reset/request")
    suspend fun requestPasswordReset(@Body body: PasswordResetRequest): MessageResponse

    @POST
    @Headers("X-Doorking-Explicit-Url: 1")
    suspend fun checkInviteAtUrl(@Url url: String, @Body body: InviteCheckRequest): InviteCheckResponse

    @POST("api/invite")
    suspend fun acceptInvite(@Body body: AcceptInviteRequest): LoginResponse

    @POST("api/passkey/options")
    suspend fun getPasskeySignInOptions(@Body body: JsonObject = JsonObject(emptyMap())): JsonObject

    @POST("api/passkey/session")
    suspend fun signInWithPasskey(@Body body: PasskeyAssertionRequest): LoginResponse

    @POST("api/me/step-up/options")
    suspend fun getStepUpOptions(@Body body: JsonObject = JsonObject(emptyMap())): JsonObject

    @POST("api/me/step-up")
    suspend fun confirmStepUp(@Body body: PasskeyAssertionRequest): StepUpResponse

    @POST("api/me/step-up")
    suspend fun confirmStepUpWithPassword(@Body body: StepUpPasswordRequest): StepUpResponse

    @POST("api/me/step-up/biometric/options")
    suspend fun getBiometricStepUpChallenge(@Body body: BiometricChallengeRequest): Response<BiometricChallengeResponse>

    @POST("api/me/step-up")
    suspend fun confirmStepUpWithBiometric(@Body body: StepUpBiometricSignedRequest): Response<StepUpResponse>

    @POST("api/me/biometric-keys")
    suspend fun registerBiometricKey(@Body body: RegisterBiometricKeyRequest): BiometricKeysReply

    @GET("api/me/biometric-keys")
    suspend fun listBiometricKeys(): BiometricKeysReply

    @DELETE("api/me/biometric-keys/{id}")
    suspend fun deleteBiometricKey(@Path("id") id: String): OkResponse

    @GET("api/me/ai-clients")
    suspend fun listAiClients(): AiClientsReply

    @DELETE("api/me/ai-clients/{id}")
    suspend fun revokeAiClient(@Path("id") id: String): AiClientsReply

    @POST("api/sso/start")
    suspend fun startSso(@Body body: SsoStartRequest): SsoStartResponse

    @POST("api/sso/native-exchange")
    suspend fun exchangeNativeSso(@Body body: NativeSsoExchangeRequest): LoginResponse

    @POST("api/sso/google-nonce")
    suspend fun getGoogleSsoNonce(@Body body: GoogleNonceRequest): Response<GoogleNonceResponse>

    @POST("api/sso/google-id-token")
    suspend fun signInWithGoogleIdToken(@Body body: GoogleIdTokenRequest): LoginResponse

    // --- Social Login (Resident Portal) ---

    @POST("api/social/start")
    suspend fun startSocial(@Body body: SocialStartRequest): SocialStartResponse

    @POST("api/social/native-exchange")
    suspend fun exchangeSocialNative(@Body body: SocialNativeExchangeRequest): SocialNativeExchangeResponse

    @POST("api/social/google-nonce")
    suspend fun getSocialGoogleNonce(@Body body: SocialGoogleNonceRequest): Response<SocialGoogleNonceResponse>

    @POST("api/social/google-id-token")
    suspend fun verifySocialGoogleIdToken(@Body body: SocialGoogleIdTokenRequest): SocialNativeExchangeResponse

    // --- Gates ---

    @GET("api/gates")
    suspend fun listGates(): GatesReply

    @POST("api/gates")
    suspend fun addGate(@Body body: AddGateRequest): OkResponse

    @POST("api/gates/dk-cloud/discover")
    suspend fun discoverAddGateDkCloudSystems(@Body body: DkCloudDiscoverAddRequest): DkCloudDiscoverReply

    @POST("api/gates/{phone}/dk-cloud/discover")
    suspend fun discoverEditGateDkCloudSystems(
        @Path("phone") phone: String,
        @Body body: DkCloudDiscoverEditRequest
    ): DkCloudDiscoverReply

    @GET("api/gate-capabilities")
    suspend fun getGateCapabilities(
        @Query("systemFamily") systemFamily: String? = null,
        @Query("connType") connType: String? = null,
        @Query("boardModel") boardModel: String? = null,
        @Query("boardRevision") boardRevision: String? = null,
        @Query("memPlus") memPlus: String? = null,
        @Query("fallbackConnType") fallbackConnType: Boolean? = null
    ): GateCapabilitiesReply

    @DELETE("api/gates/{phone}")
    suspend fun leaveGate(@Path("phone") phone: String): OkResponse

    @GET("api/gate-add")
    suspend fun getGateAddJob(): GateAddStatusReply

    // --- Staff Gate Operations ---

    @GET("api/gates/{phone}/residents")
    suspend fun getResidents(@Path("phone") phone: String): ResidentsReply

    @GET("api/gates/{phone}/residents/suggest-code")
    suspend fun suggestEntryCode(@Path("phone") phone: String, @Query("count") count: Int? = null): SuggestCodeReply

    @POST("api/gates/{phone}/residents")
    suspend fun addResident(@Path("phone") phone: String, @Body body: JsonObject): JsonObject

    @PUT("api/gates/{phone}/residents/{code}")
    suspend fun updateResident(
        @Path("phone") phone: String,
        @Path("code") code: String,
        @Body body: JsonObject
    ): JsonObject

    @DELETE("api/gates/{phone}/residents/{code}")
    suspend fun deleteResident(@Path("phone") phone: String, @Path("code") code: String): JsonObject

    @POST("api/gates/{phone}/residents/bulk")
    suspend fun bulkResidents(@Path("phone") phone: String, @Body body: BulkResidentsRequest): BulkResidentsReply

    @PUT("api/gates/{phone}/residents/{code}/note")
    suspend fun saveResidentNote(
        @Path("phone") phone: String,
        @Path("code") code: String,
        @Body body: ResidentNoteRequest
    ): OkResponse

    @POST("api/gates/{phone}/residents/instructions.pdf")
    suspend fun downloadResidentInstructionsPdf(
        @Path("phone") phone: String,
        @Body body: InstructionsPdfRequest
    ): Response<ResponseBody>

    @POST("api/gates/{phone}/working-copy/conflicts")
    suspend fun decideConflict(@Path("phone") phone: String, @Body body: ConflictDecisionRequest): JsonObject

    @GET("api/gates/{phone}/prefs")
    suspend fun getPrefs(@Path("phone") phone: String): GatePrefsDto

    @PUT("api/gates/{phone}/prefs")
    suspend fun updatePrefs(@Path("phone") phone: String, @Body body: JsonObject): GatePrefsDto

    @GET("api/gates/{phone}/cameras")
    suspend fun getCameras(@Path("phone") phone: String): CameraSettingsReply

    @PUT("api/gates/{phone}/cameras")
    suspend fun saveCameras(@Path("phone") phone: String, @Body body: JsonObject): OkResponse

    @DELETE("api/gates/{phone}/cameras")
    suspend fun deleteCameras(@Path("phone") phone: String): OkResponse

    @POST("api/gates/{phone}/cameras/test")
    suspend fun testCameras(
        @Path("phone") phone: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): CameraTestReply

    @GET("api/gates/{phone}/snapshots")
    suspend fun getSnapshots(@Path("phone") phone: String): SnapshotsReply

    @DELETE("api/gates/{phone}/snapshots")
    suspend fun deleteAllSnapshots(@Path("phone") phone: String): DeleteSnapshotsReply

    @POST("api/gates/{phone}/snapshots/run")
    suspend fun runSnapshots(
        @Path("phone") phone: String,
        @Body body: SnapshotRunRequest = SnapshotRunRequest()
    ): OkResponse

    @POST("api/gates/{phone}/snapshots/stop")
    suspend fun stopSnapshots(@Path("phone") phone: String, @Body body: JsonObject = JsonObject(emptyMap())): JsonObject

    @GET("api/gates/{phone}/data")
    suspend fun getData(@Path("phone") phone: String, @Query("before") before: Long? = null): DataReply

    @GET("api/gates/{phone}/job")
    suspend fun getJob(@Path("phone") phone: String): JobDto

    @POST("api/gates/{phone}/pull")
    suspend fun startPull(@Path("phone") phone: String, @Body body: PullRequest): OkResponse

    @GET("api/gates/{phone}/send")
    suspend fun previewSend(@Path("phone") phone: String): SendPreviewDto

    @POST("api/gates/{phone}/send")
    suspend fun startSend(
        @Path("phone") phone: String,
        @Body body: StartSendRequest = StartSendRequest(confirm = true)
    ): OkResponse

    @DELETE("api/gates/{phone}/working-copy")
    suspend fun resetWorkingCopy(@Path("phone") phone: String): OkResponse

    @GET("api/gates/{phone}/relays")
    suspend fun getRelays(@Path("phone") phone: String): RelaysReply

    @PUT("api/gates/{phone}/relays")
    suspend fun setRelays(@Path("phone") phone: String, @Body body: JsonObject): RelaysReply

    @POST("api/gates/{phone}/relays/{relay}/pulse")
    suspend fun pulseRelay(
        @Path("phone") phone: String,
        @Path("relay") relay: Int,
        @Body body: PulseRelayRequest = PulseRelayRequest()
    ): Response<PulseRelayReply>

    @DELETE("api/gates/{phone}/relays/{relay}/timer")
    suspend fun cancelRelayTimer(@Path("phone") phone: String, @Path("relay") relay: Int): RelaysReply

    @DELETE("api/gates/{phone}/relays/{relay}/hold-record")
    suspend fun removeRelayHoldRecord(@Path("phone") phone: String, @Path("relay") relay: Int): RelayHoldsReply

    @GET("api/gates/{phone}/history")
    suspend fun getHistory(@Path("phone") phone: String): HistoryReply

    @POST("api/gates/{phone}/history/{id}/revert")
    suspend fun revertHistory(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): OkResponse

    @GET("api/gates/{phone}/pull-archive")
    suspend fun getPullArchive(@Path("phone") phone: String): PullArchiveReply

    @GET("api/gates/{phone}/pull-archive/{id}/diff")
    suspend fun diffPullArchive(@Path("phone") phone: String, @Path("id") id: Long): PullArchiveDiffReply

    @POST("api/gates/{phone}/pull-archive/{id}/restore")
    suspend fun restorePullArchive(
        @Path("phone") phone: String,
        @Path("id") id: Long,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): OkResponse

    @GET("api/gates/{phone}/audit")
    suspend fun getAudit(@Path("phone") phone: String, @Query("days") days: Int = 90): AccessAuditReply

    @GET("api/gates/{phone}/schedules")
    suspend fun getSchedules(@Path("phone") phone: String): SchedulesReply

    @POST("api/gates/{phone}/schedules")
    suspend fun createSchedule(@Path("phone") phone: String, @Body body: ScheduleInputDto): ScheduleDto

    @PUT("api/gates/{phone}/schedules/{id}")
    suspend fun updateSchedule(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: ScheduleInputDto
    ): ScheduleDto

    @DELETE("api/gates/{phone}/schedules/{id}")
    suspend fun deleteSchedule(@Path("phone") phone: String, @Path("id") id: String): OkResponse

    @POST("api/gates/{phone}/schedules/{id}/run")
    suspend fun runScheduleNow(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): OkResponse

    @GET("api/gates/{phone}/settings")
    suspend fun getSettings(@Path("phone") phone: String): SettingsReply

    @PUT("api/gates/{phone}/settings")
    suspend fun saveSettings(@Path("phone") phone: String, @Body body: Map<String, String>): SettingsSaveReply

    @GET("api/gates/{phone}/login")
    suspend fun getGateLogin(@Path("phone") phone: String): GateLoginDto

    @PUT("api/gates/{phone}/login")
    suspend fun updateGateLogin(@Path("phone") phone: String, @Body body: GateLoginUpdateRequest): Response<JsonObject>

    @GET("api/gates/{phone}/users")
    suspend fun getGateUsers(@Path("phone") phone: String): GateUsersReply

    @POST("api/gates/{phone}/users")
    suspend fun createGateUser(@Path("phone") phone: String, @Body body: CreateGateUserRequest): CreateGateUserReply

    @POST("api/gates/{phone}/share")
    suspend fun shareGate(@Path("phone") phone: String, @Body body: ShareGateRequest): Response<ShareGateReply>

    @GET("api/gates/{phone}/share-invites")
    suspend fun listGateShareInvites(@Path("phone") phone: String): ShareInvitesReply

    @DELETE("api/gates/{phone}/share-invites/{id}")
    suspend fun revokeGateShareInvite(@Path("phone") phone: String, @Path("id") id: String): ShareInvitesReply

    @DELETE("api/gates/{phone}/users/{username}")
    suspend fun removeGateUser(@Path("phone") phone: String, @Path("username") username: String): RemoveGateUserReply

    @PUT("api/gates/{phone}/users/{username}")
    suspend fun updateGateUser(
        @Path("phone") phone: String,
        @Path("username") username: String,
        @Body body: UpdateGateUserRequest
    ): UpdateGateUserReply

    @POST("api/gates/{phone}/users/{username}/force-password-reset")
    suspend fun forceGateUserPasswordReset(
        @Path("phone") phone: String,
        @Path("username") username: String,
        @Body body: ForcePasswordResetRequest = ForcePasswordResetRequest()
    ): ForcePasswordResetReply

    @DELETE("api/gates/{phone}/users/{username}/mfa")
    suspend fun clearGateUserMfa(@Path("phone") phone: String, @Path("username") username: String): ClearUserMfaReply

    @POST("api/gates/{phone}/users/{username}/invite")
    suspend fun resendGateUserInvite(
        @Path("phone") phone: String,
        @Path("username") username: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): GateUsersReply

    @GET("api/gates/{phone}/sso")
    suspend fun getGateSsoProviders(@Path("phone") phone: String): GateSsoListReply

    @POST("api/gates/{phone}/sso")
    suspend fun createGateSsoProvider(
        @Path("phone") phone: String,
        @Body body: GateSsoWriteRequest
    ): GateSsoProviderReply

    @PUT("api/gates/{phone}/sso/{id}")
    suspend fun updateGateSsoProvider(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: GateSsoWriteRequest
    ): GateSsoProviderReply

    @DELETE("api/gates/{phone}/sso/{id}")
    suspend fun deleteGateSsoProvider(@Path("phone") phone: String, @Path("id") id: String): OkResponse

    @POST("api/gates/{phone}/sso/{id}/test")
    suspend fun testGateSsoProvider(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): Response<GateSsoTestReply>

    @POST("api/gates/{phone}/sso/{id}/apply-all")
    suspend fun applyAllGateSso(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: GateSsoApplyAllRequest
    ): GateSsoApplyAllReply

    @GET("api/gates/{phone}/api-keys")
    suspend fun getApiKeys(@Path("phone") phone: String): ApiKeysReply

    @POST("api/gates/{phone}/api-keys")
    suspend fun createApiKey(@Path("phone") phone: String, @Body body: CreateApiKeyRequest): CreateApiKeyResponse

    @DELETE("api/gates/{phone}/api-keys/{id}")
    suspend fun revokeApiKey(@Path("phone") phone: String, @Path("id") id: String): ApiKeysReply

    @GET("api/gates/{phone}/webhooks")
    suspend fun getWebhooks(@Path("phone") phone: String): WebhooksReply

    @POST("api/gates/{phone}/webhooks")
    suspend fun createWebhook(@Path("phone") phone: String, @Body body: CreateWebhookRequest): JsonObject

    @DELETE("api/gates/{phone}/webhooks/{id}")
    suspend fun deleteWebhook(@Path("phone") phone: String, @Path("id") id: String): OkResponse

    @POST("api/gates/{phone}/webhooks/{id}/test")
    suspend fun testWebhook(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): JsonObject

    @GET("api/gates/{phone}/login-audit")
    suspend fun getLoginAudit(@Path("phone") phone: String): LoginAuditReply

    @GET("api/gates/{phone}/emails")
    suspend fun getGateEmails(@Path("phone") phone: String, @Query("limit") limit: Int = 50): GateEmailsReply

    @POST("api/gates/{phone}/alerts/test")
    suspend fun sendTestGateAlert(
        @Path("phone") phone: String,
        @Body body: TestAlertRequest = TestAlertRequest()
    ): TestAlertReply

    @GET("api/gates/{phone}/suspicious-reports")
    suspend fun getSuspiciousReports(@Path("phone") phone: String): SuspiciousReportsReply

    @POST("api/gates/{phone}/suspicious-reports/{id}/resolve")
    suspend fun resolveSuspiciousReport(
        @Path("phone") phone: String,
        @Path("id") id: Long,
        @Body body: ResolveReportRequest
    ): OkResponse

    @GET("api/gates/{phone}/resident-requests")
    suspend fun getAdminResidentRequests(@Path("phone") phone: String): PortalRequestsReply

    @POST("api/gates/{phone}/resident-requests/{id}/review")
    suspend fun reviewResidentRequest(
        @Path("phone") phone: String,
        @Path("id") id: Long,
        @Body body: ReviewResidentRequestBody
    ): OkResponse

    @PUT("api/gates/{phone}/logo")
    suspend fun uploadGateLogo(@Path("phone") phone: String, @Body body: LogoUploadRequest): LogoActionResponse

    @PUT("api/gates/{phone}/logo/settings")
    suspend fun updateGateLogoSettings(
        @Path("phone") phone: String,
        @Body body: LogoSettingsRequest
    ): LogoActionResponse

    @DELETE("api/gates/{phone}/logo")
    suspend fun deleteGateLogo(@Path("phone") phone: String, @Query("slot") slot: String? = null): LogoActionResponse

    @GET("api/gates/{phone}/domain")
    suspend fun getGateDomain(@Path("phone") phone: String): GateDomainReply

    @PUT("api/gates/{phone}/domain")
    suspend fun setGateDomain(@Path("phone") phone: String, @Body body: GateDomainWriteRequest): GateDomainReply

    @POST("api/gates/{phone}/domain/verify")
    suspend fun verifyGateDomain(
        @Path("phone") phone: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): Response<GateDomainVerifyReply>

    @DELETE("api/gates/{phone}/domain")
    suspend fun deleteGateDomain(@Path("phone") phone: String): OkResponse

    @GET("api/gates/{phone}/email")
    suspend fun getGateEmail(@Path("phone") phone: String): GateEmailSettingsReply

    @PUT("api/gates/{phone}/email")
    suspend fun updateGateEmail(
        @Path("phone") phone: String,
        @Body body: UpdateGateEmailRequest
    ): GateEmailSettingsReply

    @DELETE("api/gates/{phone}/email")
    suspend fun deleteGateEmail(@Path("phone") phone: String): DeleteGateEmailReply

    @POST("api/gates/{phone}/email/test")
    suspend fun testGateEmail(
        @Path("phone") phone: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): Response<GateEmailTestReply>

    @POST("api/gates/{phone}/delete-data")
    suspend fun deleteGateData(
        @Path("phone") phone: String,
        @Body body: ConfirmRequest = ConfirmRequest(true)
    ): JsonObject

    // --- Resident Self-Service Portal ---

    @GET("api/portal/gates/{phone}/me")
    suspend fun getPortalMe(@Path("phone") phone: String, @Query("code") code: String? = null): PortalMeReply

    @GET("api/portal/gates/{phone}/status")
    suspend fun getPortalStatus(@Path("phone") phone: String): PortalStatusReply

    @POST("api/portal/gates/{phone}/buzz")
    suspend fun portalBuzz(
        @Path("phone") phone: String,
        @Body body: BuzzRequest,
        @Header(DoorkingAuthInterceptor.HEADER_NO_INTERACTIVE_STEP_UP) noInteractiveStepUp: String? = null
    ): Response<BuzzResponse>

    @POST("api/portal/gates/{phone}/reroll-code")
    suspend fun portalRerollCode(@Path("phone") phone: String, @Body body: PortalCodeRequest): PortalRerollResponse

    @POST("api/portal/gates/{phone}/visibility")
    suspend fun setPortalVisibility(
        @Path("phone") phone: String,
        @Body body: PortalVisibilityRequest
    ): PortalVisibilityReply

    @GET("api/portal/gates/{phone}/activity")
    suspend fun getPortalActivity(
        @Path("phone") phone: String,
        @Query("code") code: String? = null
    ): PortalActivityReply

    @POST("api/portal/gates/{phone}/activity/report")
    suspend fun reportSuspiciousActivity(@Path("phone") phone: String, @Body body: PortalReportRequest): OkResponse

    @GET("api/portal/gates/{phone}/requests")
    suspend fun getPortalRequests(@Path("phone") phone: String): PortalRequestsReply

    @POST("api/portal/gates/{phone}/requests")
    suspend fun createPortalRequest(@Path("phone") phone: String, @Body body: CreateResidentRequestBody): JsonObject

    @POST("api/portal/gates/{phone}/instructions.pdf")
    suspend fun downloadPortalInstructionsPdf(
        @Path("phone") phone: String,
        @Body body: PortalCodeRequest
    ): Response<ResponseBody>

    // --- Gate-Owned Serial Bridges (`api/web/routes/bridges.ts`) ---

    @GET("api/gates/{phone}/bridges")
    suspend fun listBridges(@Path("phone") phone: String): BridgeListReply

    @POST("api/gates/{phone}/bridges")
    suspend fun registerBridge(@Path("phone") phone: String, @Body body: BridgeRegisterRequest): BridgeReply

    @PUT("api/gates/{phone}/bridges/{id}")
    suspend fun renameBridge(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeRenameRequest
    ): BridgeReply

    @DELETE("api/gates/{phone}/bridges/{id}")
    suspend fun forgetBridge(@Path("phone") phone: String, @Path("id") id: String): BridgeListReply

    @POST("api/gates/{phone}/bridges/{id}/identify")
    suspend fun identifyBridge(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeIdentifyRequest = BridgeIdentifyRequest()
    ): BridgeIdentifyReply

    @POST("api/gates/{phone}/bridges/{id}/revoke")
    suspend fun revokeBridge(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeRevokeRequest = BridgeRevokeRequest()
    ): BridgeReply

    @GET("api/gates/{phone}/bridges/{id}/status")
    suspend fun getBridgeStatus(@Path("phone") phone: String, @Path("id") id: String): BridgeAdminStatus

    @POST("api/gates/{phone}/bridges/{id}/radio/recover")
    suspend fun recoverBridgeRadio(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): BridgeAtResult

    @POST("api/gates/{phone}/bridges/{id}/restart")
    suspend fun restartBridge(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): JsonObject

    @POST("api/gates/{phone}/bridges/{id}/local-auth-grant")
    suspend fun createBridgeLocalAuthGrant(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeLocalAuthGrantRequest = BridgeLocalAuthGrantRequest()
    ): BridgeLocalAuthGrant

    @POST("api/gates/{phone}/bridges/{id}/local-user/reveal")
    suspend fun revealBridgeLocalUser(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): BridgeLocalUserReveal

    @GET("api/gates/{phone}/bridges/{id}/ota/status")
    suspend fun getBridgeOtaStatus(@Path("phone") phone: String, @Path("id") id: String): BridgeOtaStatusReply

    @POST("api/gates/{phone}/bridges/{id}/ota/start")
    suspend fun startBridgeOta(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeOtaStartRequest
    ): BridgeOtaStartReply

    @POST("api/gates/{phone}/bridges/{id}/ota/abort")
    suspend fun abortBridgeOta(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: JsonObject = JsonObject(emptyMap())
    ): JsonObject

    @GET("api/admin/bridge-ota/releases")
    suspend fun listBridgeOtaReleases(
        @Query("boardVariant") boardVariant: String? = null,
        @Query("gatePhone") gatePhone: String? = null
    ): BridgeOtaListReply

    @POST("api/admin/bridge-ota/releases")
    suspend fun uploadGlobalBridgeOtaRelease(@Body body: UploadGateBridgeOtaRequest): BridgeOtaReleaseReply

    @POST("api/gates/{phone}/bridges/ota/releases")
    suspend fun uploadGateBridgeOtaRelease(
        @Path("phone") phone: String,
        @Body body: UploadGateBridgeOtaRequest
    ): BridgeOtaReleaseReply

    @GET("api/bridge/ota-releases/github-latest")
    suspend fun getGithubBridgeOtaLatest(@Query("refresh") refresh: Int? = null): GithubBridgeOtaLatest

    @POST("api/bridge/ota-releases/github-import")
    suspend fun importGithubBridgeOta(@Body body: GithubBridgeOtaImportRequest): GithubBridgeOtaImportResult

    @GET("api/gates/{phone}/bridges/pending/{id}")
    suspend fun getPendingBridgeStatus(@Path("phone") phone: String, @Path("id") id: String): PendingBridgeStatus

    @GET("api/gates/{phone}/bridges/{id}/config")
    suspend fun getBridgeConfig(@Path("phone") phone: String, @Path("id") id: String): BridgeAdminConfig

    @PUT("api/gates/{phone}/bridges/{id}/config")
    suspend fun updateBridgeConfig(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeAdminConfigUpdate
    ): BridgeConfigSetReply

    @GET("api/gates/{phone}/bridges/{id}/config/trial")
    suspend fun getBridgeConfigTrial(@Path("phone") phone: String, @Path("id") id: String): BridgeConfigTrialStatus

    @GET("api/gates/{phone}/bridges/{id}/logs")
    suspend fun getBridgeLogs(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Query("since") since: Long? = null,
        @Query("max") max: Int? = null
    ): BridgeLogsPage

    @GET("api/gates/{phone}/bridges/{id}/radio")
    suspend fun getBridgeRadio(@Path("phone") phone: String, @Path("id") id: String): BridgeRadioInfo

    @PUT("api/gates/{phone}/bridges/{id}/radio")
    suspend fun updateBridgeRadio(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeRadioUpdateRequest
    ): BridgeAtResult

    @POST("api/gates/{phone}/bridges/{id}/radio/at")
    suspend fun runBridgeRadioAt(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeRadioAtRequest
    ): BridgeAtResult

    @GET("api/gates/{phone}/bridges/{id}/admin/e220")
    suspend fun getBridgeE220(@Path("phone") phone: String, @Path("id") id: String): BridgeE220Reply

    @PUT("api/gates/{phone}/bridges/{id}/admin/e220")
    suspend fun updateBridgeE220(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeE220WriteRequest
    ): BridgeE220Reply

    @POST("api/gates/{phone}/bridges/{id}/admin/ble")
    suspend fun setBridgeBle(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeBleSetRequest
    ): BridgeBleSetReply

    @GET("api/gates/{phone}/bridges/{id}/admin/rtc")
    suspend fun getBridgeRtc(@Path("phone") phone: String, @Path("id") id: String): BridgeRtcReply

    @PUT("api/gates/{phone}/bridges/{id}/admin/rtc")
    suspend fun setBridgeRtc(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeRtcSetRequest
    ): BridgeRtcReply

    @POST("api/gates/{phone}/bridges/{id}/admin/loglevel")
    suspend fun setBridgeLogLevel(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Body body: BridgeLogLevelRequest
    ): BridgeLogLevelReply

    @GET("api/gates/{phone}/bridges/{id}/admin/coredump")
    suspend fun getBridgeCoredumpSummary(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Query("format") format: String = "json"
    ): BridgeCoredumpReply

    @Streaming
    @GET("api/gates/{phone}/bridges/{id}/admin/coredump")
    suspend fun downloadBridgeCoredump(@Path("phone") phone: String, @Path("id") id: String): Response<ResponseBody>

    @DELETE("api/gates/{phone}/bridges/{id}/admin/coredump")
    suspend fun eraseBridgeCoredump(@Path("phone") phone: String, @Path("id") id: String): BridgeCoredumpEraseReply

    @GET("api/gates/{phone}/bridges/{id}/audit")
    suspend fun getBridgeAudit(
        @Path("phone") phone: String,
        @Path("id") id: String,
        @Query("limit") limit: Int? = null,
        @Query("before") before: Long? = null
    ): BridgeAuditPage

    @Streaming
    @GET("api/gates/{phone}/bridges/github-ota/app-bin")
    suspend fun downloadGithubBridgeAppBinary(
        @Path("phone") phone: String,
        @Query("variant") variant: String,
        @Query("version") version: String? = null
    ): Response<ResponseBody>

    @Streaming
    @GET("api/gates/{phone}/bridges/ota/releases/{releaseId}/bin")
    suspend fun downloadBridgeOtaReleaseBinary(
        @Path("phone") phone: String,
        @Path("releaseId") releaseId: String
    ): Response<ResponseBody>

    @GET("api/bridge/console-auth/{code}")
    suspend fun getBridgeConsoleAuth(@Path("code") code: String): BridgeConsoleAuthInfo

    @POST("api/bridge/console-auth/{code}/approve")
    suspend fun approveBridgeConsoleAuth(
        @Path("code") code: String,
        @Body body: BridgeConsoleAuthApproveRequest
    ): BridgeConsoleAuthApproveReply
}
