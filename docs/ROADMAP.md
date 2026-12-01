# Roadmap

Status legend: ✅ done · 🟡 implemented, not yet verified on a device · ⏳ not started

"Verified" means it ran on Android hardware. This repository has been
compile-, unit- and host-tested only (see README › Verification).

## Phase 1: Architecture, navigation, UI, dashboard ✅
- Two modules: `server-core` (no UI) and `app` (Compose, Material 3)
- Adaptive navigation (bottom bar on phones, rail on tablets) via `NavigationSuiteScaffold`
- Light/dark/system theme, optional dynamic colour, splash screen
- Dashboard: overall and per-service status with traffic-light colours, uptime,
  versions, quick actions, server URL (copy/share/open), RAM and storage, server
  CPU/RAM, network info, localhost/LAN/internet accessibility, opt-in public IP,
  battery-optimisation warning, "stopped unexpectedly" banner

## Phase 2: Runtime, processes, foreground service, configuration 🟡
- Build-time runtime packaging from Termux (`scripts/fetch_runtimes.py`)
- `RuntimeInstaller` (symlink prefix, data extraction, re-run after app updates)
- Process supervision: readiness probes, stale-instance cleanup, crash detection, auto-restart with back-off
- `ServerService` (specialUse FGS): status notification with Stop/Restart, alerts, Wi-Fi/wake locks, START_STICKY recovery
- Boot start and start-on-launch options
- Config editor: highlighting, line numbers, find/replace, undo/redo, validation, backups, restore defaults

## Phase 3: PHP + web server integration 🟡
- Nginx / Apache / Lighttpd with PHP-FPM over a unix socket; default-web-server selection and port-conflict detection
- PHP settings (memory, upload, post, execution time, timezone, display_errors, open_basedir)
- PHP runtime info (version, extensions) and end-to-end diagnostics
- ⏳ Multiple websites / virtual hosts (Websites section + setup wizard) — needs Room for site definitions
- 🟡 phpMyAdmin installer: pinned 5.2.3 + SHA-256, app-private install, alias mount on all web servers, isolated PHP-FPM pool, configurable path, diagnostics + security checklist entries (host-validated incl. login; device-verified ⏳)

## Phase 4: MariaDB management 🟡 / ⏳
- 🟡 Server lifecycle, in-app bootstrap, random root password (Keystore), LAN toggle, client wrapper
- 🟡 Database list/create/drop, tables, users and grants, import/export, backups/restore (`DatabaseService` on the bundled `mariadb`/`mariadb-dump` clients; host-validated end to end)
- 🟡 SQL editor: per-statement results and affected rows, NULL-safe grid, destructive-statement confirmation, history with secrets redacted
- ⏳ Scheduled database backups (Phase 6 scheduler)

## Phase 5: File manager & code editor ⏳
- Browse/create/rename/copy/move/delete restricted to the document root, ZIP, upload/download (SAF for import/export)
- Reuse `CodeEditor` for PHP/HTML/CSS/JS (add lexers)

## Phase 6: FTP, scheduler, logs 🟡 / ⏳
- ✅ Central log viewer: live tail, source and severity filters, search, copy, share, clear, rotation
- ⏳ FTP: Apache FtpServer in-process (users, home dirs, permissions, port 2121, FTPS, plaintext warning)
- ⏳ Scheduler: in-service minute ticker while the FGS runs; WorkManager (≥ 15 min) otherwise; PHP scripts, HTTP calls, DB backups

## Phase 7: Network tools, security, backups 🟡 / ⏳
- ✅ Diagnostics: process, port, localhost HTTP, LAN HTTP, PHP CLI, PHP via web server, DB ping, PHP→DB
- ✅ Security checklist (reads real configs)
- ⏳ HTTPS (self-signed certificate generation + per-server TLS config)
- ⏳ Full backup/restore of configs, sites and databases

## Phase 8: Hardening ⏳
- **On-device test matrix** (Android 8, 10, 12, 14, 15, 16 on arm64), including phantom-process behaviour
- Rebuild the runtimes from termux-packages with this app's prefix
  (`TERMUX_APP_PACKAGE=nl.tippie.phpserver`). That removes the residual hardcoded
  paths (`exec()` shell, resolv.conf) and allows dropping unused packages
- Optional runtime flavours (e.g. without Apache/Lighttpd) to reduce APK size
- Instrumented tests for the service and process lifecycle
- Translations
