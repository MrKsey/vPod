# Changelog

All notable changes to vPod are documented here. The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses [Semantic Versioning](https://semver.org/).

The release workflow publishes the section of the tag as the GitHub release body, so every release has a short human-readable summary of what changed. Keep each bullet on a single line: GitHub turns every newline in a release body into a hard break, so a wrapped bullet would render as a narrow column instead of using the full width.

## [1.2.4] — 2026-12-21

### Added

- **Connecting to ESXi is now shown with an animation.** While the app restores a session or runs the first full poll after opening a host, host cards, the host dashboard and the VM card show an animated spinner with "Connecting to ESXi…" instead of "Data stale", and the dashboard also shows a progress bar.
- **Screens refresh when connecting finishes.** Host cards, the dashboard and the VM card reload automatically as soon as the initial connection and poll complete.

## [1.2.3] — 2026-12-20

### Fixed

- **Host addresses are normalized consistently.** `http://`, `https://`, addresses without a scheme, with or without a port and a trailing slash all resolve to the same host key, so a saved password and certificate pin are reused when the address is edited; the Go core treats `http://` as `https://` because the ESXi API is HTTPS-only and defaults to port 443.
- **The host card no longer hides the host name.** The six action buttons moved from the top app bar to a separate row under the title, so the full address is visible.
- **The host card shows only the data that matters.** The "Connected…" and "API … · role …" lines and the call-log block under Collect / Export JSON were removed.

### Changed

- **Disconnect uses the same icon everywhere.** The main screen now uses the `ic_disconnect` (link off) icon, matching the server screen; `ic_power` is no longer used in the UI.
- **Firewall rulesets removed from the UI.** Host management → System no longer exposes firewall ruleset controls; the Go core methods remain available, but the app does not call them.

## [1.2.1] — 2026-12-19

### Fixed

- **Online status after Disconnect.** The main screen and the server screen now show the correct status after disconnecting from a host.
- **Host card layout restored.** The host card uses the 1.2.0 button layout and accent color is shown only as a stripe; the disconnect icon is used on the host screen.
- **Add host / Edit host field order.** The card name field is at the top and the field order is the same in both dialogs.

### Changed

- **About screen cleanup.** Removed the APK signature, Go and Go core rows; the license row shows GPL-3.0.
- **Host and VM details cleanup.** Removed the Uptime graph from the host dashboard and the Power state row from VM → Resources.

## [1.0.0] — 2026-12-20

### Added

- **Direct standalone ESXi support.** Connect to ESXi 5.0–9.x over HTTPS SOAP 1.1 (`urn:vim25`) without vCenter, with strict, TOFU-pinned and legacy TLS profiles.
- **Hosts and dashboards.** Multiple hosts, add/edit/delete, encrypted password storage, host cards, overview tiles, ring gauges, sparklines, VM list with search and filters, datastores, JSON/CSV export.
- **History and graphs.** Background polling with a foreground service and WorkManager, Room storage with raw/5m/1h rollups, retention, offline cache, 1h/24h/7d/30d graphs with gaps and point selection.
- **VM, event and sensor views.** VM details and consumption, events and tasks, hardware sensors, alerts and notifications.
- **Management operations.** VM power, snapshots, CPU/memory configuration, disks and devices, console screenshot and logs; host power, services, network, NTP, accounts, storage rescan, SNMP, SSH and logs, with confirmations, audit log and a read-only switch.
- **About screen.** Version, donation addresses, update check via GitHub Releases and source code link.
