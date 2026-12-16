# FluxLink 0.5

Experimental Android local file sharing and network speed lab. Use on trusted local networks.

## File sharing
Install the same build on both devices. Connect using Wi-Fi, a hotspot or Wi-Fi Direct. On the receiving device, start the secure file receiver and privately share its random pairing code and IPv4 address. On the sender, select the receiver address (or enter it in Destination A), paste the code and choose files. Files are received into Downloads/FluxLink. File records use AES-GCM with per-connection challenges and a random pairing secret; SHA-256 verifies completed files. This protocol has not been independently security-audited. Stop the receiver after use. Multiple files can transfer concurrently (up to four); each individual file uses one stream. No resume, folder hierarchy or Windows client yet.

## Speed lab
Start benchmark receiver on one device. Choose a duration (10/30/60 seconds), compare 1/2/4/8/16 streams, or auto tune to compare 1/2/4/8 streams across up to two manually entered receiver addresses. Source addresses can be inferred from interface subnets; this does not guarantee radio routing. Experimental A+B benchmark requires distinct routes and does not prove frequency aggregation. Wi-Fi Direct automatic and requested channel modes depend on firmware and local regulations. MLO reporting describes associated client links only.

Download the APK from GitHub Actions artifacts. Debug signing is temporary: Android may require uninstalling the earlier debug APK before installing an update. The in-app updater is implemented. Persistent signing secrets must be configured once before automatic release publishing and compatible updates work. This is an experimental build, not a device-tested release.

## Updates
On app launch/resume, FluxLink checks the latest GitHub Release if auto-check is enabled and the last successful check was at least six hours ago. Manual checks are available. Downloads require user confirmation; the updater validates SHA-256, package ID, version code and matching signing certificates before requesting installation. Android requires user confirmation and may require allowing installation from FluxLink. File transfers remain local; Internet is only needed for updates. No silent install.

For maintainers: store a private JKS (alias fluxlink, same store/key password) as base64 in the GitHub Actions repository secret FLUXLINK_KEYSTORE_BASE64 and its password in FLUXLINK_KEYSTORE_PASSWORD. Keep the key backup private. Trigger Build FluxLink APK on main after configuring secrets. CI publishes only permanently signed releases. Existing debug APKs may require a one-time uninstall and reinstall; back up received files first. Never commit the key or password.

## Modern interface
Use Home, Send, Receive and Settings. Connect devices to the same Wi-Fi or hotspot. Start receiving on the destination, then select it from Send on the source. Compare the eight-digit pairing code on both screens and approve; the file picker opens after pairing. Discovery uses local UDP; pairing uses ephemeral ECDH with commitment and a user-compared authentication code. QR pairing is an alternative (contains a private session secret; do not share screenshots publicly). Manual connection and Speed Lab remain available. Pairing and transfer protocols are experimental and not independently audited. Discovery may be blocked by router client isolation. Per-file progress is shown for the latest active file; no pause or resume yet.

## Bluetooth to Wi-Fi handoff
Start Receive and approve Bluetooth discoverability. On Send, tap Find nearby via Bluetooth and select the receiving phone or tablet (device list can include non-FluxLink devices). Compare the eight-digit pairing code on both screens. The receiver requests an Android local-only hotspot; credentials and transfer secret are encrypted in the authenticated pairing session. On the sender, accept Android's Wi-Fi connection confirmation. File sockets are bound to the requested network. Stop receiving to close the app-created hotspot. No internet or root is required. Android chooses hotspot band and may refuse if tethering is already active; use existing manual 6 GHz hotspot and Wi-Fi discovery as fallback. This feature is experimental and requires physical device testing.
