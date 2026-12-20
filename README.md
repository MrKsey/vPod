# vPod

**English** · [Русский](README.ru.md)

**vPod** is an Android app for monitoring and managing standalone VMware ESXi hosts (5.0–9.x) directly, without vCenter Server. It talks to the host over the vSphere SOAP API (HTTPS, port 443) and, for some host operations, over SSH. All data stays on the device.

## Why vPod?

At the time of writing, we could not find a maintained open-source Android app that provides full monitoring and management of a standalone ESXi host without vCenter:

- **VMware vSphere Mobile Client** is designed and tested for vCenter Server 6.0 and newer; it is not a standalone ESXi console.
- **VMware vSphere Mobile Watchlist** (the older app) could connect to an individual ESXi host, but it was discontinued, limited to watchlist-style monitoring and is not open source.
- Other third-party Android tools cover only narrow tasks and do not provide a full standalone ESXi console.

vPod was created to fill that gap: it connects directly to the ESXi host, needs no vCenter, no agent, no cloud service and no account. If you know a maintained open-source app that covers this use case, please open an issue.

## About VMware ESXi

A standalone ESXi host is a single hypervisor managed without vCenter Server. Its management API is the vSphere Web Services API: SOAP 1.1 over HTTPS on port 443, namespace `urn:vim25`, endpoint `/sdk/vimService`. vPod uses this API for inventory, performance metrics, events, tasks, sensors and management operations, and uses SSH for the license fallback and host operations such as `esxcli` commands.

```text
┌───────────────────┐      ┌────────────────┐      ┌──────────────────────────┐
│   Android device  │      │      vPod      │      │  Standalone ESXi host    │
│ UI, Room, alerts  │ ───► │ Kotlin + Go    │ ───► │ HTTPS 443 SOAP /sdk      │
│ background poll   │ ◄─── │ govmomi + SSH  │ ◄─── │ VMs, datastores, events  │
└───────────────────┘      └────────────────┘      └──────────────────────────┘
```

The app talks only to the ESXi hosts you add. There is no backend server and no telemetry.

## About the app

