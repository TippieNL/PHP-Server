# PHP Server for Android

A native Android app (Kotlin, Jetpack Compose, Material 3) that turns a phone
or tablet into a local web development server. It runs **real** Nginx, Apache
or Lighttpd, PHP-FPM 8.5 and MariaDB processes. Inspired by KSWEB, with a
modern UI and a modular architecture.

> **Status: Phases 1–2 and the core of Phase 3.** Everything here compiles,
> passes unit tests, and the generated server configurations have been validated
> with real Nginx/Apache/Lighttpd/PHP-FPM/MariaDB binaries on Linux. **It has not
> yet been run on an Android device.** See [Verification](#verification) and
> [docs/ROADMAP.md](docs/ROADMAP.md).

## What works today

| Area | Implemented |
|---|---|
| Servers | Start/stop/restart Nginx, Apache, Lighttpd, PHP-FPM, MariaDB; readiness probes; crash detection and auto-restart; port-conflict detection; default web server; per-server ports; LAN toggle |
| Background | Foreground service with live status notification (Stop all / Restart), crash alerts, recovery after process kill, boot start, Wi-Fi/wake locks, battery-optimisation guidance |
| PHP | php.ini quick settings, open_basedir sandbox, version/extension info, FastCGI via unix socket; loadable extensions with on/off switches (GD bundled: JPEG, PNG, GIF, WebP, AVIF, FreeType) |
| MariaDB | First-start initialisation, random root password in the Android Keystore, local-only by default |
| Databases | Overview (version, uptime, connections), create/drop databases (typed confirmation), tables, users (create, password, grant/revoke per database, delete; root and system accounts protected), backups (create, restore, save to device, delete), export/import .sql/.sql.gz via the system file picker |
| SQL editor | Syntax highlighting, run all or selection, per-statement results with affected rows, NULL vs 'NULL', result grid (tap a cell for the full value), confirmation before DROP/DELETE/UPDATE/ALTER/…, history with passwords redacted |
| phpMyAdmin | One-tap installer: downloads 5.2.3, verifies the pinned SHA-256, installs in app storage, serves it at a configurable path (default `/phpmyadmin`) through its own isolated PHP-FPM pool |
| Configuration | Editor with syntax highlighting, line numbers, find/replace, undo/redo, native config test, automatic backups, restore default |
| Logs | Live tail, per-server sources, severity filter, search, copy, share, clear, rotation |
| Dashboard | Overall/per-service status, uptime, URL copy/share/open, RAM/storage, server CPU/RAM, network and accessibility, opt-in public IP |
| Tools | End-to-end diagnostics (localhost vs LAN vs internet), security checklist |
| Setup | 6-step first-run wizard (permissions, storage, runtime, configuration) |

Not implemented yet: multiple websites/virtual hosts, file manager, FTP,
scheduler, HTTPS.
These sections are left out of the UI rather than shown as dead buttons.

## How it runs server binaries on Android

Android 10+ does not let apps execute files they downloaded. The server binaries
(Android/bionic builds from [Termux](https://termux.dev)) are therefore packaged
inside the APK as native libraries (`lib*.so`). Android extracts them into the
app's executable `nativeLibraryDir`. A symlink tree recreates the expected
directory layout. Details: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Build

Requirements: JDK 17+ (21 tested), Android SDK platform 36, Python 3.10+, internet access.

```bash
# 1. Fetch and package the server runtimes (≈ 75 MB download, cached in .runtime-cache/)
python3 -I scripts/fetch_runtimes.py --arch aarch64
#    subset:   --components php,nginx,mariadb
#    emulator: --arch x86_64

# 2. Build
./gradlew :app:assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk  (~74 MB with all runtimes)
```

`runtime-dist/` and `.runtime-cache/` are generated and git-ignored. Without
step 1 the app still builds and runs, but reports "No server runtimes in this
build".

To build for an x86_64 emulator, run step 1 with `--arch x86_64` instead. One
APK carries one architecture: the last run of the script wins.

## Install

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On first launch the wizard asks for notification permission, battery
optimisation exemption, and (optionally) "All files access" for a document root
at `/storage/emulated/0/htdocs`. Then press **Start servers**. The dashboard
shows the address to open from another device, e.g. `http://192.168.1.20:8080`.

Recommended on Android 12L and newer, for long-running servers:

```bash
adb shell settings put global settings_enable_monitor_phantom_procs false
```

## Test

```bash
./gradlew :server-core:testDebugUnitTest :app:testDebugUnitTest   # 89 JVM tests (incl. Robolectric)
scripts/check_regex_icu.sh         # every regex compiled with ICU, Android's regex engine
./gradlew :app:lintDebug                                           # 0 errors
sudo scripts/validate_configs.sh   # real nginx/apache/lighttpd/php-fpm/MariaDB on Ubuntu 24.04
```

| Suite | What it exercises |
|---|---|
| Unit tests | Config templates, validators, manifest parsing, path-traversal protection, SQL splitter/quoting/redaction, `mariadb --xml` parser, log helpers, config backups, phpMyAdmin packaging, syntax highlighter |
| `ProcessLifecycleTest` (Robolectric + real processes) | Start/readiness, worker cleanup on stop, invalid config, exit during startup, start timeout, port in use, two web servers on one port, crash → auto-restart → give up, auto-restart off, SIGTERM→SIGKILL escalation, stale instance from a crashed session, restart, side-effect-free config test |
| `RuntimeInstallerTest` | Installs the real runtime bundle: every symlink, data file and licence; up-to-date check; rebuild after an app update (new nativeLibraryDir); missing native libs |
| `LogFollowTest` | Live tail with partial lines, truncation ("Clear") and redaction |
| `AppUiTest` / `ScreensUiTest` (Compose on Robolectric) | Setup wizard end to end, every screen through the real navigation, config editor (edit, dirty guard, save + backup + validation, read-only managed files), SQL editor and database screens without a running server |
| `ServiceTest` | Foreground service stops itself when nothing can start, sticky-restart recovery, no alert spam, boot receiver honours the setting |
| `RegexPortabilityTest` + `check_regex_icu.sh` | Every regex literal checked for constructs Android's ICU engine rejects, then compiled and run with real ICU (the JVM engine is more lenient) |
| `validate_configs.sh` | Generated configs on real servers, PHP via FastCGI, phpMyAdmin install + login on all three web servers, the database layer against a live MariaDB |

### Verification

| Check | Result |
|---|---|
| Runtime packaging: 47 Termux packages → 180 ELF files, dependency closure complete | ✅ |
| APK contains all binaries byte-identical, `extractNativeLibs=true`, specialUse FGS | ✅ |
| JVM + Robolectric tests (unit, process lifecycle with real processes, runtime install, UI, service) | ✅ 90/90 (live-DB test runs in the validation script) |
| Generated configs with real Nginx 1.24, Apache 2.4.58, Lighttpd 1.4.74, PHP-FPM 8.3, MariaDB 10.11, incl. phpMyAdmin install + real login on all three web servers, and the database layer (SQL editor, users, backup/restore, import) against a live MariaDB | ✅ 48/48 |
| MariaDB bootstrap SQL + root password scheme (MariaDB 10.11 on Linux) | ✅ |
| Android lint | ✅ 0 errors |
| **On an Android device** (exec from nativeLibraryDir, symlinked libs, SELinux, FGS) | ⚠️ not yet tested: no device or emulator was available in the build environment |

### Manual device test checklist
1. Fresh install → wizard → runtime step shows versions (verifies extraction and the manifest).
2. Start servers → dashboard shows all three services green, notification visible.
3. Open `http://127.0.0.1:8080` on the device → "It works!" page with the PHP version.
4. Open the LAN URL from a laptop on the same Wi-Fi.
5. Tools › Diagnostics → all checks PASS (internet is always SKIPPED).
6. Kill the app from recents and with `adb shell am kill` → the server keeps running / the banner reports the stop.
7. Edit `nginx.conf` with a typo → save → the test reports the error; restore the backup.

## Licences

App code: no licence file has been chosen yet (add one before publishing). Bundled runtimes are unmodified binaries from
the Termux package repository. They remain under their upstream licences (PHP
License, BSD-2 (nginx), Apache-2.0, BSD-3 (lighttpd), GPL-2.0 (MariaDB),
OpenSSL/Apache-2.0, and others). Licence texts ship inside the APK and are shown
in **Settings › About & licences**. Distributing the GPL components requires
offering their source, which is available from termux/termux-packages and the
upstream projects.
