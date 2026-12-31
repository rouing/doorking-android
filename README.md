<div align="center">
  <img src="docs/icon.png" alt="DoorKing Gate Manager" width="96" />
  <h1>Doorking Gate (Android &amp; Wear OS)</h1>
  <p><em>Native Kotlin + Jetpack Compose Material 3 app for Android phones, tablets, Wear OS watches, Android Auto, and Android 16+ AppFunctions.</em></p>

  <p>
    <a href="https://github.com/rouing/doorking-android/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/rouing/doorking-android/ci.yml?branch=main&style=flat-square&logo=githubactions&logoColor=white&label=CI" alt="CI" /></a>
    <a href="https://github.com/rouing/doorking-android/tags"><img src="https://img.shields.io/github/v/tag/rouing/doorking-android?style=flat-square&label=version&color=0078D4" alt="Version" /></a>
    <a href="https://github.com/rouing/doorking-android"><img src="https://img.shields.io/github/languages/top/rouing/doorking-android?style=flat-square&logo=kotlin&logoColor=white&color=7F52FF" alt="Top Language" /></a>
    <a href="https://github.com/rouing/doorking-android/commits/main"><img src="https://img.shields.io/github/last-commit/rouing/doorking-android?style=flat-square&color=2EA44F" alt="Last Commit" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/github/license/rouing/doorking-android?style=flat-square&color=blue" alt="License: MIT" /></a>
  </p>
  <p>
    <img src="https://img.shields.io/badge/Android-14%2B%20%28API%2034%2B%29-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 14+ (API 34+)" />
    <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose Material 3" />
    <img src="https://img.shields.io/badge/Wear%20OS-Companion%20%2B%20Widgets-4285F4?style=flat-square&logo=wearos&logoColor=white" alt="Wear OS Companion + Widgets" />
    <img src="https://img.shields.io/badge/Android%20Auto-IoT-3DDC84?style=flat-square&logo=androidauto&logoColor=white" alt="Android Auto IoT" />
  </p>
</div>

---

