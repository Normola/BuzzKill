# BuzzKill

Android app that watches for Bluetooth Low Energy devices using battery-cheap
background scanning. It alerts you when:

- a device **you enrolled** (by tapping it in a foreground scan) starts or
  stops advertising, or
- any device from a **manufacturer you chose** from the Bluetooth SIG list
  comes into range.

The app theme follows the system light/dark setting.

## Manufacturers

The **Manufacturers** screen browses two public registries, downloaded by the
phone on request and cached:

- **Bluetooth SIG company identifiers**: the ID at the start of BLE
  manufacturer data. This is the useful one for BLE.
- **IEEE OUI (MA-L)**: the first three bytes of a public MAC address. Most BLE
  devices use random addresses, so lookups skip locally administered ones.

Search by name or ID, filter by registry, and tap a company to add it to your
own list with a note. The list can be exported as CSV. Scan results and
enrolled devices show their maker when it can be resolved.

**Import CSV** loads a list back, e.g. one exported from another phone or
edited in a spreadsheet. Columns are matched by header (`source`, `id`,
`name`, `note`, `alert`) in any order; `alert` is optional (`true`/`yes`/`1`),
and a blank `name` is filled from the downloaded registries. Sources can be
`BLUETOOTH_SIG`/`SIG` or `IEEE_OUI`/`OUI`, and IDs like `4C`, `0x004c` or
`00-1a-7d`. You get a preview (new, replaced, skipped rows) before anything
changes. Imported rows replace entries with the same source and ID; the rest
of your list is kept.

### Manufacturer alerts

In the add/edit dialog of an entry, tick **Alert when a device from this maker
is nearby** (marked 🔔 in the list). Then start background monitoring, the
active scan, or both on the main screen.

- Alerts are per manufacturer, not per device: "Nearby: Apple, Inc. device"
  fires once, then stays quiet until no device from that maker has been seen
  for 10 minutes. Phones and trackers rotate their address every few minutes,
  so per-address alerts would repeat for the same device.
- Only arrivals alert; there is no "out of range" alert for manufacturers.
- The RSSI floor applies, so only nearby devices count.
- IEEE OUI entries never alert: most BLE devices use random addresses, so
  the OUI says nothing. Use a watch rule instead.

### Watch rules

**Watch rules** (main screen) alert on what a device broadcasts, with your
own label:

| Rule | Matches | Background scan |
|---|---|---|
| Name prefix | start of the advertised local name (AD 0x08/0x09), any case | no, active scan only |
| Service UUID | an advertised service UUID (AD 0x02–0x07); 16-bit short forms like `FFF0` are expanded | yes |
| Company ID | Bluetooth SIG ID in manufacturer data (AD 0xFF) | yes |

- Android's hardware filters match a whole device name, not a prefix, so name
  rules only fire while the active scan runs.
- A service UUID only matches if the device puts it in its advert. UUIDs that
  only appear in the GATT table after connecting can't be seen by a scan.
- Rules share the per-watch cooldown and RSSI floor with manufacturer alerts.

### Background scan: filter slots and rotation

The background scan gets one hardware filter per company-ID or service-UUID
watch. The Bluetooth chip has a fixed number of filter slots, which
Android doesn't expose, so BuzzKill keeps a budget (default 16, the
**Filter slots** button cycles it):

- Enrolled devices always get their filters. Watched makers are split into
  groups that fit in the remaining slots.
- With more than one group, an alarm moves the scan to the next group every
  3 minutes. Each maker is then only watched part of the time: with 3 groups,
  a maker is covered 1 minute in 3, and a short visit can be missed. The
  per-maker cooldown is stretched by the off-rotation time so a maker that
  stays nearby isn't re-alerted when its group comes back.
- In Doze (phone idle, screen off for a while) Android delivers these alarms
  at most every ~9 minutes or so, so rotation slows down.
- If the chip reports it is out of slots (`SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES`),
  the budget is halved and the scan restarted. Some phones don't report this
  and silently filter on the main CPU instead; alerts still work, but cost
  more battery.
- Any other scan failure posts a "scan problem" notification and shows on the
  main screen, so a dead scan doesn't look like an empty room.
- Name-prefix rules can't be filtered in hardware and are skipped by the
  background scan.
- On chips without hardware lost-detection, results are batched every 15 s
  when manufacturers are watched (if the chip supports batching), so busy
  makers don't wake the app for every advert. Alerts can then lag up to 15 s.

### Active scan

**Active scan** runs an unfiltered scan in a foreground service (with an
ongoing notification and a Stop button). It sees every advert and matches all
watches in code, so there is no slot limit and name-prefix rules work.

- It uses noticeably more battery than the background scan.
- Android pauses unfiltered scans while the screen is off, and resumes them
  when it comes back on. Leave background monitoring on to cover screen-off.
- Enrolled devices are still handled by the background scan only. Both scans
  share the same sightings, so a maker never alerts twice.
- The scan restarts every 25 minutes, because Android downgrades scans that
  run longer than 30.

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
