# VantaDNS Privacy Policy

Effective date: 2026-12-01  
Contact: **itsmebk2007@gmail.com**  
Source code: https://github.com/vincenzo-afk/VantaDNS (MIT License)

---

## 1. Summary

VantaDNS is an on-device ad, tracker, and threat blocker. **We log nothing, run no VantaDNS servers, and collect no personal data, analytics, ads, or telemetry.**

## 2. How the Local VPN Works

- **Normal mode:** VantaDNS uses Android's `VpnService` to route only DNS lookups through a local on-device filter. Normal app traffic does not enter the VPN tunnel.
- **Ad-Strict mode:** When you explicitly enable Ad-Strict for selected apps, those apps' traffic is filtered locally on your phone (DNS, IP map, and TLS SNI). No traffic is sent to any VantaDNS server.
- **In-memory activity log:** The Live Activity list holds only the last 60 lookups in RAM and is cleared when protection stops.
- **Aggregate counters:** Weekly and monthly block counts and tracker company totals are stored locally on your device. No websites, timestamps, or browsing histories are saved.
- **No logs:** Release builds never write domain names, client addresses, or DNS packets to logs or files.

## 3. Data Sent to Third Parties

VantaDNS operates no servers. Blocked lookups never leave the phone. Nothing below is sent to the developer.

- **Encrypted DNS Resolvers (required for DNS to work):** Allowed DNS lookups are sent encrypted (DoH/DoT) directly to the resolver profile you choose in the app. Each query goes to one provider; the profile's second provider (**Cloudflare**, **Google**, or **Quad9**) is asked only if the first fails or does not answer within 2 seconds. Those resolvers see the allowed domain lookups you make. There is no unencrypted fallback.
- **Blocklist Downloads (Optional, Default Off):** Blocklists ship inside the app. VantaDNS downloads updated HaGeZi blocklists from **jsDelivr** (`cdn.jsdelivr.net`) only when you tap **Update now**, or weekly on unmetered Wi-Fi if you enable **Auto-update blocklists weekly**.
- **Decoy Queries and Prefetch (Optional, Default Off):** If enabled, extra lookups are sent to your chosen resolver.
- **App Update Checks (Required):** VantaDNS queries GitHub (`api.github.com`) when you open the app (at most once every 15 minutes) and about every 12 hours in the background, to compare the latest `app-v*` release version. New versions must be installed to keep using the app; ad blocking keeps running until you do. No user or device identifiers are sent. If you tap **Update**, the signed APK and its `.sha256` checksum are downloaded from GitHub Releases.

## 4. Permissions Explained

- **VPN (`VpnService`):** Required to intercept and filter DNS lookups locally on your device.
- **Internet (`INTERNET` / `ACCESS_NETWORK_STATE`):** Used only for encrypted DNS resolution, jsDelivr blocklist downloads, and GitHub app update checks/downloads.
- **Notifications (`POST_NOTIFICATIONS`):** Used for the optional weekly digest, leak alerts, thermal pause alerts, and "update required" notices.
- **Start at Boot (`RECEIVE_BOOT_COMPLETED`):** Restarts protection automatically after a reboot or app update if you left protection on.
- **Install Packages (`REQUEST_INSTALL_PACKAGES`):** Used only when you tap **Update** to install a VantaDNS APK from GitHub that has passed SHA-256 and signing-certificate checks. Android always asks for your confirmation.

## 5. Disclaimer

VantaDNS is provided **"as is"**, without warranty of any kind. Blocking ads and trackers may break some apps or websites, and VantaDNS is not a security guarantee.

## 6. Contact

For privacy questions, support, or security reports, contact **itsmebk2007@gmail.com**.
