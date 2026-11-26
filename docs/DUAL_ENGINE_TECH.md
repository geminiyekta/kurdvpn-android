# KurdVPN — Dual Engine Android integration specification

## Required independently tested deliverables

1. Compile and pin MasterDnsVPN's supported Go Android core as a vetted AAR. Validate exported Kotlin/Java classes against the AAR actually shipped. No reflection-based guesses and no download-time dynamic executable loading.
2. Wrap MasterDnsVPN lifecycle behind `TunnelEngine` with `start`, `stop`, `status`, and explicit `protect(socket)` calls. Add connectivity tests through the native engine to a domain endpoint, not merely a listening port.
3. Keep **one** Android `VpnService` with one TUN interface. Implement a packet router reading TUN packets, DNS resolution and domain/IP policy maps, and forwarding to Xray or MasterDNS local tunnel based on routing rules. A second VpnService cannot be treated as an independent simultaneous system VPN.
4. Protect all engine sockets with `VpnService.protect` to prevent loops. Route DNS through a trusted protected resolver and account for ECH, HTTPS/SVCB and IPv6; IP-only traffic cannot always be classified by domain. Never claim domain routing is universal.
5. Enforce fail-closed paths when a selected tunnel fails. Add cold-start, airplane-mode, network-switch and VPN revoke tests, including no direct fallback leak.
6. Build instrumented tests on Android 12–16, including VLESS+REALITY, WS/TLS, MasterDNS ChaCha20/AES-GCM, two simultaneous engines, TLS validation, IPv4/IPv6, reconnection, and DNS leak behavior.
7. Release UI's `White DNS` and `Dual` Connect buttons only after functional tests pass on real devices.

Until these deliverables pass, the Android app MUST NOT represent those modes as connected.

Reference: https://developer.android.com/reference/android/net/VpnService
MasterDNS client source: https://github.com/Hidden-Node/MasterDnsVPN-AndroidClient
