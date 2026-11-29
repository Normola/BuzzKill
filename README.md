# BuzzKill

Android app for a sandboxed BLE lab. It monitors Bluetooth Low Energy devices
**you have enrolled from your own hardware**, using battery-cheap background
scanning, and notifies you when an enrolled device starts or stops advertising.

BuzzKill ships with no vendor or device database. It recognises only devices
that someone enrolled by tapping them in a foreground scan.

## Manufacturers

The **Manufacturers** screen browses two public registries, downloaded by the
phone on request and cached:

- **Bluetooth SIG company identifiers**: the ID at the start of BLE
  manufacturer data. This is the useful one for BLE.
- **IEEE OUI (MA-L)**: the first three bytes of a public MAC address. Most BLE
  devices use random addresses, so lookups skip locally administered ones.

Search by name or ID, filter by registry, and tap a company to add it to the
lab's own list with a note. The list can be exported as CSV. Scan results and
enrolled devices show their maker when it can be resolved.

The manufacturer list is for labelling only. It never matches or alerts on
devices that have not been enrolled.

## How background scanning stays cheap

- `BluetoothLeScanner.startScan(filters, settings, PendingIntent)` hands the
  scan to the OS. The Bluetooth chip matches the filters, the app process can
  stay dead, and `ScanResultReceiver` is woken only on a match.
- `SCAN_MODE_LOW_POWER` and one hardware filter per enrolled device (address,
  plus name + service UUID / manufacturer ID to handle address rotation).
- On chips with offloaded filtering, `FIRST_MATCH | MATCH_LOST` makes the chip
  report arrivals and departures itself. Otherwise a device counts as gone
  after 10 minutes unseen (`ScanResultReceiver.COOLDOWN_MS`).
- `BootReceiver` restarts the scan after a reboot or app update.
- An RSSI floor (default -85 dBm, `Store.rssiMin`) suppresses distant devices.

## Layout

| Path | What |
|---|---|
| `core/` | Plain-Kotlin matching and detect/lost tracking, with unit tests |
| `app/` | Android app: enrolment UI, background scan, notifications |
| `.github/workflows/android.yml` | CI/CD |

## Build

```
./gradlew :core:test          # unit tests, no Android SDK needed
./gradlew :app:assembleDebug  # needs the Android SDK
```

Min SDK 26 (Android 8), target SDK 35.

## Releases

Every push and PR runs the core tests and builds a debug APK (uploaded as a
workflow artifact). Releases are published automatically:

- every push to `main` publishes release `v0.1.<run number>`;
- pushing a tag `v*` (e.g. `git tag v1.0.0 && git push origin v1.0.0`)
  publishes that version.

Each release has `BuzzKill.apk`, a QR code linking to it (attached and shown
in the release notes and job summary), and GitHub's auto-generated release
notes. `releases/latest/download/BuzzKill.apk` always points at the newest.

Release signing uses these repository secrets; without them the release APK is
signed with the debug key:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | `base64 -w0 release.jks` |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | key alias |
| `KEY_PASSWORD` | key password |

The QR code links to the release asset. That works for anyone with a phone
only if the repository is public; for a private repo, the phone must be signed
in to GitHub with access to it.