vPod is a native Android app (Kotlin, Jetpack Compose Material 3, Room, WorkManager) with a Go core built on [govmomi](https://github.com/vmware/govmomi) and packaged as an Android AAR with `gomobile`. Data is stored locally in Room (`vpod.db`); passwords are stored only in EncryptedSharedPreferences backed by Android Keystore. The app works offline with cached data and can poll hosts in the background. The interface is English-only. Minimum Android version is 8.0 (API 26).

<p align="center">
  <img src="docs/screenshots/screenshot-1.jpg" height="420" alt="vPod interface, screen 1">&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/screenshot-2.jpg" height="420" alt="vPod interface, screen 2">&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/screenshot-3.jpg" height="420" alt="vPod interface, screen 3">
</p>

<p align="center">
  <img src="docs/screenshots/screenshot-4.jpg" height="420" alt="vPod interface, screen 4">&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/screenshot-5.jpg" height="420" alt="vPod interface, screen 5">&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/screenshot-6.jpg" height="420" alt="vPod interface, screen 6">
</p>

## Key features

- **Direct standalone ESXi connection.** Add one or more ESXi 5.0–9.x hosts by address, user name and password; no vCenter is required. Addresses can be entered as `https://host/`, `http://host/`, `host` or `host:port` and are normalized to HTTPS on port 443.
- **TLS control.** Strict verification, TOFU certificate pinning (SHA-256) and a legacy TLS profile for old hosts; a global trust-all mode does not exist. The certificate fingerprint is shown before the first connection.
- **Encrypted credentials.** Passwords are stored only in EncryptedSharedPreferences + Android Keystore when "Save password" is enabled, and are never written to the database, logs or backups.
- **Hosts and dashboards.** Host cards with online/stale/error status, ESXi version and build, CPU/RAM/uptime/free space and VM counts; a host dashboard with overview tiles, ring gauges, sparklines, VM list with search and state filters, datastores, JSON/CSV export and a call log.
- **Background monitoring and history.** Foreground polling for the open host screen, WorkManager polling every 15 minutes, Room storage with raw/5m/1h rollups, configurable retention, a 300 MB database safeguard, backoff and an offline mode with cached data.
- **Graphs.** CPU, memory, network, disk and disk latency history for 1 hour, 24 hours, 7 days and 30 days, with gap detection, point selection and drag-to-inspect.
- **VMs, events and sensors.** VM details with resource consumption and sparklines, events and tasks with filtering and search, hardware sensors with status and units, alerts with local threshold rules and notifications.
- **Management operations.** VM power on/off/suspend/reset/shutdown guest/reboot guest, snapshots create/revert/remove, CPU and memory configuration, add disk, remove device, console screenshot and VM logs; host maintenance mode, reboot and shutdown, services, vSwitch/portgroup/DNS, NTP, local accounts, storage rescan, SNMP, SSH and host logs. Destructive operations require confirmation (double confirmation for the most dangerous ones), every operation is written to the audit log and a global "read-only" switch blocks management calls.
- **Update check.** About → Update checks the project's GitHub releases (`MrKsey/vpod`), shows the release notes and opens the release page. Automatic checks can be enabled in the same section.
- **English-only UI and themes.** System, light and dark themes, dynamic Material You colors on Android 12+, and tablet layouts.

## Installation

1. Download the APK from the [latest releases](https://github.com/MrKsey/vpod/releases/latest).
2. Choose the build for your device architecture:
   - `arm64-v8a` — most modern Android devices (64-bit ARM);
   - `armeabi-v7a` — devices with a 32-bit ARM architecture.
3. Install the APK. If prompted, allow installing apps from the selected source in Android settings.
4. Open vPod, tap **Add host**, enter the host address (for example `192.168.1.10` or `https://192.168.1.10/`), user name and password, check the certificate, test the connection and save the host.
5. Open the host dashboard and tap **Collect**; enable background monitoring or "Save password" if you want the app to poll the host in the background.

Updates are installed over the existing app without uninstalling it: every release is signed with the same key and has a higher `versionCode`. Hosts, settings and collected history are preserved. You can also check for updates in **About → Update**.

## Building from source

The build runs on Linux (or Git Bash on Windows). Go 1.26+, JDK 17, the Android SDK with platform 37.1 and build-tools 37.0.0, the Android NDK 27.0.12077973 and `gomobile`/`gobind` from the `golang.org/x/mobile` version pinned in `vspherecore/go.mod` are required.

Configure the environment variables with the actual paths:

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.0.12077973"
export JAVA_HOME="/usr/lib/jvm/java-17-openjdk-amd64"
export PATH="$JAVA_HOME/bin:$(go env GOPATH)/bin:$PATH"
```

### 1. Build the Go core (arm + arm64)

```bash
go install golang.org/x/mobile/cmd/gomobile@v0.0.0-20261210021432-8278c22f72ca
go install golang.org/x/mobile/cmd/gobind@v0.0.0-20261210021432-8278c22f72ca
scripts/build-aar.sh
```

The script builds `android/app/libs/vspherecore.aar` with `armeabi-v7a` and `arm64-v8a` native libraries and checks the 16 KB page alignment of the 64-bit library.

### 2. Build the APKs

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleRelease --console=plain
```

The finished APKs are written to `android/app/build/outputs/apk/release/`:

```text
vpod-<version>-arm64-v8a.apk
vpod-<version>-armeabi-v7a.apk
```

Release signing parameters are read from `~/.gradle/gradle.properties` (`vpod.keystore`, `vpod.keystore.password`, `vpod.key.alias`, `vpod.key.password`, `vpod.cert.sha256`) or from environment variables (`VPOD_KEYSTORE_PATH`, `VPOD_KEYSTORE_PASSWORD`, `VPOD_KEY_ALIAS`, `VPOD_KEY_PASSWORD`, `VPOD_CERT_SHA256`); they are never stored in the repository. Without a keystore the release build falls back to the debug signature — do not publish such APKs. The release workflow restores the keystore from GitHub secrets and verifies the certificate SHA-256 before publishing.

The version is defined in one place, `android/version.properties`: `versionName` is semantic (`MAJOR.MINOR.PATCH`) and `versionCode = major*1000000 + minor*1000 + patch`. Per-ABI version codes use an ABI slot (`base*10 + 1` for `armeabi-v7a`, `base*10 + 2` for `arm64-v8a`), so each architecture can be updated independently.

### 3. Tests

```bash
cd vspherecore
go test ./...

cd ../android
./gradlew :app:testDebugUnitTest --console=plain          # JVM unit tests
./gradlew :app:connectedDebugAndroidTest --console=plain  # instrumented tests, requires a device
```

### 4. Releases

1. Update `android/version.properties` (`versionName` and `versionCode`).
2. Add a `## [version] — date` section to `CHANGELOG.md` (each bullet on one line).
3. Commit and push `main`.
4. Create and push a tag `vX.Y.Z` matching `versionName`.
5. The `Release` workflow builds the signed APKs for both architectures, verifies the certificate SHA-256, creates `SHA256SUMS.txt` and publishes a GitHub release with the changelog section as release notes.

The `CI` workflow runs Go tests, builds the AAR and the APKs and uploads them as artifacts. It ignores documentation-only changes (`README.md`, `README.ru.md`, `CHANGELOG.md`, `LICENSE`, `docs/**`, `.gitattributes`, `.gitignore`) and local helper scripts that do not affect the app binary.

## Security

- Passwords are stored only in EncryptedSharedPreferences (AES-256) backed by Android Keystore; `allowBackup=false`, and passwords are not written to Room, audit logs or logcat.
- TLS: strict, TOFU pinning and legacy profiles per host; there is no global "accept all". A changed certificate produces `TLS_PIN_MISMATCH` with both fingerprints. All connections are HTTPS-only: an `http://` address is accepted in the UI but is upgraded to `https://`, because the ESXi API works only over HTTPS, and the network security config forbids cleartext for the platform stack.
- Management operations check host capabilities, require confirmation and are recorded in the audit log; a global read-only switch blocks them.
- No analytics, no telemetry, no cloud backend: the app connects only to the hosts you add and to GitHub when you check for updates.

vPod is not affiliated with VMware, Inc. or Broadcom Inc. VMware ESXi is a trademark of Broadcom Inc.

## Donations

You can support the project with a donation to any of the wallets below.

<table>
  <tr>
    <td align="center">
      <img src="docs/screenshots/donate/bitcoin.jpg" width="220" alt="Bitcoin QR code"><br>
      <b>Bitcoin</b><br>
      <code>bc1qdf9wryj6tnyyr7ed4dkfv03nn0dxjf27xshfcr</code>
    </td>
    <td align="center">
      <img src="docs/screenshots/donate/ethereum.jpg" width="220" alt="Ethereum QR code"><br>
      <b>Ethereum</b><br>
      <code>0xE22FAB5337A5506D9e7Ef9D4914De4d963Fbbf88</code>
    </td>
  </tr>
  <tr>
    <td align="center">
      <img src="docs/screenshots/donate/solana.jpg" width="220" alt="Solana QR code"><br>
      <b>Solana</b><br>
      <code>7XcNM2M9rndFbJdjRtyycxkQXq8dPXEP87toiQX4EZfx</code>
    </td>
    <td align="center">
      <img src="docs/screenshots/donate/tron.jpg" width="220" alt="Tron QR code"><br>
      <b>Tron</b><br>
      <code>TCYpTxSmdPNp4fmRwtPGk3HHBf77FypeA</code>
    </td>
  </tr>
</table>

## License

The project is distributed under the [GPL-3.0](LICENSE) license.
