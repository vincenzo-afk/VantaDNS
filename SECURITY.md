# Security Policy

## Supported Versions

We currently support and provide security updates for the following versions of VantaDNS:

| Version | Supported |
| :--- | :--- |
| 3.x (Android App, `app-v3.*`) | ✅ Yes (updates are required in-app) |
| 2.x and older | ❌ No: update to the latest release |

## Security Model and Known Limits

- **Smart battery mode** (on by default) routes only ad-heavy apps (games, social, video, music, photo, news, browsers, plus apps you add) through VantaDNS. Other apps are not filtered at all while it is on; turn it off in Shield & Battery to cover every app.
- **Normal mode** filters the DNS lookups Android sends to the VPN's DNS server. Lookups apps send to a handful of well-known public resolvers (IPv4, UDP/53) are captured and filtered too; other traffic to those resolver addresses (DNS over TCP, IPv6, DoH/DoT) is dropped so apps fall back to system DNS. Apps using an *unlisted* resolver, their own DoH/DoT/DoQ, or hard-coded IPs can bypass Normal mode.
- **Ad-Strict mode** routes all traffic of the apps you select through an on-device filter: DNS to any server is filtered; DoT, DoQ and QUIC are refused (apps fall back to TCP TLS); TLS on 443/8443 must present a readable SNI that passes the blocklist (fail-closed). With Encrypted ClientHello only the outer public name is visible. Plain-text protocols on non-DNS ports are not inspected.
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
