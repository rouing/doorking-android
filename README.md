<div align="center">
  <img src="docs/icon.png" alt="DoorKing Gate Manager" width="96" />
  <h1>Doorking Gate (Android &amp; Wear OS)</h1>
  <p><em>Native Kotlin + Jetpack Compose Material 3 client for Android phones, tablets, Wear OS watches, Android Auto, and Android 16+ AppFunctions.</em></p>
  <p>
    <a href="https://github.com/rouing/doorking-android/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/rouing/doorking-android/ci.yml?branch=main&amp;style=flat-square&amp;logo=githubactions&amp;logoColor=white&amp;label=CI" alt="CI status" /></a>
    <a href="https://github.com/rouing/doorking-android/tags"><img src="https://img.shields.io/github/v/tag/rouing/doorking-android?style=flat-square&amp;label=version&amp;color=0078D4" alt="Version" /></a>
    <img src="https://img.shields.io/badge/Kotlin-Compose%20M3-7F52FF?style=flat-square&amp;logo=kotlin&amp;logoColor=white" alt="Kotlin" />
    <a href="https://doorking-docs.docs7.io/android/overview"><img src="https://img.shields.io/badge/docs-Docs7-00639b?style=flat-square" alt="Documentation" /></a>
    <img src="https://img.shields.io/github/last-commit/rouing/doorking-android?style=flat-square&amp;color=2EA44F" alt="Last commit" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue?style=flat-square" alt="MIT License" /></a>
  </p>
  <p>
    <img src="https://img.shields.io/badge/Android-14%2B%20%28API%2034%2B%29-3DDC84?style=flat-square&amp;logo=android&amp;logoColor=white" alt="Android 14+" />
    <img src="https://img.shields.io/badge/Wear%20OS-Companion%20%2B%20Widgets-4285F4?style=flat-square&amp;logo=wearos&amp;logoColor=white" alt="Wear OS" />
    <img src="https://img.shields.io/badge/Android%20Auto-IoT-3DDC84?style=flat-square&amp;logo=androidauto&amp;logoColor=white" alt="Android Auto" />
    <a href="https://play.google.com/store/apps/details?id=com.doorking.gate"><img src="https://img.shields.io/badge/Google%20Play-com.doorking.gate-34A853?style=flat-square&amp;logo=googleplay&amp;logoColor=white" alt="Google Play" /></a>
  </p>
</div>

---

## Overview

