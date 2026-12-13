# Security Policy

## Supported Versions

We currently support and provide security updates for the following versions of VantaDNS:

| Version | Supported |
| :--- | :--- |
| 3.x (Android App, `app-v3.*`) | ✅ Yes (updates are required in-app) |
| 2.x and older | ❌ No: update to the latest release |

## Security Model and Known Limits

- **Smart battery mode** (optional, off by default) routes only ad-heavy apps (games, social, video, music, photo, news, browsers, plus apps you add) through VantaDNS. Other apps are not filtered at all while it is on; turn it off in Shield & Battery to cover every app.
- **Normal mode** filters the DNS lookups Android sends to the VPN's DNS server. Lookups apps send to a handful of well-known public resolvers (IPv4, UDP/53) are captured and filtered too; other traffic to those resolver addresses (DNS over TCP, IPv6, DoH/DoT) is dropped so apps fall back to system DNS. Apps using an *unlisted* resolver, their own DoH/DoT/DoQ, or hard-coded IPs can bypass Normal mode.
- **Ad-Strict mode** routes all traffic of the apps you select through an on-device filter: DNS to any server is filtered; DoT, DoQ and QUIC (on any port) are refused so apps fall back to TCP TLS; TLS on every port must present a readable SNI that passes the blocklist (fail-closed), plain HTTP is checked by its Host header, and non-TLS traffic on 443/8443 is refused. With Encrypted ClientHello only the outer public name is visible. Other plain-text protocols are only IP-checked. The local proxy requires per-session credentials and frees idle relays quickly.
- **Private DNS:** if Android's Private DNS is set to a hostname, lookups bypass VantaDNS; the app detects this and warns on the home screen.
- **Protection packs** are curated lists (fingerprinting, session replay, telemetry, cloaked trackers) plus a small set of first-party collection labels (`smetrics.` etc.). They are not exhaustive. Fraud-prevention fingerprinting used by banks and logins is intentionally not blocked.
- **Malicious answer detection** refuses DNS-rebinding answers (public names resolving to private, loopback or link-local addresses; local names such as `.local`/`home.arpa` and helpers like `nip.io` are exempt) and CNAME chains longer than 8. It does not detect a resolver lying with public addresses; use a trusted encrypted resolver.
- **ECH:** in Ad-Strict apps only, HTTPS/SVCB lookups are answered with no data so apps fall back to a readable host name; if an app still uses ECH, only the outer public name can be checked. Normal mode leaves ECH untouched.
- **DNS-tunnel detection** is a heuristic that alerts (and blocks only if you enable it); it is not a guarantee against exfiltration.
- **Blocklists** come from HaGeZi via jsDelivr over HTTPS without publisher signatures. Downloads are size-, rule- and syntax-limited, rejected if they block core domains (canary check), and swapped in atomically.
- **Updates** are accepted only from this repository's GitHub releases, must pass a SHA-256 check and be signed with the same certificate as the installed app.
- Security regression tests and DNS/TLS parser fuzzing run in CI before every release (`android/tools/security_tests.sh`).

## Reporting a Vulnerability

We take the security of VantaDNS seriously. If you believe you have found a security vulnerability, please report it to us privately.

**Do not open a public GitHub issue for security vulnerabilities.**

Instead, please send an email to **itsmebk2007@gmail.com** with the following information:

*   A description of the vulnerability.
*   Steps to reproduce the issue.
*   Potential impact of the vulnerability.
*   Any suggested fixes or mitigations.

We will acknowledge receipt of your report within 48 hours and provide a timeline for a fix. We appreciate your help in keeping VantaDNS secure for all users.
