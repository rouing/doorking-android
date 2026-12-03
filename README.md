# Doorking Gate (Android)

Native Kotlin + Jetpack Compose (Material 3) Android app for managing DoorKing telephone-entry gates through a self-hosted [DoorKing Gate Manager API](https://github.com/rouing/doorking-api).

## Screenshots

| Resident Portal | Admin Residents | Gate Activity | Live Relays |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/resident-portal.png" alt="Resident Portal" width="200" /> | <img src="docs/screenshots/admin-residents.png" alt="Admin Residents Directory" width="200" /> | <img src="docs/screenshots/transactions.png" alt="Gate Activity & Clips" width="200" /> | <img src="docs/screenshots/live-relays.png" alt="Live Relays & Timed Hold-Open" width="200" /> |

## Features

### Resident & Staff Gate Access
- **Buzz Me In Everywhere** — fast 1-tap gate opening (~1.5–2.2s non-blocking backend pulse) from the phone app, **Wear OS** watch app and widgets, home-screen widgets, Quick Settings tiles, **Android Auto**, or **Android 16+ AppFunctions** voice assistants.
- **Wear OS Companion App & Glance Wear Widgets (`:wear`)** — Wear Compose Material 3 (`androidx.wear.compose.material3` + `androidx.wear.compose.navigation3`) watch app with 1-tap Buzz Me In for named relays, 30-second auto-remasking Entry Code viewer (`WearEntryCodeScreen`), Recent Activity log (`WearActivityScreen`), Small and Large Glance Wear + Remote Compose widgets (`DoorkingWearWidget` & `WearWidgetBuzzReceiver`), and Option A Phone↔Watch Wearable Data Layer session sync (`WearSyncProtocol`, automatic push from phone on sign-in/gate selection, on-demand `"Sync from Phone"` / `"Sync to Watch"` in Account Settings, and remote watch wipe on phone sign-out).
- **Freely Resizable Multi-Relay Widget & 1×1 Shortcuts** — Jetpack Glance `GateQuickWidget` (adapts from a compact 1×1 lock tile to a multi-relay grid showing all visible relays) plus dedicated 1×1 per-relay `RelaySingleWidget` shortcuts (`RelayWidgetConfigActivity`), concurrent `"Opening…"` widget & Quick Settings tile state updates during expedited WorkManager buzz jobs (`OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST`) with dedicated `WORK_COOLDOWN_SYNC` queue isolation and `buzzInFlight` guard for automatic post-cooldown UI recovery, instant offline Refresh feedback (`RefreshGateWidgetAction`), offline-safe widget state clearing on sign-out, live widget picker previews (`providePreview`, `previewLayout`, and `GlanceAppWidgetManager.setWidgetPreviews`), and one-tap home-screen pinning from User Settings.
- **Android Quick Settings Tiles** — dynamic pull-down tiles (`GateRelayTile1Service`–`GateRelayTile4Service` managed by `GateRelayTileManager`, enabling one tile per visible relay), `onStartListening` session pre-warming when the Quick Settings shade opens for instant 1-tap response, lock-screen masked tile labels (`isDeviceLocked` privacy protection) with `unlockAndRun` support, and one-tap tile addition via `StatusBarManager.requestAddTileService`.
- **Android 16+ AppFunctions (Gemini Voice Control)** — `androidx.appfunctions:1.0.0` + KSP (`DoorkingAppFunctionService` & `GateAppFunctionLogic`) exposing `listOpenableGateRelays`, `getGateStatus`, and `openGateRelay` (all gated by `biometricLockEnabled` when app lock is active) so on-device AI assistants can list entrances, check status, and buzz open gates.
- **Android Auto IoT** — `DoorkingCarAppService` & `ResidentGateCarScreen` (`androidx.car.app.category.IOT`, production-only `R.array.car_hosts_allowlist`) with fast 2-RTT initial load, lock/unlock state icons, live `"Waiting… %"` progress while a gate job is running, and silent background FCM `gate_sync` refresh.
- **Personal Keypad Code & Activity** — masked 4-digit code with 30-second auto-remask, one-tap copy, self-service code reroll, printable welcome PDF export (`PdfShareHelper`), personal gate activity with camera snapshots/clips, unfamiliar-activity reporting, and contact/remote change requests.

### Staff & HOA Admin
- **Top-Bar Portal Switcher, Gate Picker & History-Based Back Navigation** — staff and admins who also have a resident unit (`hasOwnPortalUnit`) can switch between the Staff Gate Console and Resident Portal from the top bar; the Gate Picker supports hold-to-leave gate removal, custom per-gate logos and accent colors, and direct access to User Settings; pressing Back steps through visited tab/sub-screen history and returns to the Staff console when the Resident Portal was opened from the switcher.
- **Custom Per-Gate Domains, Community Branding & Logos** — bind a dedicated custom domain (for example `community.example.org`) in System Settings (`SystemSettingsScreen`) with CNAME/A/AAAA and `_doorking-verify` TXT DNS verification, one-tap copy buttons, automatic HTTPS status, and safe removal warnings; configure per-gate display name, URL slug, accent color, and uploaded community logo so branding renders across the sign-in card (via custom domain host, server defaults, or email-first lookup), Gate Picker, Staff top bar, and Resident Portal.
- **Per-Gate Staff/Admin OIDC Single Sign-On** — manage per-gate OIDC identity providers in System Settings (with Google Workspace, Microsoft Entra ID, Okta, and Custom OIDC presets, multi-URI `redirectUris` copy buttons covering both hub and custom domains, client secret preservation on edit, inline **Test Discovery** endpoint verification, **Apply to all staff/admins** bulk enforcement, and per-user `ssoMode` (`off` / `optional` / `required`) in **Gate Users**); sign-in dynamically reveals matching gate SSO providers as staff or admins type their email or username (`POST /api/auth/lookup`).
- **Residents & Vendors Directory** — search, add/edit/remove entries in a local working copy (automatically hiding reserved Unit `000` and empty slots) with an upgraded Resident editor (security level, hidden directory flag, cards, and portal access), hold-to-select multi-row bulk directory actions, conflict resolution, safe non-colliding keypad code generation, and resident welcome PDF sharing.
- **Gate Control & Safe Staging** — preview field-by-field diffs before sending updates to the physical gate over DKS Cloud, with a compact `"Running"` status pill, log-parsed `%` progress bar, expandable raw connection log (`GateControlSheet`), draft `Save to working copy` / `Discard unsaved` buttons shown only when Board Settings has unsaved edits, and revertible change history (ordered Gate users → Past pulls → collapsible Email delivery log → Events in `HistoryScreen`).
- **Live Relays & Timed Hold-Open** — view live relay status, hold gates open, and set automatic release timers; admins can also configure which relays appear in the Resident Portal.
- **Gate Activity, Insights & Camera Relay Mapping** — browse access logs (with failed entry-code headlines `Entry Code · #<code/num>` and optional `hidePortalHoldNoise` filtering), view authenticated camera snapshots and H.265 clips (Coil 3 + Media3 ExoPlayer) mapped per camera channel to specific gate relays, inspect the **Daily Volume** chart tab, and audit dormant codes or unknown cards (including unknown-card camera snapshots).
- **Dahua P2P Cameras Configuration** — configure Dahua/Amcrest recorders directly inside System Settings (`SystemSettingsScreen`): recorder serial, credentials, clock offset, snapshots vs. 2-minute video mode (frame counts or video retries), transaction event filter, snapshot retention days, backfill window, up to 8 editable camera channels with per-channel relay mapping (`All relays` or specific named relays), live camera test with inline preview frames, remove camera settings, and delete saved snapshots.
- **Board & System Settings** — Facility Codes, US Holidays, Security Levels, Hold Open, factory-default-aware 2-Line/8-Line LCD Display, conditional Anti-Pass Back (with combined Scheduled Re-Sync card), **Elevators**, **Relays**, and **Gate Settings** tabs in Board Settings; unified **Gate Users** management in System Settings with Create User and Admin Edit User dialogs (role, email, phone, per-user SSO mode, force password reset, delete MFA, resend invite, and resident portal removal), **Community Branding** (display name, slug, accent color, and logo upload), **Single Sign-On (OIDC)** provider management, **Email & Gate Alerts** (extra email recipients, repeated denied entry code threshold, admin audit alerts, and Send test alert), Scheduled Transfers, Scoped API Keys, Webhooks, and Portal Review Queues.

### User Settings, Security & Platform
- **User Settings (`AccountSettingsScreen`)** — accessible from Resident, Staff, and Gate Picker views: borderless segmented Appearance selector (System / Light / Dark), Visible gate relays filter with one-tap Widget pin and Quick Settings tile add, Email & Phone, per-category Email & Push Notifications toggles (`alertPrefs`), Push devices, **Device approval code** entry, Fingerprint unlock toggle, **Fingerprint step-up keys** view and revoke list (`GET/DELETE /api/me/biometric-keys`), opt-in **Privacy & diagnostics** toggle (controlling Crashlytics, Performance Monitoring, and ad-free zero-PII Analytics across phone and paired Wear OS watch) & in-app Privacy Policy link (`<server>/privacy`), **Connected AI Clients** OAuth session/grant revoke list, **SSO identities** link/unlink management, Passkeys, and Password.
- **Onboarding, First Setup & Authentication** — no baked-in default server URL (new installs start unconfigured until you enter a server URL or tap a `doorking://signin?server=...` / `doorking://invite?server=...` / `doorking://configure?server=...` deep link from an email or web page), initial server **First Setup** flow (`FirstSetupScreen`), native `doorking://invite` deep link onboarding (`AcceptInviteScreen` with HTTPS enforcement and guided 2-step post-invite security setup: Passkey enrollment followed by Fingerprint app lock prompt), NinjaRMM-style email-first sign-in reveal (`POST /api/auth/lookup` dynamically surfacing per-gate branding and OIDC SSO buttons as you enter your email/username), password sign-in (with direct Privacy Policy link), Android Credential Manager passkeys (`PasskeyManager`), native **Sign in with Google** bottom-sheet popup (`com.google.android.libraries.identity.googleid:googleid`, `GetSignInWithGoogleOption` with Google Workspace hosted-domain filter and server-issued nonce via `POST /api/sso/google-nonce` + `POST /api/sso/google-id-token`), and resilient fallback to pinned Chrome Custom Tabs OIDC SSO (`CustomTabsService` `<queries>`, `doorking://sso/callback`, RFC 8252 PKCE, and `ssoCallbacks` replay protection) whenever Credential Manager is unavailable or lacks a matching account while respecting genuine user cancellations.
- **Immediate Biometric App Lock & Hardware Keystore Step-Up** — immediate `BiometricLockOverlay` on app launch/resume (5-second background grace period) plus **Hardware Keystore ECDSA P-256 `CryptoObject` Fingerprint Step-Up** (`BiometricKeyManager` with `AUTH_BIOMETRIC_STRONG` hardware signing), Passkey, or Password step-up confirmation (`StepUpConfirmationDialog`).
- **Push-Notification Passkey Approval** — high-priority FCM push prompts (`PasskeyApprovalDialog`) with 2-digit number matching signed via the Android Hardware Keystore to approve web or AI client sign-ins from the phone.
- **Origin-Bound Encrypted Sessions & Backup Exclusion** — long-lived mobile bearer credentials encrypted at rest with AES-256-GCM in Android Keystore (`KeystoreTokenCipher` + `EncryptedSessionStore`), origin-bound in `DoorkingAuthInterceptor` (attached only when scheme, host, and port match the configured server), and excluded from cloud backups and device-to-device transfers (`allowBackup="false"` + `@xml/data_extraction_rules`).
- **Opt-In Push, Strictly Opt-In Diagnostics & Updates** — persisted push notification opt-in/opt-out (`pushOptIn` in `EncryptedSessionStore` + `firebase_messaging_auto_init_enabled="false"` in `FirebaseHelper`, disabling auto-init and deleting the local FCM registration on opt-out or sign-out), strictly opt-in Firebase Crashlytics, Performance Monitoring (`FirebasePerfInterceptor` / `WearPerfInterceptor` with scrubbed URL paths), and ad-free zero-PII Analytics (`FirebaseHelper` & `WearFirebaseHelper`, all disabled by default in `AndroidManifest.xml`, disabled in debug builds, and synced to paired Wear OS watches with durable opt-out wiping), and Google Play Flexible In-App Updates (`PlayInAppUpdateController`).
- **Startup, Real-Time SSE, Silent Sync & Media Optimizations** — AGP 9.5 `app/src/main/baselineProfiles/` (`baseline-prof.txt` + `startup-prof.txt` with `androidx.profileinstaller`) enabling R8 startup DEX layout optimization (`optimization { enable = true }` + `app/src/main/keepRules/doorking.keep`), on-demand WorkManager initialization (`Configuration.Provider` in `DoorkingApp`), dark-mode launch theme (`res/values-night/themes.xml`), foreground Server-Sent Events streaming (`GateSseClient` for `/api/gates/:phone/events` and `/api/portal/gates/:phone/events`, delivering live `"Waiting… %"` job progress and portal status with zero tight polling and cancelling immediately on `ON_STOP`), collapsed normal-priority silent FCM `gate_sync` background updates keeping home-screen widgets, Quick Settings tiles, and Android Auto fresh without draining battery, isolated media `OkHttpClient` for Coil 3 & Media3 ExoPlayer (with bounded `DefaultLoadControl` buffers and 90-second camera test timeouts), lifecycle-paused Media3 ExoPlayer clip playback with immediate codec release on background or photo toggle, `inBitmap`-pooled downsampled `RGB_565` MJPEG live camera decoding (`LiveCameraDialog`), and manifest removal of unused `FOREGROUND_SERVICE` permissions.

## Architecture Overview

The repository is organized as a 3-module Gradle build (`settings.gradle.kts`):

- **`:core-network`** — shared Android library (`com.doorking.gate.core.network`) containing `KeystoreTokenCipher` (AndroidKeyStore AES-256-GCM), `EncryptedSessionStore` (DataStore), `DoorkingAuthInterceptor` (origin-bound `Bearer` header + `403 stepUp` / `mustChangePassword` handling), `DoorkingApi` & `ApiClientFactory` (Retrofit + `kotlinx.serialization`), `GateSseClient`, and `WearSyncProtocol` (`WearSessionSyncPayload` over paths `/doorking/session_sync`, `/doorking/request_sync`, and `/doorking/sign_out`).
- **`:app`** — phone, tablet, foldable, and Android Auto application (`com.doorking.gate`, `100000+` `versionCode` range):
  - **`DoorkingApp` & `MainActivity`** — lightweight `AppContainer` dependency injection, on-demand WorkManager `Configuration.Provider`, isolated media `OkHttpClient` + shared authenticated Coil 3 `ImageLoader`, replay-protected deep link streams (`doorking://signin`, `doorking://invite`, `doorking://configure`, and `doorking://sso/callback` via `ssoCallbacks`), `BiometricLockOverlay`, `PasskeyApprovalDialog`, `PlayInAppUpdateController`, and opt-in telemetry (`FirebaseHelper` & `FirebasePerfInterceptor`).
  - **`core/auth/` & `core/media/`** — `BiometricUnlockManager`, `BiometricKeyManager` (AndroidKeyStore ECDSA P-256 `CryptoObject` signer), `AndroidPasskeyManager` (`androidx.credentials` passkeys + `GetSignInWithGoogleOption` native Google Sign-In), `UiStepUpCoordinator`, `MediaViewerDialog` (Coil 3 + lifecycle-aware Media3 ExoPlayer), `LiveCameraDialog` (`inBitmap`-pooled downsampled `RGB_565` MJPEG stream), and `PdfShareHelper`.
  - **`navigation/` & `feature/`** — Jetpack Navigation 3 (`NavDisplay`) driving `auth/`, `gates/`, `portal/` (`ResidentPortalScreen`), `staff/` (`StaffGateShell`, `DirectoryTab`, `TransactionsTab`, `GateControlSheet`), and `admin/` (`InsightsScreen`, `HistoryScreen`, `SchedulesScreen`, `BoardSettingsScreen`, `SystemSettingsScreen`, `AccountSettingsScreen` with manual `"Sync to Watch"`).
  - **`wear/`, `widget/`, `tile/`, `car/`, `ai/`** — phone-side Wearable Data Layer sync (`WearPhoneSyncHelper` & `WearSessionSyncService`), Jetpack Glance widgets (`GateQuickWidget`, `RelaySingleWidget`, expedited `GateWidgetWorkers` with `WORK_COOLDOWN_SYNC` + `buzzInFlight` queue safety, and widget picker previews), Quick Settings tiles (`GateRelayTileService` with lock-screen label masking), Android Auto IoT (`DoorkingCarAppService`), and Android 16+ AppFunctions (`DoorkingAppFunctionService` gated by `biometricLockEnabled`).
- **`:wear`** — standalone Wear OS companion application (`com.doorking.gate`, namespace `com.doorking.gate.wear`, `100000+` `versionCode` range) built with Wear Compose Material 3 (`AppScaffold`, `ScreenScaffold`, `TransformingLazyColumn`, `EdgeButton`, `SuccessConfirmationDialog` / `FailureConfirmationDialog`), Navigation 3 (`WearRoutes`), `WearGateRepository` (resident portal + staff relay fallback with `SharedPreferencesWearSnapshotCache`), Option A Wearable Data Layer sync (`WearSyncListenerService` & `WearSyncClient`), opt-in watch diagnostics (`WearFirebaseHelper` & `WearPerfInterceptor`), and Glance Wear + Remote Compose widgets (`DoorkingWearWidget`, `DoorkingWearWidgetService`, `WearWidgetBuzzReceiver`).

## Requirements

- **Android:** API 34+ (Android 14+), compiled & targeted against Android 17 (API 37.1)
- **JDK:** 21+ (Gradle uses JVM toolchain 21)
- **Android SDK:** Platforms 37.1 + Build-Tools 37.0.0
- **Backend:** Running instance of [`doorking-api`](https://github.com/rouing/doorking-api) over HTTPS

## Local Setup & Configuration

Clone the repository and configure your local (gitignored) files:

```bash
git clone https://github.com/rouing/doorking-android.git
cd doorking-android
```

1. **Android SDK path (`local.properties`, gitignored):**
   ```properties
   sdk.dir=/path/to/Android/Sdk
   ```
2. **Release signing & optional server pre-fill (`keystore.properties`, gitignored — optional for debug builds):**
   ```properties
   storeFile=doorking-release.jks
   storePassword=YOUR_STORE_PASSWORD
   keyAlias=doorking
   keyPassword=YOUR_KEY_PASSWORD

   # Optional: Google Play automated publishing (Triple-T Gradle Play Publisher)
   playServiceAccountCredentials=/path/to/play-publisher.json
   playUniversalApkSyncScript=/path/to/sync-universal-apk.mjs
   playUniversalApkOutput=/path/to/doorking-gate.apk
   ```
   By default, the app starts with no baked-in server URL (`UNCONFIGURED_BASE_URL`) and prompts the user to enter their server address or tap a `doorking://signin?server=https%3A%2F%2Fgate.example.com` / `doorking://invite?server=https%3A%2F%2Fgate.example.com&token=...` link.
3. **Firebase Push & Diagnostics (optional, gitignored):**
   Drop your Firebase project's `google-services.json` at `app/google-services.json` (and `wear/google-services.json` for Wear OS). The Google Services, Crashlytics, and Performance plugins activate automatically when that file is present and are skipped cleanly when absent.

## Building & Testing

```bash
# Run local unit tests across :core-network, :app, and :wear
./gradlew testDebugUnitTest

# Build debug APKs (:app and :wear)
./gradlew assembleDebug

# Build signed, R8-optimized release APKs & Play App Bundles (.aab) for phone and Wear OS
./gradlew assembleRelease bundleRelease
```

### Publishing to Google Play (Optional)

```bash
# Upload phone AAB to Internal Testing (and auto-sync Play-signed universal APK when configured)
./gradlew :app:publishReleaseBundle

# Upload Wear OS AAB to the wear:internal track (or override via -PplayWearTrack=wear:alpha)
./gradlew :wear:publishReleaseBundle

# Promote phone Internal Testing release to Closed Testing - Alpha
./gradlew :app:promoteReleaseArtifact

# Or publish the phone bundle directly to a specific track
./gradlew :app:publishReleaseBundle -PplayTrack=alpha
```

## Server Verification (`assetlinks.json`)

For Android Credential Manager passkeys and verified App Links, configure your `doorking-api` server's `config.json`:

```json
"android": {
  "packageName": "com.doorking.gate",
  "sha256CertFingerprints": ["AA:BB:CC:..."],
  "apkPath": "/path/to/doorking-gate.apk"
}
```

## Related Repositories

- [`rouing/doorking-api`](https://github.com/rouing/doorking-api) — Headless Fastify REST API, DKS Cloud worker & PostgreSQL backend
- [`rouing/doorking-webui`](https://github.com/rouing/doorking-webui) — Standalone React + MUI Progressive Web App
- [`rouing/doorking-mcp`](https://github.com/rouing/doorking-mcp) — MCP server for AI assistants (stdio + Streamable HTTP / OAuth 2.1)

## Disclaimer

Doorking Gate is an independent open-source project and is not affiliated with or endorsed by DoorKing, Inc.

## License

MIT