**Doorking Gate** is the native Android and Wear OS client for [`doorking-api`](https://github.com/rouing/doorking-api). Residents get 1-tap access on phones, watches, widgets, Quick Settings tiles, Android Auto, and voice assistants; staff get directory, relay, camera, insight, and board tools. Screens adapt to **Series 30**, **Series 4E**, and **DoorKing 1812** via server-published `GateCapabilities`.

## Documentation

- **Android & Wear OS guides:** [doorking-docs.docs7.io/android/overview](https://doorking-docs.docs7.io/android/overview)
- **API & OpenAPI 3.1:** [doorking-api.docs7.io](https://doorking-api.docs7.io)
- **LLM index:** [doorking-docs.docs7.io/llms.txt](https://doorking-docs.docs7.io/llms.txt)

## Screenshots

| Resident Portal | Admin Residents | Gate Activity | Live Relays |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/resident-portal.png" alt="Resident Portal" width="180" /> | <img src="docs/screenshots/admin-residents.png" alt="Admin Residents" width="180" /> | <img src="docs/screenshots/transactions.png" alt="Gate Activity" width="180" /> | <img src="docs/screenshots/live-relays.png" alt="Live Relays" width="180" /> |

## Features

- **3-module Gradle build:** `:core-network` (API/SSE, Keystore auth, bridge LAN/Sec2), `:app` (phone/tablet/Auto/widgets/tiles/AppFunctions), and `:wear` (Wear OS).
- **Resident Portal:** Buzz Me In, 30s remasking entry code with reroll, welcome PDFs, clips, and change requests.
- **Wear OS (`:wear`):** Wear Compose M3 app, Glance Wear + Remote Compose widgets (`DoorkingWearWidget`), and Data Layer sync with wipe on sign-out.
- **Widgets & Tiles:** `GateQuickWidget`, `RelaySingleWidget`, and up to 4 Quick Settings tiles with lock-screen masking.
- **Android Auto & AppFunctions:** `DoorkingCarAppService` (IoT category) with FCM `gate_sync`, plus `DoorkingAppFunctionService` for Android 16+ voice actions.
- **Staff Console:** Navigation 3 adaptive layouts, Series 30/4E and 1812 100-slot editors, `diffHash` send previews, SSE logs, and ESP32-P4 BLE/LAN bridge admin.

## Requirements

- **Android API 34+** (compiled/targeted against API 37.1), **JDK 21+**, and **Build-Tools 37.0.0**.
- Running [`doorking-api`](https://github.com/rouing/doorking-api) over HTTPS. Optional BLE uses `neverForLocation`; Android 17+ uses `FLAG_SHOW_PICKER`.

## Quick Start

```bash
git clone https://github.com/rouing/doorking-android.git && cd doorking-android
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
```

Optional gitignored files: `keystore.properties` (signing/Play publish) and `app|wear/google-services.json` (Firebase, skipped when absent). Deep links: `doorking://signin?server=https%3A%2F%2Fgate.example.com`.

## Development & Tests

```bash
./gradlew testDebugUnitTest && ./gradlew --continue ktlintCheck && ./gradlew lintDebug --stacktrace
./gradlew assembleDebug
```

Play publish: `./gradlew :app:publishReleaseBundle --no-daemon` then `./gradlew :wear:publishReleaseBundle --no-daemon`.

## Contributing

PRs welcome. Run tests, `ktlintCheck`, and `lintDebug` before opening a PR and keep fixtures free of private site names, phones, hostnames, and secrets.

## Related Repositories

| Repository | Docs | Description |
| --- | --- | --- |
| [`rouing/doorking-api`](https://github.com/rouing/doorking-api) | [Docs](https://doorking-api.docs7.io) | Headless Fastify REST API, PostgreSQL 18, DKS Cloud SOAP & direct transports, Series 30 / 4E / 1812 codecs, and OpenAPI 3.1 |
| [`rouing/doorking-webui`](https://github.com/rouing/doorking-webui) | [Docs](https://doorking-docs.docs7.io/web-ui/overview) | React 19 + `floor/material` + Vite 8 PWA with Web Serial (`local_serial`) and live bridge provisioning |
| [`rouing/doorking-mcp`](https://github.com/rouing/doorking-mcp) | [Docs](https://doorking-mcp.docs7.io) | `@rouing/doorking-mcp` server with stdio & Streamable HTTP, OAuth 2.1, and per-relay `mcpGrant` scopes |
| [`rouing/doorking-protocol`](https://github.com/rouing/doorking-protocol) | [Docs](https://doorking-protocol.docs7.io) | Browser-safe `@rouing/doorking-protocol` package for Series 30/4E & 1812 streams, bridge-host helpers, and API contracts |
| **[`rouing/doorking-android`](https://github.com/rouing/doorking-android)** | [Docs](https://doorking-docs.docs7.io/android/overview) | Native Kotlin + Compose Material 3 app for Android, Glance Wear OS widgets, Android Auto, and AppFunctions |
| [`rouing/doorking-win`](https://github.com/rouing/doorking-win) | [Docs](https://doorking-docs.docs7.io/windows/overview) | Native Windows 11 WinUI 3 + Windows App SDK + .NET 10 desktop client (ARM64 & x64) |
| [`rouing/doorking-lora-bridge`](https://github.com/rouing/doorking-lora-bridge) | [Docs](https://doorking-docs.docs7.io/bridge/overview-and-variants) | ESP32-P4 Rev 3.x RS-232/LoRa USB-to-WSS bridge firmware (ESP-IDF v6.1.1; `p4-eth`, `p4-wifi6`, `p4-nano`) |
| [`rouing/doorking-docker`](https://github.com/rouing/doorking-docker) | [Docs](https://doorking-docs.docs7.io/deploy/docker-compose-and-caddy) | Public Docker Compose + Caddy On-Demand TLS deployment consuming multi-arch GHCR images |
| [`rouing/doorking-alexa`](https://github.com/rouing/doorking-alexa) | [Docs](https://doorking-docs.docs7.io/alexa/overview) | Stateless AWS Lambda (`nodejs26.x`, `arm64`, zero runtime deps) adapter for Alexa Smart Home v3 |
| [`rouing/doorking-docs`](https://github.com/rouing/doorking-docs) | [Docs](https://doorking-docs.docs7.io) | Unified Docs7 documentation portal (`productGroups`) for the DoorKing Gate Manager ecosystem |

## Disclaimer

DoorKing Gate Manager is an independent open-source project and is not affiliated with, endorsed by, or sponsored by DoorKing, Inc. (DKS).

## License

Licensed under the [MIT License](LICENSE).

*Last reviewed: 2026-12-31*