**Doorking Gate** is a native Android and Wear OS client for managing DoorKing telephone-entry gate systems through a self-hosted [DoorKing Gate Manager API](https://github.com/rouing/doorking-api). It gives residents 1-tap gate access across phones, watches, widgets, Quick Settings tiles, cars, and voice assistants, while giving property staff and HOA admins full directory, relay, camera, and board configuration tools on the go. It supports all three DoorKing board families: **Series 30** (the default), **Series 4E (`1803PC`/`1815`/`1817`/`1818`)**, and **Series 1812 (Access Plus Account Manager)**, with every screen and surface adapting to the selected gate's family and board profile (see [DoorKing Board Families](#doorking-board-families)).

## Screenshots

| Resident Portal | Admin Residents | Gate Activity | Live Relays |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/resident-portal.png" alt="Resident Portal" width="200" /> | <img src="docs/screenshots/admin-residents.png" alt="Admin Residents Directory" width="200" /> | <img src="docs/screenshots/transactions.png" alt="Gate Activity & Clips" width="200" /> | <img src="docs/screenshots/live-relays.png" alt="Live Relays & Timed Hold-Open" width="200" /> |

## Features

### Resident Access & Surfaces

| Surface | Capabilities |
| :--- | :--- |
| **Resident Portal** | 1-tap **Buzz Me In** (~1.5–2.2s non-blocking pulse with live cooldown), 30-second auto-remasking keypad code with copy & daily-capped reroll, printable welcome PDF (`PdfShareHelper`), personal gate activity with camera snapshots/clips, unfamiliar-activity reporting, and contact/remote change requests. |
| **Wear OS App & Widgets (`:wear`)** | Standalone Wear Compose Material 3 watch app (`androidx.wear.compose.material3` + `navigation3`) with 1-tap relay buzz, 30s auto-remasking Entry Code screen (`WearEntryCodeScreen`), Recent Activity (`WearActivityScreen`), Small & Large Glance Wear + Remote Compose widgets (`DoorkingWearWidget` & `WearWidgetBuzzReceiver`), up to 8 relays on 1812 gates (relay status code `"2"` shows as `Unknown`, and 1812 `network_tcp` gates skip background status refresh with clearer manual-gate cooldown status), reason-based messages when live relays are unavailable (`capabilities.liveRelaysReason`), and Phone↔Watch Wearable Data Layer session sync (`WearSyncProtocol`, automatic push on sign-in/gate switch, manual `"Sync from Phone"` / `"Sync to Watch"`, phone-lock and policy enforcement via `GateActionUseCase`, synced diagnostics opt-in, and instant watch unlinking and cache wipe on sign-out or revocation). |
| **Home-Screen Widgets** | Resizable multi-relay Jetpack Glance `GateQuickWidget` (1×1 tile up to multi-relay grid) and 1×1 per-relay `RelaySingleWidget` shortcuts (`RelayWidgetConfigActivity`). Uses expedited WorkManager buzz jobs (`WORK_COOLDOWN_SYNC` queue isolation + `buzzInFlight` guard), live widget picker previews (`providePreview`), one-tap pinning from User Settings, and reason-based unavailable-relay messages (`capabilities.liveRelaysReason`). On 1812 gates the widgets cover relays `0..7` and are tap-to-act on direct `network_tcp` connections (no periodic status fetch; the status shows `Unknown` until you act). |
| **Quick Settings Tiles** | Up to 4 dynamic pull-down tiles (`GateRelayTile1Service`–`GateRelayTile4Service` via `GateRelayTileManager`), `onStartListening` session pre-warming on shade open, lock-screen label masking (`isDeviceLocked`) with `unlockAndRun`, and one-tap addition (`StatusBarManager.requestAddTileService`). Tiles for 1812 `network_tcp` gates are tap-to-act and show `Unknown` instead of fetching status. |
| **Android Auto IoT** | `DoorkingCarAppService` & `ResidentGateCarScreen` (`androidx.car.app.category.IOT`, production `R.array.car_hosts_allowlist`) with fast 2-RTT load, lock/unlock state icons, live `"Waiting… %"` progress, silent background FCM `gate_sync` refresh, and reason-based unavailable-relay messages (`capabilities.liveRelaysReason`). Relays on 1812 `network_tcp` gates are tap-to-act and are left out of the background status refresh. |
| **Android 16+ AppFunctions** | `androidx.appfunctions:1.0.0` + KSP (`DoorkingAppFunctionService` & `GateAppFunctionLogic`) exposing `listOpenableGateRelays`, `getGateStatus`, and `openGateRelay` (gated by `biometricLockEnabled` when app lock is active) for Gemini and on-device voice assistants. Results include the gate's `systemFamily` (plus `boardId` and `boardFwRev` when known), relay indexes are validated against the gate family (`0..7` on 1812), and disabled live relays return reason-based messages from `capabilities.liveRelaysReason`. |

### Staff & HOA Administration

- **Portal Switcher, Gate Picker & Adaptive Layout** — Switch between the Staff Gate Console and Resident Portal (`hasOwnPortalUnit`) from the top bar. The Gate Picker supports hold-to-leave removal and custom gate logos/accent colors, and portrait lock is removed so screens rotate cleanly across phones, tablets, and foldables. Back navigation uses Navigation 3 with `rememberSaveableStateHolderNavEntryDecorator` and `rememberViewModelStoreNavEntryDecorator`.
- **Residents & Vendors Directory** — Search, add, edit, and bulk-select entries in a local working copy (hiding reserved Unit `000` and empty slots) with conflict resolution, safe non-colliding keypad code generation, security levels, cards/remotes (`00000`–`65405`, zero-padded to 5 digits), portal access toggles, and welcome PDF sharing. On 1812 gates the directory becomes a 100-slot editor (`Resident1812EditorSheet`): 50 named directory slots (`01`–`50`) plus 50 device-only slots (`dev-51`–`dev-100`) with device type (card, transmitter, access code, or other), device number, time zones `T0`–`T6`, and relay mode, 5-digit entry codes, phone numbers only on directory codes 24–50, and no Vendors tab, floors, elevators, or bulk security levels.
- **Gate Control & Safe Staging** — Preview field-by-field diffs and blockers (`SendPreviewDto.sendBlockers`) before sending changes to physical hardware across all 8 connection types: the 7 server-initiated modes (**DKS Cellular** `dks_cellular`, **DKS Data over IP** `dks_data_ip`, **DKS VoIP Voice + Data** `dks_voip`, **IM Server Modem** `im_server_modem`, **Network (TCP)** `network_tcp`, **RS-232 Direct** `rs232`, and **Serial Bridge** `serial_bridge`, plus dual-panel `dksPhone` support) and client-initiated **Local RS-232 (Web Serial)** (`local_serial`). Sends and overwrites pass the preview `diffHash` (409 `SEND_PREVIEW_CHANGED` if it changed), failed jobs surface `recovery` (`overwrite`, `retry`, `repair_in_portal`, `check_pull`), and SSE `gate` events refresh connection, DK Cloud, and capability state. Displays a `"Running"` status pill, `"Gate offline"` link-offline warning (`job.linkOffline`), log-parsed `%` progress bar, expandable raw connection log (`GateControlSheet`), contextual draft `Save to working copy` / `Discard unsaved` actions, `bridgeUnsafeSection` send-safety guards for Serial Bridge gates, and revertible change history (Gate users → Past pulls → collapsible Email delivery log → Events in `HistoryScreen`). When a send fails because the board changed outside the app (`job.errorCode == JobDto.ERROR_CODE_OUT_OF_BAND`), `GateControlSheet` shows **Pull** and, for admins, a confirmation-gated **Overwrite** action (`forceOverwrite: true`). When a gate uses `local_serial` (`capabilities.serverInitiated == false`), Pull, Send, and Live Relays controls in `GateControlSheet` show a desktop Web Serial notice instead of failing, System Settings preserves `local_serial` safely (and allows switching to a server-initiated mode), and Schedules (`SchedulesScreen`) restricts actions to camera snapshots, while Directory, Working Copy editing, Transactions, Insights, History, Cameras, and Resident Portal entry codes/activity continue working normally.
- **Serial Bridge Management, Remote Admin & Local LAN Provisioning (`GateBridgesSection`)** — Add and claim gate-owned ESP32-P4 Serial Bridges (16-hex device ID and `XXXX-XXXX` Crockford Base32 claim code) during gate creation (`GatePickerScreen`) or in System Settings, with board-variant (`ESP32-P4-ETH` `p4-eth`, `ESP32-P4-NANO-WIFI6-DB` `p4-wifi6`, and `ESP32-P4-NANO` `p4-nano`) and hardware-key (`Hardware key (eFuse)` / `Software key (NVS)`) badges, multi-bridge switching (`Use for gate`), LED identify, rename, revoke, and forget actions. Includes a seven-tab **Bridge Admin** sheet (**Status**, **Logs**, **Network & server**, **Device Settings**, **Radio & AT**, **Firmware OTA**, **Audit**) with live diagnostics (firmware, uptime, reset reason, network link/IPv4/Wi-Fi RSSI, server WebSocket state, serial readiness/baud, modem radio state), modem **Recover radio** and **Restart**, an automatic-rollback settings trial (reverts after 5 minutes if the bridge does not reconnect, with blank-field clearing for saved static gateway/DNS), one-time **Local sign-in grant** and audited offline **Reveal break-glass** credentials that auto-hide after 30 seconds or on tab switch, and **Waveshare LoRa** (changed fields only, up to 8 changes) + **E220 LoRa** radio settings with a raw AT console (1–8 commands within the 20 s command time budget) in `BridgeRadioTab`. Firmware updates run via one-tap **Pull from GitHub** or server-stored releases (live download/verify/reboot progress, **Abort update**), or local `.bin` upload (up to 4 MiB) over Bluetooth LE or the LAN. **Provision Bridge** (`BridgeProvisionSheet`) configures a new bridge over BLE GATT (`AndroidBridgeBleClient`, protocol in `BridgeBleProtocol`) and finishes with **Save & Claim**. LAN access uses Android 17's per-service system picker (`NsdManager` `DiscoveryRequest.FLAG_SHOW_PICKER`, no broad permission required), `_dks-bridge._tcp.` mDNS discovery (`ACCESS_LOCAL_NETWORK`), or manual RFC1918/link-local IPv4 and `.local` hostname entry (`BridgeLanClient`). Linked bridges sign in over encrypted Protocomm **Security 2** sessions (`BridgeSec2Client`: SRP6a `ESP_NG_3072` SHA-512 + AES-256-GCM); Wi-Fi credentials are refused over plain LAN HTTP. Opening a `doorking://approve?code=...` link opens `BridgeConsoleApproveDialog`, where an admin confirms the `XXXX-XXXX` code matches the bridge's USB-C console before approving for an admin gate.
- **Live Relays & Timed Hold-Open** — Inspect live relay states, hold entrances open with automatic release timers, and choose which relays appear in the Resident Portal. When `capabilities.liveRelays` is `false` or `connType` is `local_serial`, the UI shows a reason-based explanation derived from `capabilities.liveRelaysReason` (family, board revision, or connection type). Gate Connection also lists recorded relay holds (`relayHolds`) with **Remove record** (`removeRelayHoldRecord`) for clearing stale hold entries. 1812 gates show up to 8 relays (`0..7`) with Hold Open / Release only, an `Unknown (comm error)` pill when an expansion relay is not responding, and relay names edited on the board (15 characters, saved through `PUT /settings` as `relay0Name`–`relay7Name`). On 1812 `network_tcp` gates, relays are tap-to-act with a manual refresh, because the board pauses its own transaction emails while a direct connection is open.
- **Gate Activity, Insights & Camera Mapping** — Browse access logs (with `Entry Code · #<code/num>` denied headlines and optional `hidePortalHoldNoise` filtering), play authenticated snapshots and H.265 clips (Coil 3 + Media3 ExoPlayer) mapped per camera channel to specific gate relays, inspect the **Daily Volume** chart, and audit dormant codes or unknown cards.
- **Dahua / Amcrest P2P Cameras** — Configure recorder serials, credentials, clock offset, snapshot vs. 2-minute clip capture, retention/backfill windows, and up to 8 channels with per-channel relay mapping (`All relays` or specific named relays), plus inline live MJPEG camera tests (`LiveCameraDialog`).
- **Board Settings** — Configure Facility Codes, US Holidays, Security Levels, Hold Open schedules, factory-default-aware 2-Line/8-Line LCD Display, conditional Anti-Pass Back (with combined Scheduled Re-Sync card), **Elevators**, **Relays** (with inline Relay 0–2 entry code range validation on Series 30 and Series 4E), and **Gate Settings**. Fields adapt to gate capabilities (`supportsMemPlus`, `supportsRelay0`, `areaCodeModes`, `supportsOutsideLineDigit`, `supportsDownloadStamps`, `builtInRelays`, `imageSizeBytes`, `serialBauds`, `localRelays`). For 1812 gates the screen is schema-driven from the server's per-field metadata (`kind`, `min`, `max`, `options`, `minFwRev`/`maxFwRev`, `help`) and shows the board ID and firmware revision (`boardInfo`), firmware notices, and setting groups such as Relays, Time Zones, Hold Open, Call Forward, Do Not Disturb, Holidays, Flash Codes, and Board Email.
- **System Settings (`SystemSettingsScreen`)** — Manage Gate Connection (board model, revision, and MemPLUS profile fields, plus recorded relay holds with **Remove record**) & **Serial Bridges** (`GateBridgesSection`, with gate-scoped OTA and server-admin gating), **Gate Users** (create/edit roles, per-user SSO mode, force password reset, delete MFA, resend/pending share invitations, remove portal link), **Community Branding** (display name, URL slug, accent color, logo upload), **Custom Domain** (`community.example.org` with CNAME/A/AAAA and `_doorking-verify` TXT DNS verification, one-tap copy, and automatic HTTPS status), **Single Sign-On (OIDC)** (Google Workspace, Microsoft Entra ID, Okta, and Custom OIDC presets, multi-URI `redirectUris`, **Test Discovery**, **Apply to all staff/admins**, and per-user `ssoMode` `off`/`optional`/`required`), **Outbound Email** (`Platform Default` sender with custom From display name & Reply-To vs. `Custom SMTP` with STARTTLS/SMTPS, encrypted credentials, and one-tap **Send test email**), **Email & Gate Alerts** (extra recipients, repeated denied entry code threshold, admin audit alerts, and **Send test alert**), Scheduled Transfers, Scoped API Keys, Webhooks, and **Resident Portal** settings (including per-gate **Allow resident social sign-in** `allowSocialLogin` toggle and Portal Review Queues).

### DoorKing Board Families

Each gate has a `systemFamily`: `series30` (the default for existing gates), `series4e` (`1803PC`/`1815`/`1817`/`1818`), or `series1812`. The family and optional board profile (`boardModel`, `boardRevision`, `memPlus`) are configured in **Add gate** (`GatePickerScreen`) and **Gate Connection** (`SystemSettingsScreen`).

- **Connection types by family** — Series 30 allows all 8 transports (`dks_cellular`, `dks_data_ip`, `dks_voip`, `im_server_modem`, `network_tcp`, `rs232`, `serial_bridge`, `local_serial`). Series 4E allows `im_server_modem`, `rs232`, and `local_serial`. Series 1812 allows `dks_cellular`, `im_server_modem`, `network_tcp` (default port `1500`; Series 30 uses `1040`), `rs232`, and `local_serial`. Unsupported transports are hidden in the app and rejected by the server with `400`.
- **Series 1812 directory & settings** — 100 directory slots (50 named + 50 device-only), 8 relays, per-resident time zones, 5-digit entry codes, an `Email Sent` badge on transactions, and no Tracker, elevators, Anti-Pass Back, area codes, directory digits, or hidden-directory toggle.
- **Sending changes** — Sends to a 1812 board are refused while the server's `DKS_ENABLE_1812_WRITES` flag is off (the default); the app disables Send in Gate Control and the `send` action in Schedules while keeping working-copy editing enabled. Across families, `SendPreviewDto.sendBlockers` blocks unsafe sends before transfer, and `JobDto.errorCode == "BOARD_CHANGED_OUT_OF_BAND"` triggers the Pull / admin Overwrite dialog. In gate login settings, DK Cloud is prepared as an opt-in edit-send path for Series 30 SOAP gates (find entry systems, choose one, or turn it off; pulls and live relays stay on SOAP). Some portal labels still wait for a live check (`CLOUD_APB_LABELS_UNVERIFIED`), so the server refuses real cloud sends until verified. Settings saves pass `expectedRevision` and handle 409 `SETTINGS_CHANGED` without overwriting another admin's newer edits.
- **Tap-to-act relays** — Direct `network_tcp` connections to a 1812 board pause the board's own transaction emails while connected, so the app, widgets, tiles, Android Auto, AppFunctions, and Wear OS never poll 1812 relay status in the background. Relays on those gates act on tap and refresh manually; scheduled pulls open one short connection and disconnect.
- **Shared models (`:core-network`)** — `GateSystemFamilies` (`SERIES30`, `SERIES4E`, `SERIES1812`, `isSeries4e`, `isSeries1812`, `labelFor`, `shortLabelFor`), `BoardInfoDto`, `BoardModelOptionDto`, `ProfileCheckDto`, `RelayHoldDto`, `JobDto.errorCode` (`JobErrorCode.BOARD_CHANGED_OUT_OF_BAND`), `SendPreviewDto.sendBlockers`, `PortalBuzzClient`, `GateRelayFilter`, and the server-owned `GateCapabilities` (`maxRelays`, `builtInRelays`, `maxDirectorySlots`, `imageSizeBytes`, `writesEnabled`, `entryCodeDigits`, `allowedConnTypes`, `areaCodeModes`, `supportsOutsideLineDigit`, `supportsDownloadStamps`, `supportsMemPlus`, `supportsRelay0`, `serialBauds`, `localRelays`, `manualRelayRefreshOnly`, `liveRelaysReason`, and `supports*` flags).

### Security, Authentication & Platform

- **Zero Hardcoded Server & Email-First Sign-In** — New installs start unconfigured until you enter a server URL or open a `doorking://signin?server=...`, `doorking://invite?server=...`, or `doorking://configure?server=...` link. Includes email-first sign-in (`SignInScreen`) with lookup (`POST /api/auth/lookup`) that dynamically reveals per-gate branding and OIDC SSO buttons, plus HTTPS-enforced invite onboarding (`AcceptInviteScreen` with guided Passkey + Fingerprint setup or social activation).
- **Passkeys, Native Google Sign-In & PKCE SSO** — Supports Android Credential Manager passkeys (`PasskeyManager`), native **Sign in with Google** bottom-sheet popups (`GetSignInWithGoogleOption` with Workspace hosted-domain filter and server nonce via `POST /api/sso/google-nonce` + `POST /api/sso/google-id-token`), and automatic fallback to pinned Chrome Custom Tabs OIDC (`doorking://sso/callback` with RFC 8252 PKCE and `ssoCallbacks` replay protection).
- **Resident Social Login** — Residents can sign in or activate invitations using **Google** (native Credential Manager via `POST /api/social/google-nonce` + `POST /api/social/google-id-token` with browser fallback), **Microsoft**, **Apple**, **Facebook**, and **LinkedIn** via pinned Chrome Custom Tabs and the `doorking://social/callback` deep-link relay (`POST /api/social/start` + `POST /api/social/native-exchange`). Resident social sessions (`authClass: "social_resident"`) scope access strictly to Resident Portal units, show a `hasHiddenStaffGates` banner on the Gate Picker and Resident Portal when the account also holds staff roles, and enforce `accountSecurityLocked` in Account Settings so sensitive security changes require password, passkey, or staff SSO sign-in.
- **Biometric App Lock & Hardware Keystore Step-Up** — Immediate `BiometricLockOverlay` on launch/resume (5-second background grace period) and **Hardware Keystore ECDSA P-256 `CryptoObject` Fingerprint Step-Up** (`BiometricKeyManager` with `AUTH_BIOMETRIC_STRONG`), Passkey, or Password confirmation (`StepUpConfirmationDialog`) for sensitive actions.
- **Push-Notification Passkey Approval** — Approve web or AI client sign-ins from the phone via high-priority FCM push prompts (`PasskeyApprovalDialog`) with 2-digit number matching signed by the Android Hardware Keystore.
- **Origin-Bound Encrypted Sessions & Shared Policy** — Long-lived mobile bearer tokens are encrypted at rest in a DataStore-only `EncryptedSessionStore` (`KeystoreTokenCipher`, AES-256-GCM in Android Keystore) and excluded from cloud backups and device transfers (`allowBackup="false"` + `@xml/data_extraction_rules`). `DoorkingAuthInterceptor` fails closed on placeholder/unconfigured URLs and attaches `Authorization: Bearer` only when scheme, host, and port match the configured server. Sign-out and revocation run through the single-flight, cancellation-safe `SessionTerminator`, while `GateActionUseCase` enforces biometric app lock and passkey requirements uniformly across Compose UI, AppFunctions, home-screen widgets, Quick Settings tiles, Android Auto, and Wear OS.
- **User Settings & Strictly Opt-In Telemetry (`AccountSettingsScreen`)** — Review, accept, or decline **Pending gate invitations**, manage theme (System / Light / Dark), visible gate relays, Email & Push notification categories (`alertPrefs`), push devices, **Device approval code**, Fingerprint unlock & step-up keys (`GET/DELETE /api/me/biometric-keys`), **Connected AI & Voice Clients** (MCP AI assistants and optional [Amazon Alexa](https://github.com/rouing/doorking-alexa) voice links, with instant per-client revocation and `Voice · Alexa` badges), **SSO identities**, **Linked Social Accounts** (`GET /api/me/social`, `POST /api/me/social/start`, `DELETE /api/me/social/:provider/:subject`), Passkeys, Password, and **Account deletion** (`DELETE /api/me`). Firebase Crashlytics, Performance Monitoring (`FirebasePerfInterceptor` / `WearPerfInterceptor`), and Analytics (`FirebaseHelper` & `WearFirebaseHelper`) are **disabled by default** in `AndroidManifest.xml`, disabled in debug builds, scrubbed by `TelemetrySanitizer` (stripping tokens, headers, URLs, emails, and IPs), and synced to paired Wear OS watches with durable opt-out wiping.
- **Real-Time SSE, Silent Sync & Startup Optimization** — Foreground Server-Sent Events (`GateSseClient` for `/api/gates/:phone/events` and `/api/portal/gates/:phone/events`) stream live `"Waiting… %"` job progress and relay changes with immediate `ON_STOP` cancellation; structured-concurrency `runCatchingNonFatal` helpers preserve `CancellationException` propagation across ViewModels and composables; collapsed normal-priority silent FCM `gate_sync` pushes keep widgets, tiles, and Android Auto fresh; AGP 9.5 Baseline & Startup Profiles (`baseline-prof.txt` + `startup-prof.txt`) enable R8 DEX layout optimization.
- **Material 3 Theme & Contrast** — Keeps Material You dynamic color (`dynamicColor = true` in `DoorkingTheme`) with cool-blue fallback schemes when dynamic color is off, uses WCAG 2.1 AA light-mode semantic colors for success (`#146E3A`) and warning (`#8C4F00`) matching `web-ui`, and flattens nested Material 3 card surfaces.

## Architecture Overview

The project is a 3-module Gradle build (`settings.gradle.kts`). Family-aware logic (1812 relay bounds, connection-type filtering, tap-to-act rules) lives in `:core-network` and is shared by `:app` and `:wear`:

| Module | Namespace / ID | Role |
| :--- | :--- | :--- |
| **`:core-network`** | `com.doorking.gate.core.network` | Shared library: `KeystoreTokenCipher` (AndroidKeyStore AES-256-GCM), DataStore-only `EncryptedSessionStore`, fail-closed `DoorkingAuthInterceptor` (origin-bound `Bearer` auth + `403 stepUp` / `mustChangePassword`), `GateActionUseCase`, `TelemetrySanitizer`, `DoorkingApi` & `ApiClientFactory` (Retrofit + `kotlinx.serialization`), `BridgeLanClient` & `BridgeSec2Client` (isolated LAN socket HTTP/1.1 client + Protocomm Security 2 SRP6a/AES-256-GCM provisioning), `runCatchingNonFatal` (`core.coroutines`), `GateSseClient`, and `WearSyncProtocol` (`/doorking/session_sync`, `/doorking/request_sync`, `/doorking/sign_out`, `/doorking/diagnostics_opt_in`). |
| **`:app`** | `com.doorking.gate` (`200000+` `versionCode`) | Phone, tablet, foldable, and Android Auto app (adaptive orientation, no portrait lock): `DoorkingApp` & `MainActivity` (`AppContainer` DI, `SessionTerminator`, on-demand WorkManager, isolated media `OkHttpClient` + Coil 3, deep links), `core/auth/` & `core/media/` (`BiometricKeyManager`, `AndroidPasskeyManager`, `MediaViewerDialog`, `LiveCameraDialog`, `PdfShareHelper`), Jetpack Navigation 3 (`NavDisplay` with `entryDecorators`) across `auth/`, `gates/`, `portal/`, `staff/`, and `admin/` (including `GateBridgesSection` with Android 17 `NsdManager` `FLAG_SHOW_PICKER` selection, `_dks-bridge._tcp.` mDNS discovery, and `ACCESS_LOCAL_NETWORK` support), plus `wear/`, `widget/`, `tile/`, `car/`, and `ai/` (`DoorkingAppFunctionService`). |
| **`:wear`** | `com.doorking.gate.wear` (`100000+` `versionCode`) | Standalone Wear OS companion app: Wear Compose Material 3 (`AppScaffold`, `ScreenScaffold`, `TransformingLazyColumn`, `EdgeButton`), Navigation 3 (`WearRoutes`), `WearGateRepository` (`SharedPreferencesWearSnapshotCache`), Wearable Data Layer sync (`WearSyncListenerService` & `WearSyncClient`), opt-in watch diagnostics, and Glance Wear + Remote Compose widgets (`DoorkingWearWidget`). |

## Requirements

- **Android:** API 34+ (Android 14+), compiled & targeted against Android 17 (API 37.1)
- **JDK:** 21+ (Gradle JVM toolchain 21)
- **Android SDK:** Platform 37.1 + Build-Tools 37.0.0
- **Bluetooth (optional):** BLE provisioning and BLE OTA need a phone with Bluetooth LE. `BLUETOOTH_SCAN` (declared `neverForLocation`, so no location permission) and `BLUETOOTH_CONNECT` are requested only when you start BLE work, and `android.hardware.bluetooth_le` is declared `required="false"` so devices without BLE can still install the app. On Android 17 and later, bridge selection uses the system per-service LAN picker (`DiscoveryRequest.FLAG_SHOW_PICKER`) without broad permission, and optionally requests `ACCESS_LOCAL_NETWORK` for continuous LAN scanning or manual IP/hostname entry.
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
2. **Release signing & optional Play publishing (`keystore.properties`, gitignored — optional for debug builds):**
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
   By default, the app starts with no baked-in server URL (`UNCONFIGURED_BASE_URL`) and prompts the user to enter their server address or tap a `doorking://signin?server=https%3A%2F%2Fgate.example.com` or `doorking://invite?server=https%3A%2F%2Fgate.example.com&token=<invite-token>` link.
3. **Firebase Push & Diagnostics (optional, gitignored):**
   Place your Firebase project's `google-services.json` at `app/google-services.json` (and `wear/google-services.json` for Wear OS). The Google Services and Crashlytics Gradle plugins activate automatically when present and are skipped cleanly on public builds when absent. The `firebase-perf` runtime SDK is included in both `:app` and `:wear` for opt-in manual HTTP tracing via `FirebasePerfInterceptor` and `WearPerfInterceptor`; the Firebase Performance Gradle plugin is not applied.

## Building & Testing

```bash
# Run local unit tests across :core-network, :app, and :wear (includes the DoorKing 1812 DTO, family-filtering, relay-rename, tap-to-act, and Wear tests)
./gradlew testDebugUnitTest

# Bridge Admin, BLE protocol, and LAN client tests only
./gradlew :core-network:test :app:testDebugUnitTest

# Build debug APKs (:app and :wear)
./gradlew assembleDebug

# Build signed, R8-optimized release APKs & Play App Bundles (.aab) for phone and Wear OS
./gradlew assembleRelease bundleRelease
```

### Formatting, Lint & Static Checks

CI (`.github/workflows/ci.yml`) runs these checks on every push and pull request:

```bash
# Check Kotlin formatting (fails on violations) and auto-format
./gradlew --continue ktlintCheck
./gradlew ktlintFormat

# Run Android Lint (warningsAsErrors = true in :core-network, :app, and :wear)
./gradlew lintDebug --stacktrace

# Run ast-grep rule tests and scan
npx --yes --package=@ast-grep/cli@0.51.3 -- ast-grep test --skip-snapshot-tests
npx --yes --package=@ast-grep/cli@0.51.3 -- ast-grep scan
```

To hide pure `ktlint` reformat commits from `git blame`:

```bash
git config blame.ignoreRevsFile .git-blame-ignore-revs
```

### Publishing to Google Play (Optional)

Run the phone and Wear OS bundle uploads sequentially with `--no-daemon` so separate Google Play edit transactions do not collide (matching `.github/workflows/release.yml`):

```bash
# 1. Upload phone AAB to Internal Testing (and auto-sync Play-signed universal APK when configured)
./gradlew :app:publishReleaseBundle --no-daemon

# 2. Upload Wear OS AAB to wear:internal (if only the Wear upload fails, re-run this command to recover)
./gradlew :wear:publishReleaseBundle --no-daemon

# Promote phone Internal Testing release to Closed Testing - Alpha
./gradlew :app:promoteReleaseArtifact --no-daemon

# Or publish directly to a specific track
./gradlew :app:publishReleaseBundle -PplayTrack=alpha --no-daemon
./gradlew :wear:publishReleaseBundle -PplayWearTrack=wear:alpha --no-daemon
```

## Server Verification (`assetlinks.json`)

For Android Credential Manager passkeys, configure your `doorking-api` server's `config.json`:

```json
"android": {
  "packageName": "com.doorking.gate",
  "sha256CertFingerprints": ["AA:BB:CC:..."],
  "apkPath": "/path/to/doorking-gate.apk"
}
```

## Contributing

Contributions, bug reports, and pull requests are welcome. Before opening a pull request, run `./gradlew testDebugUnitTest`, `./gradlew --continue ktlintCheck`, and `./gradlew lintDebug`.

## Related Repositories

| Repository | Description |
|---|---|
| [`rouing/doorking-api`](https://github.com/rouing/doorking-api) | Headless Fastify REST API, PostgreSQL 18 store, DKS Cloud SOAP & direct transports, Series 30 / 4E / 1812 binary codecs, and OpenAPI docs |
| [`rouing/doorking-webui`](https://github.com/rouing/doorking-webui) | React 19 + Material 3 (`floor/material`) + Vite 8 PWA with Web Serial (`local_serial`) and live bridge provisioning |
| [`rouing/doorking-mcp`](https://github.com/rouing/doorking-mcp) | REST-backed MCP server (`@rouing/doorking-mcp`) with stdio & Streamable HTTP, OAuth 2.1, and per-relay scopes |
| [`rouing/doorking-protocol`](https://github.com/rouing/doorking-protocol) | Shared browser-safe TypeScript package (`@rouing/doorking-protocol`) for Series 30/4E & 1812 byte streams, bridge-host helpers, and API contracts |
| **[`rouing/doorking-android`](https://github.com/rouing/doorking-android)** | Native Kotlin + Jetpack Compose Material 3 app for Android, Wear OS widgets, Android Auto, and AppFunctions |
| [`rouing/doorking-win`](https://github.com/rouing/doorking-win) | Native Windows 11 WinUI 3 + Windows App SDK + .NET 10 desktop client (ARM64 & x64) |
| [`rouing/doorking-lora-bridge`](https://github.com/rouing/doorking-lora-bridge) | ESP32-P4 Rev 3.x RS-232/LoRa USB-to-WSS bridge firmware (ESP-IDF v6.1.1; `p4-eth`, `p4-wifi6`, `p4-nano`) |
| [`rouing/doorking-docker`](https://github.com/rouing/doorking-docker) | Public Docker Compose + Caddy On-Demand TLS deployment consuming multi-arch GHCR images |

## Disclaimer

Doorking Gate is an independent open-source project and is not affiliated with, endorsed by, or sponsored by DoorKing, Inc. (DKS).

## License

Licensed under the [MIT License](LICENSE).

*Last reviewed: 2026-12-29*
