<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/mark-white-512.png">
  <img src="docs/assets/mark-black-512.png" alt="VantaDNS Logo" width="140" />
</picture>

# VantaDNS

**Privacy-first, system-wide ad & tracker blocker for Android — native local-VPN app with encrypted DoH/DoT, Ad-Strict full-tunnel mode, and zero telemetry.**

[![Android CI](https://github.com/vincenzo-afk/VantaDNS/actions/workflows/android.yml/badge.svg)](https://github.com/vincenzo-afk/VantaDNS/actions/workflows/android.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)
[![Android App](https://img.shields.io/badge/Android%20App-v2.2-111214.svg)](https://github.com/vincenzo-afk/VantaDNS/releases)
[![Platform](https://img.shields.io/badge/platform-Android%208%2B-lightgrey.svg)](https://github.com/vincenzo-afk/VantaDNS)

[**Website**](https://vantadns.vercel.app/) • [**Repository**](https://github.com/vincenzo-afk/VantaDNS) • [**Documentation**](docs/) • [**Report Bug**](https://github.com/vincenzo-afk/VantaDNS/issues) • [**Request Feature**](https://github.com/vincenzo-afk/VantaDNS/issues)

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
- [What Leaves Your Phone](#what-leaves)
- [Blocklist Sources](#blocklist-sources)
- [Project Structure](#project-structure)
- [Features & Roadmap](#features-roadmap)
- [Testing](#testing)
- [Release Signing](#deployment)
- [Contributing](#contributing)
- [Security](#security)
- [License](#license)
- [Acknowledgments](#acknowledgments)

---

## <a name="about-the-project"></a>About the Project

**VantaDNS** is a standalone Android ad, tracker, and threat blocker built as a lightweight native app (`android/`). It runs entirely on your phone: there is no VantaDNS server, account, or cloud component. VantaDNS creates an on-device local `VpnService` tunnel—no root required—so your DNS queries are filtered locally before allowed lookups leave your phone over encrypted DNS-over-HTTPS (DoH) or DNS-over-TLS (DoT).

### The Problem It Solves

System-wide ad blocking on Android usually requires rooting, third-party VPN providers that route all your traffic through remote servers, or trusting closed-source blockers. VantaDNS keeps filtering 100% on-device: normal app traffic never enters the tunnel in standard mode, nothing is logged to disk or sent to any VantaDNS server, and you stay in control with per-app bypasses, Ad-Strict full-tunnel mode, and open-source code.

---

## <a name="key-features"></a>Key Features

*   🛡️ **Native Local-VPN App (No Root)**: Filters DNS on-device via Android `VpnService` with zero-wakeup `poll()` packet handling.
*   🔐 **Encrypted Upstream DNS**: Routes allowed lookups over DoH / DoT to Cloudflare, Google, or Quad9 one provider per query (the next is asked only if the first fails); no plaintext fallback.
*   🎯 **Ad-Strict Full-Tunnel Mode**: Optional `hev-socks5-tunnel` full-tunnel filtering for selected apps: DNS to any server, DNS-informed IP blocking, fail-closed TLS SNI checks, and DoT/DoQ/QUIC refused so apps fall back to inspectable TLS. Limits are listed in [SECURITY.md](SECURITY.md).
*   🕵️ **CNAME Uncloaking & Bypass Guard**: Catches first-party tracker aliases and blocks lookups of known DoH/DoT providers that apps use to sneak around the filter.
*   🧬 **Advanced Protection Packs**: Built-in fingerprinting & session-replay blocking (FingerprintJS, Hotjar, FullStory, Clarity...), app/OS telemetry blocking (Amplitude, Mixpanel, Crashlytics, Xiaomi, OPPO, Huawei...), first-party/CNAME-cloaked tracker detection (Adobe, Eulerian, AT Internet, Criteo...), and tracker classification by category and owning company. Bank/login fraud checks are deliberately not blocked.
*   🧯 **Malicious DNS Answer Protection**: Refuses DNS-rebinding answers (public names pointing at your LAN) and abnormal CNAME chains.
*   🔍 **Privacy Diagnostics**: Shows the TLS version/cipher of VantaDNS's own encrypted DNS, every third party VantaDNS itself contacts, and Ad-Strict TLS visibility including Encrypted ClientHello (ECH). Optional single-DNS-provider mode.
*   🎭 **Anti-Profiling & Leak Detection**: Optional decoy queries, DNS data-leak heuristics, and per-app bypass rules.
*   🔋 **Eco & Thermal Protection**: Automatically enters eco mode on low battery/battery saver and pauses protection if the phone gets critically hot.
*   🔄 **Required App Updates**: When a new version is published, the app shows an in-app banner, an "Update required" screen and a notification; updates are SHA-256 and signing-certificate verified. Blocklists ship inside the APK, and weekly blocklist refresh is **off by default**.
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

---

## <a name="getting-started"></a>Getting Started — Android App (Main Route)

### <a name="prerequisites"></a>Prerequisites

| Component | Requirement | Note |
| :--- | :--- | :--- |
| **Android OS** | 8.0 (API 26) or higher | No root required. |
| **Private DNS** | Set to **Off** | `Settings > Network > Private DNS > Off` for full coverage. |
| **Build Tools** *(source builds only)* | JDK 11+, Android SDK (build-tools `35.0.0`, `android-35`), NDK, Python 3 | No Gradle needed. |

### <a name="installation-android"></a>Install APK

1. Open **[vantadns.vercel.app](https://vantadns.vercel.app/)** on your Android phone and tap **Download for Android** (or get `VantaDNS-<version>.apk` from [GitHub Releases](https://github.com/vincenzo-afk/VantaDNS/releases)).
2. Install the APK and open **VantaDNS**.
3. Tap the power button and grant the Android VPN permission.
4. *(Recommended)* Enable **Always-on VPN** in `Settings > Network > VPN > VantaDNS`.
5. New versions are offered automatically (in-app and by notification) and must be installed to keep using the app; protection stays on meanwhile.

### <a name="installation-source"></a>Build Android App from Source

```bash
git clone --recurse-submodules https://github.com/vincenzo-afk/VantaDNS.git
cd VantaDNS/android
./build.sh
# Output: android/build/VantaDNS.apk
```

---

## <a name="what-leaves"></a>What Leaves Your Phone

Filtering, caching, statistics and logs all stay on the device. VantaDNS runs no server and collects nothing. The only outbound connections are:

| Connection | When | Who sees it |
| :--- | :--- | :--- |
| Encrypted DNS (DoH/DoT) for **allowed** lookups | Always (DNS cannot work without a resolver) | The resolver profile you pick (Cloudflare / Google / Quad9) |
| Blocklist refresh | Only if you tap **Update now** or enable weekly auto-update (off by default) | jsDelivr CDN (your IP, no DNS data) |
| App update check / download | When you open the app (at most every 15 min) and about every 12 h in the background; download when you tap **Update now** | GitHub (your IP, no DNS data) |
| Decoy queries / prefetch | Only if you enable them (off by default) | Your chosen resolver |

Blocked lookups never leave the phone. There is no plaintext DNS fallback: if encrypted DNS is unreachable, lookups fail instead of leaking.

---

## <a name="blocklist-sources"></a>Blocklist Sources

VantaDNS aggregates several high-authority blocklists to ensure maximum coverage:

| Source | Approx. Rules | Focus |
| :--- | :--- | :--- |
| **Hagezi Pro++** | 240,000 | Aggressive ads, tracking, phishing and scam blocking. |
| **OISD Big** | +154,000 new | Broad ad/tracker coverage with very few false positives. |
| **StevenBlack** | +84,000 new | Unified hosts for ads and malware. |
| **KADhosts** | +4,000 new | Fraud, scam and malware prevention. |
| **Hagezi Pro (wildcard)** | +2,000 new | Extra domains not in Pro++. |
| **AdGuard DNS filter** | small overlap | EasyList/EasyPrivacy simplified for DNS. |
| **VantaDNS custom lists** | small | Mobile-app SDKs, YouTube, Spotify, custom. |

"New" counts are domains not already in a list above. After de-duplication the app ships about **420,000** blocked domains. The build script `android/tools/build_blocklist.py` prints the exact numbers. Entries in `allowlists/` are removed from the merged list.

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
├── config/blocklists/  # Blocklists bundled into the APK at build time
├── allowlists/         # Custom domain allowlists bundled into the APK
└── docs/               # Guides and assets
```

---

## <a name="features-roadmap"></a>Features & Roadmap

*   [x] Native Android local-VPN app (`android/`) with no root required
*   [x] Encrypted upstream DNS over DoH and DoT (Cloudflare, Google, Quad9)
*   [x] Ad-Strict full-tunnel mode (`hev-socks5-tunnel`) + TLS SNI filtering
*   [x] CNAME uncloaking, known-DoH/DoT bypass guard, and DNS-tunnel leak detection (heuristic)
*   [x] Home-screen widget, Quick Settings tile, and JSON backup/restore
*   [x] Required in-app updates via GitHub Releases (`app-v*`), SHA-256 + signer verified
*   [ ] Per-app custom DNS rules

---

## <a name="testing"></a>Testing

### Android App (On-Device Verification)
```bash
# With USB debugging enabled and VantaDNS protection ON:
bash android/tools/device_test.sh
```

---

## <a name="deployment"></a>Release Signing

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
   - Publish by pushing an `app-v<ver>` tag: the `release` job in `.github/workflows/android.yml` builds, signs (secrets live only in the protected `release` environment) and publishes it.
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
*   **heiher** for `hev-socks5-tunnel`, which powers Ad-Strict mode.

---

<div align="center">
Built with ❤️ by <b>vincenzo-afk</b>
</div>
