# FluxLink 0.2

Experimental Android local file sharing and network speed lab. Use on trusted local networks.

## File sharing
Install the same build on both devices. Connect using Wi-Fi, a hotspot or Wi-Fi Direct. On the receiving device, start the secure file receiver and privately share its random pairing code and IPv4 address. On the sender, select the receiver address (or enter it in Destination A), paste the code and choose files. Files are received into Downloads/FluxLink. File records use AES-GCM with per-connection challenges and a random pairing secret; SHA-256 verifies completed files. This protocol has not been independently security-audited. Stop the receiver after use. Multiple files can transfer concurrently (up to four); each individual file uses one stream. No resume, folder hierarchy or Windows client yet.

## Speed lab
Start benchmark receiver on one device. Choose a duration (10/30/60 seconds), compare 1/2/4/8/16 streams, or auto tune to compare 1/2/4/8 streams across up to two manually entered receiver addresses. Source addresses can be inferred from interface subnets; this does not guarantee radio routing. Experimental A+B benchmark requires distinct routes and does not prove frequency aggregation. Wi-Fi Direct automatic and requested channel modes depend on firmware and local regulations. MLO reporting describes associated client links only.

Download the APK from GitHub Actions artifacts. Debug signing is temporary: Android may require uninstalling the earlier debug APK before installing an update. Persistent signing secrets and in-app updater are not configured. This is an experimental build, not a device-tested release.
