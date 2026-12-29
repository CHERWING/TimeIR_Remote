# TimeIR Remote （时控红外遥控）

[中文](README.md) | **English**

[![Release](https://img.shields.io/github/v/release/CHERWING/TimeIR_Remote)](https://github.com/CHERWING/TimeIR_Remote/releases) [![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-green)]() [![License](https://img.shields.io/badge/license-AGPL--3.0-blue)]()

> An infrared remote with scheduled tasks: fire IR automatically at a set time or for a set period — even with the screen locked, and after a reboot.

- App name: **TimeIR Remote** （时控红外遥控， formerly "Universal Remote · Standalone")
- Author: **CHERWIN**
- Current version: **v1.9.2**
- Repository: [CHERWING/TimeIR_Remote](https://github.com/CHERWING/TimeIR_Remote)
- Positioning: a standalone IR remote that needs no root, no LSPosed, and no OEM remote app. Its core feature is **scheduled, automatic IR transmission**.

> Note: `DESIGN.md` is an early design draft (including planned items such as JSON export, share-code scanning, and long-press repeat). This README describes what is actually implemented.

## Why this exists

Existing IR remote apps are basically manual-only: open the app, find the remote, tap a button. **There is no way to set a scheduled task.** If you want the air conditioner at your shop or home to turn on automatically in the morning and off at closing time or bedtime, someone has to be there to press the button. Forget, and it runs all night wasting power; or you arrive at the shop and find it was never pre-cooled.

TimeIR Remote solves exactly that: **set a schedule or time window for any IR device, and the phone fires the IR signal automatically when the time comes** — for example, turn the AC on at 8:30 every day in Cool mode at 26°C, and turn it off at 22:00. It works with the screen locked, schedules are restored automatically after a reboot, and no root is required.

## Screenshots

| Minimal Flat | Glassmorphism | Dark Gauge | Warm Orange |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/ac-flat.png" width="200"> | <img src="docs/screenshots/ac-glass.png" width="200"> | <img src="docs/screenshots/ac-gauge.png" width="200"> | <img src="docs/screenshots/ac-warm.png" width="200"> |

| Schedules | Settings | Remote control |
| :---: | :---: | :---: |
| <img src="docs/screenshots/schedule.png" width="200"> | <img src="docs/screenshots/settings.png" width="200"> | <img src="docs/screenshots/remote.png" width="200"> |

## Features

- **Full built-in code database**: 13 device types / 1,675 brands / 7,354 models (about 56 MB, 9,043 files). Works out of the box; no need to download codes online.
- **Add devices by trying codes one by one**: after picking a device type, brands are grouped A–Z by pinyin initial (with a letter index on the right for quick jumps). Tap a brand and the app sends test codes for candidate models one at a time; when the device reacts, that model is confirmed — you don't need to know the exact model first. Brands with a matching tree narrow down key by key; air conditioners are tested model by model with a power-on frame. Manual model selection is also supported.
- **No home screen — straight to the remote**: the app opens directly on the last-used remote. A side drawer switches devices in one tap (long-press to rename/delete), with a big orange round button at the bottom center of the drawer to add a device, and a gear at the top right for settings.
- **State-based AC panel**: power, mode (Cool / Heat / Auto / Fan / Dry), temperature, fan speed, swing direction, and extra functions (aux heat, sleep, clean, turbo, eco, etc., filtered by what the model supports). A complete state frame is generated at runtime. The remote page style follows the theme (AC and TV styles are linked; see "Five themes" below).
- **Fixed-code remotes**: TVs, set-top boxes, fans, and other fixed-code devices. Styles are linked with the AC panel (round buttons + D-pad + volume/channel rockers, or large card-style key grids). Unavailable keys are greyed out as placeholders, and keys give haptic feedback.
- **Prominent schedule entry**: a large card at the top of every remote page shows the next run time; tap it to open schedules. The card color follows the theme.
- **Scheduling**: single time point, or a time window (start action → end action, may cross midnight); once / daily / weekdays / weekends / custom days of week; effective date range, skip next run, enable/disable. Quick presets on the list page create a schedule in one tap; creating/editing is all on one page, any hour and minute can be set, and a live summary sentence at the bottom confirms what you set. For ACs you can set "power on with mode · temperature · fan speed"; for fixed-code devices you pick a single key.
- **Runs while locked and after reboot**: exact alarms plus direct background transmission, with no dependency on waking the lock-screen UI. Schedules are re-armed automatically after reboot, time changes, timezone changes, and app updates.
- **Five themes + large-text mode**: theme and remote-page style are merged into one setting — Follow system (light: Minimal Flat / dark: Dark Gauge) / Minimal Flat / Glassmorphism / Dark Gauge / Warm Orange. Each theme decides the whole app's colors and the remote page style. The glassmorphism background color is customizable (presets + hue/lightness sliders), and large-text mode can be layered on top. Pick a theme from the color palette in Settings.
- **Chinese key names**: about 170 common keys have unified Chinese names, shared across the remote page, schedules, and matching flow. Vendor-private keys not in the table keep their original English names.
- **Import enhanced-module JSON**: import devices and AC schedules from a file or clipboard exported by the enhanced module.
- **Schedule execution log**: records every alarm trigger and send result, so troubleshooting doesn't need a computer.
- **In-app updates**: check for updates in Settings and download/install the new APK directly from GitHub Releases.
- **Permission check**: a pinned entry at the top of Settings with a status badge (All OK / N items to fix). It really checks, item by item, exact alarms, battery-optimization whitelist, IR blaster, notification permission, and auto-start/power-saving settings. Tapping an item that isn't enabled jumps straight to the corresponding system settings page, and the status refreshes when you return. No root needed.
- **Remote control (LAN + cloud, dual channel)**: another device sends commands; this phone fires the IR. On the executor (the phone placed next to the controlled device), enable the remote service in Settings → "Remote control" (foreground service, restored on boot). The controller auto-discovers it on the same Wi-Fi or takes a manually entered IP; after pairing with a 6-digit code it can remotely control all of the executor's devices (AC state sync, receipt-based correction, disconnect prompts with retry), and can also view the executor's schedules read-only. The controller itself needs no IR blaster and no devices of its own.
- **Cloud remote (phase 2)**: control from outside, not on the same Wi-Fi. Once the remote service is on, the executor keeps a long-lived connection through a wss relay (there is no default relay; fill in your own self-hosted/Worker relay address in the advanced settings on the remote page, e.g. `wss://relay.example.com/ws` with your own domain; self-hosting: [server/README.md](server/README.md), Cloudflare Worker relay: [server/cloudflare/README.md](server/cloudflare/README.md)). The page shows a cloud ID (`XXXX-XXXX-XX`, copyable) and cloud status. On the controller, "Add remote device → Add via cloud" and enter the cloud ID plus the same 6-digit pairing code. Paired executors record their channel (LAN / cloud / dual; LAN-paired ones automatically get a cloud ID, forming a dual channel), and the list and remote-page banner show the current channel.
- **Low-latency remote + primary/backup relays (v1.9.2)**: the app remembers each executor's last successful channel and connects directly (off the same subnet it goes straight to cloud instead of trying LAN and waiting for a timeout; LAN connect timeout is down to 800 ms, and returning to the same Wi-Fi re-probes asynchronously on entering the list/remote page and switches back to LAN). The controller reuses a long-lived cloud connection (stays up after auth, repeated key presses don't reconnect; target is under 1 second per cloud command). Relays come in primary/backup: the backup can be a Worker or self-hosted relay; the executor connects to both, the controller uses the currently selected one (switchable manually), and with automatic failover on, an unreachable current relay falls over to the other automatically.

## Code database credits

- Code database from [ysard/mi_remote_database](https://github.com/ysard/mi_remote_database);
- Assets directory layout references [halifox/android_xiaomi_ir_lab](https://github.com/halifox/android_xiaomi_ir_lab).

Thanks to the upstream projects. Upstream is licensed under **AGPL-3.0**; this project includes/derives from the upstream code database, so it is likewise recommended to be released under **AGPL-3.0**. Please comply with the upstream license when using and distributing it.

## Install & usage

1. Download the APK from [GitHub Releases](https://github.com/CHERWING/TimeIR_Remote/releases) and install it (upgrades keep the same signature, so your data is preserved).
2. On first launch, go to Settings → "Permission check" and confirm each item: exact alarms, battery-optimization whitelist, notification permission. Tapping an item that isn't enabled jumps to the system settings. On HyperOS, also enable auto-start and set power saving to "No restrictions" as prompted on the page.
3. Tap "+ Add device", pick a type/brand and match by trying codes, or select a model manually. You can also use "Import enhanced-module JSON" in Settings to quickly import AC devices and schedules from a file exported by the enhanced module.
4. The app opens straight to the last remote page: a state panel for ACs, a fixed-code panel for everything else. The orange "Schedules" card at the top opens scheduling, the side drawer switches/adds devices, and the gear at the top right opens Settings.
5. **Unattended-use reminder**: when a schedule runs, keep the phone near the controlled device with nothing in between. Most phones have the IR blaster on the back, so placing the phone back-side up gives a steadier signal. The schedule list has a dismissible illustrated reminder card at the top, and the permission-check page has a permanent short version at the bottom.
6. **LAN remote control**: on the executor phone, Settings → "Remote control" → enable the remote service, and note the IP and 6-digit pairing code shown. On the controller, on the same Wi-Fi, Settings → "Remote control" → "Add remote device": pick the auto-discovered executor or enter its IP manually, then enter the pairing code. After that, tap the paired executor → pick a device to control it remotely (the top bar shows "Remote · executor name"). Keep the executor near the controlled device, back-side up, and enable auto-start plus the battery whitelist as the permission-check page suggests, so it stays alive.
7. **Cloud remote control**: after enabling the remote service, the executor's remote page shows the cloud status (connected / reconnecting) and cloud ID; tap "Copy" and send it to the controller. When the controller is not on the same Wi-Fi: Settings → "Remote control" → "Add remote device" → "Add via cloud", enter the cloud ID plus the executor's same 6-digit pairing code. From then on it works like LAN: tap the executor, pick a device. The last successful channel is remembered for direct connection — LAN on the same Wi-Fi, straight to cloud otherwise (returning to the same Wi-Fi auto-probes and switches back when you enter the remote/remote-control page), with list badges and a remote-page banner showing the current channel. **Primary/backup relays**: in "Advanced settings" on the remote page, fill in a primary relay (e.g. self-hosted `wss://relay.example.com/ws`, replacing the example domain with your own) and a backup relay (e.g. a Worker domain `wss://relay2.example.com/ws` or a `workers.dev` address; deployment: [server/cloudflare/README.md](server/cloudflare/README.md); self-hosting: [server/README.md](server/README.md)), choose which is currently in use, and toggle automatic failover. The executor connects to both relays at once (the remote page shows each connection status); the controller connects to the currently selected one. If the current relay can't connect and failover is on, the controller automatically retries via the other relay and switches the selection accordingly (commands already sent are not resent, to avoid firing twice). Fill in the same primary/backup addresses on both phones.
8. Troubleshooting: Settings → "Schedule execution log" shows whether alarms fired and the send results (cloud commands are marked "Remote · Cloud"). You can also watch `adb logcat -s Standalone` for logs such as `ac send`.

### Remote-control security notes

- The LAN channel uses plain HTTP (port 8765), with a 6-digit pairing code for pairing plus a random token to authenticate commands; failed pairing attempts are rate-limited. **Use it only on a trusted LAN (your home/shop Wi-Fi)**. Do not port-forward it to the public internet, and do not enable the remote service on public Wi-Fi.
- The cloud channel connects to the relay over **wss (TLS)**, so the pairing code and token never cross the network in plain text. **Token verification happens locally on the executor**; the relay only forwards frames by cloud ID, stores no commands, and makes no business decisions. The cloud ID is an address, not a password — the real credential is the random token issued after pairing. Don't share the pairing code with people who shouldn't have it.
- The pairing code is shared by both channels and can be refreshed at any time (this only affects new pairings). Paired controllers can be revoked one by one on the executor; revoking invalidates both LAN and cloud access at once.
- Self-hosted relays should use wss, and the server should be kept secure; plain `ws://` is only recommended for self-hosted testing inside a LAN. Primary and backup relays have the same trust level (both only forward frames), so the backup should likewise use wss and its deployment account should be kept secure.

## Updates & releases

- **For users**: "Check for updates" in the app's Settings downloads and installs the new APK from GitHub Releases when one is available.
- **For releases**: tag a version (e.g. `v1.7.1`), create the corresponding GitHub Release with the signed APK attached, and the app will detect the new version. The release APK must be signed with the same key as the installed version, or it cannot upgrade in place.

## Building

Manual build chain (no Gradle):

The signing password is not written into the script or the repo; pass it via the `KS_PASS` environment variable at build time (the signing keystore lives at `.keystore/standalone.jks`, excluded by .gitignore — never commit it; on first build, if the keystore doesn't exist, the script creates one with that password):

```bash
KS_PASS=<your signing password> bash build-apk.sh
# Specify version and output name:
KS_PASS=<your signing password> VER=1.9.2 VC=<increasing versionCode> OUT=TimeIR-Remote-v1.9.2.apk bash build-apk.sh
```

Toolchain paths default to a Termux environment and can be overridden with environment variables:

| Variable | Purpose | Default |
|---|---|---|
| `JAVA_HOME` | JDK 17 | `$HOME/jdk/.../java-17-openjdk` |
| `AJ` | `android.jar` | `$HOME/build/android.jar` |
| `D8` / `AS` | d8.jar / apksigner.jar | `$HOME/build/` |
| `AAPT_DIR` / `AAPT` | aapt and library directory | `$HOME/tmp/aaptx/...` |
| `GSON` / `LUAJ` | Third-party jars | `libs/gson-2.11.0.jar` / `libs/luaj-jme-3.0.1.jar` |
| `KS_PASS` | Signing password (required, via environment variable, never in the script) | none |
| `VER` / `VC` | Version name / version code | Defaults in the script; override via environment when releasing |
| `OUT` | Output APK file name | Generated from `VER` |

`build-apk.sh` runs: aapt packaging of manifest/resources/56 MB code database → javac compile → d8 (including Gson and LuaJ) → repack and align → apksigner signing.

**Bring your own signing keystore; it is not in the repo**: the script reads `.keystore/standalone.jks` by default (that directory is excluded in .gitignore). Generate your own keystore when building yourself and keep it safe. An APK built with a different signature cannot upgrade the official Release build in place; uninstall first.

## Technical details

### Reading the code database

Read level by level: `devices.json → device index → brand file → models/<modelId>.json`, without scanning unreferenced models. Code-database lists render at most 200 entries at a time (use search to narrow down beyond that).

### Fixed-code remotes

Base64 → AES-256-ECB/NoPadding (public key) → strip trailing 0x20 → GZIP → JSON `int[]` → `ConsumerIrManager.transmit(freq, pattern)`. `<key>_r` normal/inverted codes rotate automatically. When the current model can't send, the button is greyed out with the reason shown.

Remote UI (following mainstream remote layouts): two rows of buttons at the top (Power/Source/Menu, Home/123/Back); a large round D-pad in the center (↑↓←→ + OK); CH / VOL at the bottom; "⋯" expands more keys (sorted after Chinese/English name mapping), plus a round Mute button; "123" expands number keys 1–9 + 0 in three columns; unavailable keys are greyed out; every key press triggers 28 ms haptic feedback (`VIBRATE` + `VibratorManager/Vibrator`).

### State-based AC (KK type=2)

- Ports IR lab's `AcConfiguration / AcState / KkAcLuaEncoder` plus LuaJ 3.0.1 to generate complete state frames at runtime;
- Supports power, mode (Cool / Heat / Dry / Fan / Auto), temperature, fan speed, swing direction (sweep / steps), and extra functions (timer on/off, aux heat, sleep, clean, self-clean, display, turbo, eco, left/right swing);
- Extra functions are filtered by model capability; timer on/off offers 35 steps from 30 minutes to 24 hours (list selection, including "timer off");
- AC state is persisted per device (`StateStore`) and shown live on the panel;
- State-based AC only supports models with `deviceType=3 && source=kk && type=2`; other ACs use the fixed-code `key` table.

Encoding details (verified frame-by-frame against the official SDK):

- Fixed codes: `1001` power / `1004` mode / `1005` fan speed / `1011` temperature rule blocks (length prefix + byte index/value pairs; the temperature table is indexed by `temp - 16` and written bit by bit);
- `1004` mode block mapping: Cool→block 1, Heat→block 2, Dry→block 3, Fan→block 4, Auto→block 5;
- `1005` only applies to fan speeds 1/2/3; auto fan speed keeps the mode's base frame;
- Midea-style paired inverted frames are forcibly restored to inverted after rule application;
- The `1514/1516` special waveform for extra functions: 4350/4350 lead-in + 550/1600 bits + 550/5000, LSB bit order, 2 consecutive frames, used for aux heat, display, clean, self-clean, turbo, etc.

### Schedule execution chain

- Rules: time point / time window (start action → end action, crossing midnight); once (specific date) / daily / weekdays / weekends / custom days of week; effective date range; skip next run; enable/disable; edit time, action, repeat, and dates; delete; the list is sorted by next run time and shows "Next today/tomorrow/weekday HH:mm";
- Actions: for ACs, "power off / power on (keep current settings) / power on with mode · temperature · fan speed"; for fixed-code devices, pick a single key;
- Execution chain: `AlarmManager.setAlarmClock` single master alarm → `AlarmReceiver` (`goAsync` background thread + 15 s `PARTIAL_WAKE_LOCK`, collects rules due within ±120 s and re-arms the next one first) → directly calls `IrTxService.runAction()` to decode and `ConsumerIrManager.transmit`, with no dependency on starting an FGS from the lock screen;
- After reboot / time change / timezone change / package update, the `directBootAware` `BootReceiver` re-arms schedules; devices, state, schedules, and logs all live in device-protected storage;
- The manifest declares `USE_EXACT_ALARM` (auto-granted on Android 13+, verified working) and keeps `SCHEDULE_EXACT_ALARM`; Settings shows guidance cards and buttons when exact-alarm permission or the battery-optimization whitelist is missing, and prompts HyperOS users to enable auto-start and set power saving to "No restrictions".

### Importing enhanced-module JSON

`ImportActivity` reads a `seagull.ir.export` v1 file or clipboard JSON, matches built-in models by `matchId` (e.g. `kk_3_110_4754`) or by `modelId/brand/model suffix`, and creates the devices. AC schedules are converted by macro name (`关机` (off) / `开机` (on) / `开|mode|temp|wind`) into this app's state actions and imported. Schedules for fixed-code devices are not imported yet. Alarms are re-armed automatically after import.

### Schedule execution log

`RunLog` writes to device-protected `runlog.json`, keeping the most recent 200 entries in a ring: alarm triggers and action counts, each action's send result (device name + state / key name), failure reasons and exceptions, and re-arming on system events such as boot and time changes. View and clear it in Settings → "Schedule execution log".

## Project structure

```
app/src/main/java/com/cherwin/miremotecontrol/Standalone/
├── core/     RemoteCatalog / FixedIrDecoder / AcConfiguration / AcState / AcExtraFunction /
│             AcModeDefinition / KkAcLuaEncoder / RemoteDefinition / RemoteCommand / RemoteSummary /
│             DeviceDefinition / BrandDefinition / RemoteKeyLabels
├── data/     DeviceStore / StateStore / ScheduleStore / Rule / ActionSpec / ImportHelper / RunLog / CatalogLoader
├── sched/    Occurrences / AlarmScheduler / AlarmReceiver / BootReceiver / IrTxService
├── remote/   RemoteStore / RemoteCore (shared dual-channel handling) / RemoteServer (LAN HTTP) /
│             CloudExecutor (cloud WS long connection) / WsClient (hand-written RFC6455) /
│             RemoteClient (dual-channel transport) / RemoteService
└── ui/       MainActivity / AddDeviceActivity / MatchActivity / RemoteActivity / RemoteHubActivity /
              ScheduleActivity / ImportActivity / LogActivity / SettingsActivity / Miuix
app/src/main/assets/      Full code database (56 MB / 9,043 files)
server/                   Cloud relay (self-hosting: server/README.md, Worker: server/cloudflare/README.md)
```

## Not yet implemented / limitations

- **No JSON export** and **no share-code/QR-code matching** yet (both currently exist only in the enhanced module).
- The fixed-code panel has **no long-press repeat**; number keys expand via "123", and "more keys" expand/collapse.
- Importing module JSON only imports devices and AC schedules; fixed-code keys/macros/schedules are not imported.
- Schedule triggering has no duplicate/conflict warnings (only recorded in the execution log).

## Changelog

### v1.9.2
- **Remote latency optimization**: fixed roughly 5-second cloud command latency — previously the dual channel always tried LAN first and waited out a 4-second connect timeout before switching to cloud, and every cloud command used a short-lived connection (TLS+WS+auth). Now each executor's last successful channel is remembered for direct connection (persisted, survives reboot); when this phone and the executor are on different /24 subnets, LAN is skipped and cloud is used directly; the LAN connect timeout is down to 800 ms (read timeout unchanged, and a command already sent is still not resent on read timeout, to avoid firing twice). LAN re-probing only happens asynchronously when entering the remote list page / remote page, and returning to the same Wi-Fi switches back to LAN automatically. The controller now reuses a long-lived cloud connection: a singleton connection pool keyed by executor+relay, staying up after auth, with reqId multiplexing, heartbeat keepalive, automatic reconnect on the next request after a drop, connection pre-warming when entering the remote page, and no reconnects for repeated key presses — target under 1 second per cloud command. Connection URLs carry a `?executorId=` query parameter (compatible with the self-hosted relay.py; the Worker relay routes by it).
- **Worker relay**: added a Cloudflare Worker relay (deployment and notes in [server/cloudflare/README.md](server/cloudflare/README.md)), usable as the backup (or primary) relay, with the same frame protocol as the self-hosted relay.py.
- **Primary/backup relay switching**: advanced settings on the remote page now have primary/backup relay addresses (no default relay; both are filled in by the user with Worker/self-hosted addresses, and an old single-relay setting migrates automatically to the primary with the saved address kept), manual switching of the relay in use, and an automatic-failover toggle (on by default). The executor connects to both primary and backup (sharing pairing/command handling, with each connection status shown on the remote page); the controller connects to the currently selected one. When the current relay fails at connect/auth stage or the executor isn't on that relay, it automatically retries via the other relay and switches the selection; a command already sent is not resent via the other relay on timeout/disconnect.

### v1.9.0
- **Cloud remote control (phase 2)**: after enabling the remote service, the executor maintains a WS long connection through a wss relay (no default relay; fill in a self-hosted/Worker address in advanced settings on the remote page; self-hosting in `server/README.md`) with a hand-written RFC6455 client, exponential-backoff reconnect, and heartbeat keepalive. The remote page shows the cloud ID (`XXXX-XXXX-XX`, copyable) and cloud status. The controller gains "Add via cloud" (cloud ID + the same 6-digit pairing code, reconnecting for auth verification after pairing). Paired executors record their channel (LAN / cloud / dual; the LAN pairing response carries the cloud ID, automatically forming a dual channel). Transport prefers LAN HTTP and falls back to cloud WS automatically; list badges and the remote-page banner show the current channel, and online status combines LAN ping with cloud auth. Both channels share the pairing code, pairing table, token verification, and IR-sending layer; cloud commands are marked "Remote · Cloud" in the log. The relay only forwards; token verification happens on the executor.

### v1.8.0
- **LAN remote control (phase 1)**: new "Remote control" page in Settings. The executor toggle starts the remote service (foreground-service persistent notification with a stop action, NSD broadcast `_timeir._tcp`, HTTP service on port 8765, restored on boot), shows the local IP and 6-digit pairing code (refreshable), and paired controllers can be viewed/revoked. The controller auto-discovers via NSD or takes a manually entered IP, pairs with the pairing code (rate-limited on failure, random 32-byte token), probes paired executors' online status, and opens the device list for remote control — reusing the existing four remote-panel styles, with AC state synced from the executor, optimistic updates plus receipt correction, and a banner showing remote/connection status with retry on disconnect. The executor reuses the scheduled-sending path, and the execution log marks the "Remote" source. Schedules can be viewed read-only in sync. The permission-check page gains a "remote service keep-alive" item. Plain HTTP is for trusted LANs only; cloud phase 2 uses wss+signatures.

### v1.7.4
- **Unattended-use reminder**: an illustrated reminder card at the top of the schedule list (device — IR ripples — back of phone, drawn programmatically, colors following the five themes) reminding you to place the phone near the controlled device with nothing in between, back-side up, when running unattended. Dismissible with the top-right button, after which it no longer shows. A short version was added at the bottom of the create/edit schedule page, and a permanent short version at the bottom of the permission-check page.

### v1.7.3
- **Permission check**: the old permission-warning card in Settings became a pinned "Permission check" entry (status badge: All OK / N items to fix), with a new dedicated page that really checks each item — required: exact alarms, battery-optimization whitelist, IR blaster; recommended: notification permission, auto-start / unrestricted power saving (HyperOS prompt). Tapping an item that isn't enabled jumps straight to the corresponding system settings page (falling back step by step to app details), and the status refreshes on return. A banner at the top summarizes how many items need attention, and an unavailable IR blaster gets its own red warning. The whole page follows the five themes.

### v1.7.2
- **Theme and style merged**: the separate "remote page style" setting was removed; a single "Theme" choice of five (Follow system / Minimal Flat / Glassmorphism / Dark Gauge / Warm Orange), each deciding the whole app's colors plus the remote page style (AC and TV linked). Old theme/style preferences migrate automatically. Dark Gauge is always dark with cyan accents and no longer clashes with the dark theme.
- **Custom glass background**: glassmorphism can use a custom background gradient (6 presets + hue/lightness sliders, live preview; Heat mode no longer forces orange).
- **Settings redesign**: grouped cards + row icons, theme palette tap-to-pick, whole page follows the theme.
- **Bug fixes**: invisible dialog text in dark mode, the schedule sheet exposing the window title at the top, drawer title changed to "时控红外遥控" (TimeIR Remote); schedule card colors follow the theme.
- "POWER BY CHERWIN" added at the bottom of every page.

### v1.7.1
- **No home screen**: launches straight into the last remote page, with an empty-state guide to add a device when there are none; permission guidance moved to the top of Settings; home layout / launch-option settings removed.
- **Unified remote-page top bar + schedule card**: drawer on the left, device name in the center, settings gear on the right; a large orange "Schedules" card under the top bar shows the next run and opens scheduling.
- **Drawer redesign**: "Add device" moved to a big orange round button at the bottom center of the drawer; long-press a device to rename/delete.
- **Four TV styles**: linked with the AC style (setting renamed to "remote page style"): A Flat / B Glassmorphism / C Dark Gauge / D Large cards.
- **Brands A–Z**: brands grouped by pinyin initial with a right-side letter index, no logos; type/model selection pages unified to the same style.
- **Matching redesign**: step indicator, brand cards, a large round test button, and a big green "It reacted" button.

### v1.7.0
- **Renamed**: the app went from "万能遥控·独立版" (Universal Remote · Standalone) to "时控红外遥控 TimeIR Remote", repository CHERWING/TimeIR_Remote.
- **Device drawer**: a side drawer on the remote page for quickly switching added devices.
- **Four AC dial styles**: flat dial / glassmorphism / dark gauge / large-number card, switchable on the AC panel.
- **In-app updates**: check for updates in Settings and download/install the new APK from GitHub Releases.

### v1.6.5
- Fixed excessive spacing in the last row of the device-type grid (the scroll container filling height stretched the content); the home and settings pages likewise no longer stretch to fill.

### v1.6.4
- Home redesign: importing existing remotes and the schedule execution log moved into a dedicated Settings page (Appearance / Home layout / Launch / Data / About groups; the old settings dialog is gone); the home top-right became a gear button, device cards dropped the model ID and use long-press to rename/delete; new list/grid dual layouts, switchable in Settings.

### v1.6.3
- Unified Chinese key names: the two translation tables merged into the full RemoteKeyLabels table (about 170 common keys filled in by frequency across the whole code database, with case/underscore variants recognized uniformly), shared by the remote page, all schedule keys, and the matching page; "all keys / more keys" sorted by common usage order. Vendor-private keys not in the table keep their original English names.

### v1.6.2
- Schedule setup flow redone: quick presets on the list page (power off in 30 minutes / 1 hour, power on tomorrow at 7:00) create a schedule in one tap; creating/editing is now all on one page (action/time/repeat picked inline, time tappable to set any hour and minute, quick chips only fill in fast), with a live summary sentence at the bottom; tap a card to edit directly, with "duplicate" added and delete requiring confirmation. Old schedule data remains compatible.

### v1.6.1
- Launch opens the last-used remote page by default (can be turned off in home "Settings"); a newly added device becomes the remote opened on next launch; deleting the last-used device clears the record automatically.

### v1.6.0
- **Try-one-by-one matching flow**: adding a device now matches by trying codes one at a time — pick a device type/brand, then send candidate models' test codes one by one; when the device reacts, that model is confirmed, with no need to know the exact model and pair by model selection first.
- **Four themes**: "Appearance" at the top right of home offers Follow system / Light (A Minimal) / Dark (B) / Warm Orange (C), plus a large-text mode toggle (D, font ×1.18, taller buttons, high contrast) that layers over any appearance; changes take effect immediately and the status bar color follows the theme.
- **Home UI improvements**: device cards get colored type icon blocks (single characters such as "视" for TV, "冷" for AC), delete moved into the card's "⋯" menu with rename added; import and log became list rows with subtitles; footer simplified to one line.
- **Remote page UI improvements**: the fixed-code panel's top 6 keys became rounded-rectangle cards (glyph + text, Power in red), the D-pad OK is filled with the theme color, and CH/VOL became two side-by-side horizontal "−/label/+" cards; key mapping, number keys, more keys, mute, and AC panel logic are unchanged.
- **Log and import wording**: the schedule log translates system events into plain language (boot completed / system time changed / timezone changed / app updated), with green dots for success and red for failure; the import page became a three-step guide, with technical format names kept only as small print.

### v1.5.0
- Full built-in code database (13 types / 1,675 brands / 7,354 models), add devices by model-selection pairing, fixed-code remotes, state-based AC panel, scheduling (time point / time window / repeat / skip next), no-root permission guidance, enhanced-module JSON import, and the schedule execution log.

---

POWER BY CHERWIN
