# FluxLink

Android network diagnostics for high-speed local file transfers. This initial version benchmarks TCP on hotspot, LAN and Wi-Fi Direct; it does not yet transfer files or update itself.

On both devices open FluxLink, show interfaces, start receiver on one and enter its IPv4 on the other. Compare 1, 2, 4, 8 and 16 streams. For dual-path testing enter distinct source and destination IPv4s for both links. Source binding is not proof of physical band aggregation; firmware may route both over one radio. Use only on trusted local networks. Stop the receiver after testing. Results are receiver-acknowledged decimal MB/s over a nominal 10-second window, not disk speed.

APK builds appear in GitHub Actions artifacts. Debug signing is temporary until persistent signing secrets are configured. Never commit a private signing key.
