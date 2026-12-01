<div align="center">

<img src="docs/assets/logo.png" alt="VantaDNS Logo" width="140" />

# VantaDNS

**Privacy-first, system-wide ad & tracker blocker for Android — native local-VPN app with encrypted DoH/DoT, Ad-Strict full-tunnel mode, and zero telemetry.**

[![Rust CI](https://github.com/vincenzo-afk/VantaDNS/actions/workflows/rust.yml/badge.svg)](https://github.com/vincenzo-afk/VantaDNS/actions/workflows/rust.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)
[![Android App](https://img.shields.io/badge/Android%20App-v2.2-111214.svg)](https://github.com/vincenzo-afk/VantaDNS/releases)
[![Platform](https://img.shields.io/badge/platform-Android%208%2B%20%7C%20Linux%20%7C%20macOS%20%7C%20Windows-lightgrey.svg)](https://github.com/vincenzo-afk/VantaDNS)

[**Repository**](https://github.com/vincenzo-afk/VantaDNS) • [**Documentation**](docs/) • [**Report Bug**](https://github.com/vincenzo-afk/VantaDNS/issues) • [**Request Feature**](https://github.com/vincenzo-afk/VantaDNS/issues)

</div>

---

## <a name="table-of-contents"></a>Table of Contents

- [About the Project](#about-the-project)
- [Key Features](#key-features)
- [Architecture](#architecture)
- [Tech Stack](#tech-stack)
- [Getting Started — Android App (Main Route)](#getting-started)
  - [Prerequisites](#prerequisites)
  - [Install APK](#installation-android)
  - [Build Android App from Source](#installation-source)
- [Alternative Routes (Termux & Rust Core)](#alternative-routes)
- [Blocklist Sources](#blocklist-sources)
- [Project Structure](#project-structure)
- [Features & Roadmap](#features-roadmap)
- [Testing](#testing)
- [Deployment](#deployment)
- [Contributing](#contributing)
- [Security](#security)
- [License](#license)
- [Acknowledgments](#acknowledgments)

---

## <a name="about-the-project"></a>About the Project

**VantaDNS** is a standalone Android ad, tracker, and threat blocker built as a lightweight native app (`android/`), backed by an optional Rust DNS core (`dns-core/`) for desktop/server/Termux setups. On Android, VantaDNS creates an on-device local `VpnService` tunnel—no root required—so your DNS queries are filtered locally before allowed lookups leave your phone over encrypted DNS-over-HTTPS (DoH) or DNS-over-TLS (DoT).

### The Problem It Solves

System-wide ad blocking on Android usually requires rooting, third-party VPN providers that route all your traffic through remote servers, or trusting closed-source blockers. VantaDNS keeps filtering 100% on-device: normal app traffic never enters the tunnel in standard mode, nothing is logged to disk or sent to any VantaDNS server, and you stay in control with per-app bypasses, Ad-Strict full-tunnel mode, and open-source code.

---

## <a name="key-features"></a>Key Features

*   🛡️ **Native Local-VPN App (No Root)**: Filters DNS on-device via Android `VpnService` with zero-wakeup `poll()` packet handling.
*   🔐 **Encrypted Upstream DNS**: Routes allowed lookups over DoH / DoT to Cloudflare, Google, or Quad9 with automatic latency racing.
*   🎯 **Ad-Strict Full-Tunnel Mode**: Optional `hev-socks5-tunnel` native full-tunnel filtering for selected apps (DNS, IP map, TLS SNI, and forced DoT/DNS capture).
*   🕵️ **CNAME Uncloaking & Bypass Guard**: Catches first-party tracker aliases and blocks hidden app DoH/DoT bypasses.
*   🎭 **Anti-Profiling & Leak Detection**: Optional decoy queries, DNS data-leak heuristics, and per-app bypass rules.
*   🔋 **Eco & Thermal Protection**: Automatically enters eco mode on low battery/battery saver and pauses protection if the phone gets critically hot.
*   🔄 **In-App Updater & Weekly Blocklist Refresh**: SHA-256 verified APK updates from GitHub Releases (`app-v*`) plus automatic weekly HaGeZi blocklist updates on Wi-Fi.
*   📱 **Widget, Quick Tile & Backup**: Home-screen widget, Quick Settings tile, weekly digest notification, and JSON settings backup/restore.

---

## <a name="architecture"></a>Architecture

```mermaid
graph TD
    A[Android Apps] -->|DNS Query| B[Local VpnService Tunnel]
    B --> C{Blocklist / CNAME / Bypass Guard}
    C -- Blocked --> D[Return 0.0.0.0 / NXDOMAIN]
    C -- Allowed --> E[Encrypted Resolver Cache]
    E -- Cache Hit --> F[Instant Reply]
    E -- Cache Miss --> G[DoH / DoT Upstream]
    G -->|Cloudflare / Google / Quad9| H[Update Cache & Reply]
```

---

## <a name="tech-stack"></a>Tech Stack

### Android App (Primary Route — `android/`)
*   **Language**: Plain Java 11 (no Gradle, no AndroidX, no Kotlin)
*   **Build**: Raw Android SDK (`aapt2`, `javac`, `d8`, `zipalign`, `apksigner`)
*   **Native Tunnel**: `hev-socks5-tunnel` via Android NDK (`ndk-build`) for Ad-Strict mode
*   **Filtering**: 64-bit FNV-1a sorted hash table + CNAME uncloaking + TLS SNI inspection

### Optional Rust DNS Core (`dns-core/`) & Scripts (`phone/`)
*   **Language**: Rust 2021 Edition (`tokio`, `tokio-rustls`, `ahash`, `clap`)
*   **Helper Layer**: Python 3 & Bash scripts for Termux / server / container deployments

---

## <a name="getting-started"></a>Getting Started — Android App (Main Route)

### <a name="prerequisites"></a>Prerequisites

| Component | Requirement | Note |
| :--- | :--- | :--- |
| **Android OS** | 8.0 (API 26) or higher | No root required. |
| **Private DNS** | Set to **Off** | `Settings > Network > Private DNS > Off` for full coverage. |
| **Build Tools** *(source builds only)* | JDK 11+, Android SDK (build-tools `35.0.0`, `android-35`), NDK, Python 3 | No Gradle needed. |

### <a name="installation-android"></a>Install APK

1. Download the latest `VantaDNS-<version>.apk` from [GitHub Releases](https://github.com/vincenzo-afk/VantaDNS/releases) (look for `app-v*` releases).
2. Install the APK and open **VantaDNS**.
3. Tap the power button and grant the Android VPN permission.
4. *(Recommended)* Enable **Always-on VPN** in `Settings > Network > VPN > VantaDNS`.
5. Future updates can be checked and installed directly inside **More → Check for app update** (SHA-256 verified).

### <a name="installation-source"></a>Build Android App from Source

```bash
git clone --recurse-submodules https://github.com/vincenzo-afk/VantaDNS.git
cd VantaDNS/android
./build.sh
# Output: android/build/VantaDNS.apk
```

---

## <a name="alternative-routes"></a>Alternative Routes (Termux & Rust Core)

If you prefer running VantaDNS as a standalone Rust DNS server (`dns-core/`) on Linux, Docker, cloud, or Termux (`phone/`):

<details>
<summary>Termux CLI setup & Rust core build instructions</summary>

### Termux (Secondary / Legacy CLI Route)

```bash
pkg update -y && pkg install -y git python bind-tools unzip
git clone https://github.com/vincenzo-afk/VantaDNS.git
bash ~/VantaDNS/phone/install.sh
bash ~/VantaDNS/phone/vanta-vpn.sh start
```

### Build Rust DNS Core (`dns-core/`)

```bash
cd dns-core
cargo build --release
```

Configuration template: `phone/phone-vanta-dns.toml` (or `config/docker-vanta-dns.toml`).

</details>

---

## <a name="blocklist-sources"></a>Blocklist Sources

VantaDNS aggregates several high-authority blocklists to ensure maximum coverage:

| Source | Approx. Rules | Focus |
| :--- | :--- | :--- |
| **OISD Big** | 269,000+ | High-quality, zero false-positive ad blocking. |
| **Hagezi Pro++** | 240,000+ | Aggressive blocking including phishing and scams. |
| **1Hosts Lite** | 60,000+ | Optimized list for trackers and telemetry. |
| **StevenBlack** | 99,000+ | Unified hosts for ads and malware. |
| **KADhosts** | 62,000+ | Fraud and malware prevention. |
| **Hagezi TIF** | 50,000+ | Threat Intelligence Feed for active security. |

---

## <a name="project-structure"></a>Project Structure

```text
VantaDNS/
├── android/            # Main native Android VPN app (Java 11 + raw SDK build)
│   ├── src/            # BlockerService, Resolver, Blocklist, AppUpdater, UI
│   ├── native/         # hev-socks5-tunnel submodule for Ad-Strict mode
│   ├── res/            # App icon, widget layout, strings
│   ├── build.sh        # Raw SDK APK builder (no Gradle)
│   └── release.sh      # Signed release + SHA-256 generator
├── dns-core/           # Optional Rust DNS filtering engine (server/CLI)
│   ├── src/            # Core logic (Trie, Cache, Resolver)
│   └── tests/          # Unit and integration tests
├── phone/              # Secondary Termux deployment scripts
├── config/             # Configuration templates and blocklists
├── allowlists/         # Custom domain allowlists
├── docs/               # Detailed documentation and guides
└── releases/           # Pre-compiled Rust binaries for ARM64
```

---

## <a name="features-roadmap"></a>Features & Roadmap

*   [x] Native Android local-VPN app (`android/`) with no root required
*   [x] Encrypted upstream DNS over DoH and DoT (Cloudflare, Google, Quad9)
*   [x] Ad-Strict full-tunnel mode (`hev-socks5-tunnel`) + TLS SNI filtering
*   [x] CNAME uncloaking, hidden DoH/DoT bypass guard, and leak detection
*   [x] Home-screen widget, Quick Settings tile, and JSON backup/restore
*   [x] SHA-256 verified in-app updater via GitHub Releases (`app-v*`)
*   [x] Optional Rust DNS filtering engine (`dns-core/`) for server/Termux
*   [ ] Per-app custom DNS rules

---

## <a name="testing"></a>Testing

### Android App (On-Device Verification)
```bash
# With USB debugging enabled and VantaDNS protection ON:
bash android/tools/device_test.sh
```

### Rust DNS Core
```bash
cd dns-core
# Run all unit tests
cargo test --test unit_tests

# Run integration tests (requires local environment)
cargo test --test dot_integration
```

---

## <a name="deployment"></a>Deployment

While optimized for Android, VantaDNS can be deployed in various environments:
*   **Local Linux/macOS**: Run the `dns-core` binary directly.
*   **Docker**: A `Dockerfile` is provided for containerized deployment.
*   **Cloud**: Compatible with Fly.io and Render (see `docs/cloud-deployment.md`).

### Android App Signing & Release Flow (`android/`)

Android only allows an in-place app update when the new APK is signed with the **same** signing key and has a strictly higher `android:versionCode`.

1. **Create a release keystore (once):**
   ```bash
   keytool -genkeypair -v -keystore vanta-release.jks -alias vanta \
     -keyalg RSA -keysize 2048 -validity 10000
   ```
   > **WARNING — BACK IT UP:** Keep `vanta-release.jks` and its passwords in a secure offline backup (never commit `.jks`, `.keystore`, or `.p12` files). Losing the keystore means nobody can ever update existing installs without uninstalling first.
   > Anyone currently running a debug-signed build must uninstall and reinstall once to switch to release-signed builds.

2. **Release checklist (a `git push` alone does not update users):**
   - Bump **both** `android:versionName` and `android:versionCode` in `android/AndroidManifest.xml`.
   - Build and checksum with `android/release.sh` (Git Bash on Windows or Linux/macOS):
     ```bash
     KEYSTORE=/path/to/vanta-release.jks KS_PASS=... KEY_ALIAS=vanta KEY_PASS=... ./android/release.sh
     ```
   - Publish the GitHub Release using the printed `gh release create app-v<ver> ...` command (app tags use `app-v<ver>`; `v*` tags are reserved for the Rust DNS core).
   - For Play Store builds without self-update permission/UI, build with `UPDATER=0 ./android/build.sh`.

---

## <a name="contributing"></a>Contributing

Contributions are welcome! Please read our [CONTRIBUTING.md](CONTRIBUTING.md) for details on our code of conduct and the process for submitting pull requests.

---

## <a name="security"></a>Security

If you discover a security vulnerability, please refer to our [SECURITY.md](SECURITY.md) for instructions on how to report it.

---

## <a name="license"></a>License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.

Copyright (c) 2026 **vincenzo-afk**

---

## <a name="acknowledgments"></a>Acknowledgments

*   Special thanks to the maintainers of the blocklists: **OISD**, **Hagezi**, **StevenBlack**, **PolishFiltersTeam**, and **1Hosts**.
*   Gratitude to the **Termux** community for providing a powerful Linux environment on Android.

---

<div align="center">
Built with ❤️ by <b>vincenzo-afk</b>
</div>
