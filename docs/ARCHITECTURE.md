# Architecture

This document records the feasibility analysis and the architectural decisions
behind PHP Server. Read it before changing anything in `server-core`.

## 1. Feasibility: what can actually run on Android

| Component | Source | Verdict | Notes |
|---|---|---|---|
| PHP 8.5 (CLI + FPM) | Termux `php`, `php-fpm` | ✅ Feasible | Bionic/PIE build. mysqli, pdo_mysql, mbstring, intl, openssl, curl, zip, sqlite3 are compiled in. `gd` is bundled as a loadable extension (`php-gd`, same version) and switched per extension in the app; its libgd links AVIF/HEIF codecs (≈ +12 MB APK). `sodium` exists as a Termux package but is not bundled. |
| Nginx 1.31 | Termux `nginx` | ✅ Feasible | `-p`, `-c`, `-e` override all compiled-in paths. |
| Apache 2.4 | Termux `apache2` | ✅ Feasible | Modules are shared objects that link against each other (`libexec/apache2` is on `LD_LIBRARY_PATH`). Uses `mpm_worker`. |
| Lighttpd 1.4 | Termux `lighttpd` | ✅ Feasible | fastcgi/rewrite/access are built in; others are loadable modules. |
| MariaDB 13 | Termux `mariadb` | ✅ Feasible, heavy | `mariadbd` is 27 MB. `mariadb-install-db` is a shell script, so its procedure is reimplemented in Kotlin (`--bootstrap` + SQL). |
| FTP | — | ⏳ Planned | Plan: Apache FtpServer (pure Java, in-process). Avoids another native binary and supports FTPS. |
| Desktop Linux (glibc) binaries | — | ❌ Not usable | Android uses bionic libc, a different dynamic linker, and SELinux. |

Termux packages are used because they are maintained, current, and built
with the NDK against bionic. That makes them the only realistic source of
ARM64 Android builds for this whole stack.

## 2. The runtime strategy (the important part)

### Android 10+ forbids executing downloaded files (W^X)

Apps with `targetSdk >= 29` cannot `execve()` files in their own data
directory. Two obvious approaches therefore don't work:

* **Download binaries at runtime and execute them.** Blocked by SELinux on targetSdk ≥ 29.
* **Target SDK 28.** This is what Termux does. Google Play rejects new apps that target old SDKs, and it gives up modern platform behaviour.

### Solution: ship executables as "native libraries"

`scripts/fetch_runtimes.py` runs at build time and does the following:

1. Downloads the Termux `.deb` packages and their dependency closure, verifying each against the SHA-256 in the repository index.
2. Walks the ELF `DT_NEEDED` graph from the executables and modules. Only libraries that are actually needed are kept (180 files, 164 MB uncompressed, about 50 MB compressed in the APK).
3. Stores every ELF file as `jniLibs/<abi>/libpx_<mangled path>.so`. The file is not modified.
4. Zips the non-ELF data (SQL bootstrap files, mime types, CA bundle, licences) into `assets/runtime/runtime-data.zip`.
5. Writes `assets/runtime/manifest.json`, which maps each packaged file name back to its original path.

On install, Android extracts the `lib*.so` files into the read-only
`nativeLibraryDir`, from which apps may execute files. `useLegacyPackaging = true`
sets `extractNativeLibs="true"`.

At first launch (and after every app update, because `nativeLibraryDir`
changes), `RuntimeInstaller` rebuilds the Termux prefix tree under
`filesDir/runtime/usr`. It creates **symlinks** into `nativeLibraryDir` and
extracts the data zip. The SELinux check applies to the symlink target, so
`dlopen()` of `lib/libssl.so.3` and Apache's `LoadModule` work. Executables are
`exec()`ed directly from their real path in `nativeLibraryDir`.

### Hardcoded Termux prefix

The binaries have `/data/data/com.termux/files/usr` compiled in. Each place
that matters is redirected:

| What | How |
|---|---|
| Shared libraries | `LD_LIBRARY_PATH` points at the symlink tree. `DT_RUNPATH` points at the non-existent Termux path and is skipped by the linker. |
| Config files | `-c`/`-p`/`-e` (nginx), `-d`/`-f` (httpd), `-f`/`-m` (lighttpd), `-y`/`-c` (php-fpm), `--defaults-file`/`--basedir`/... (mariadbd) |
| PHP internals | `extension_dir`, `sys_temp_dir`, `session.save_path`, `mysqli.default_socket` in php.ini |
| TLS | `SSL_CERT_FILE`, `CURL_CA_BUNDLE`, `OPENSSL_CONF`, `openssl.cafile` |
| Temp files | `TMPDIR` plus per-server temp paths |

**Known residue:** PHP's `exec()`, `shell_exec()` and `proc_open()` use the
compiled-in `/data/data/com.termux/files/usr/bin/sh`, so they fail. DNS goes
through Termux's `libresolv_wrapper`, which looks for a `resolv.conf` under the
Termux prefix. Both are fixed for good by rebuilding the packages with this
app's prefix (roadmap, Phase 8).

## 3. Module structure

```
:server-core  (Android library, no UI)
├── AppPaths                 every on-disk location
├── runtime/                 RuntimeManifest, RuntimeInstaller, RuntimeEnvironment
├── process/                 ProcessRunner, ManagedProcess, ProcFs
├── server/
│   ├── ServerComponent      start/stop/restart/testConfiguration/configFiles/restoreDefault
│   ├── ProcessServerComponent   shared lifecycle + supervision
│   ├── WebServerComponents  Nginx, Apache, Lighttpd
│   ├── PhpFpmComponent      + PhpCli
│   ├── MariaDbComponent     + MariaDbClient
│   └── ServerManager        ordering, dependencies, port conflicts, aggregate status
├── config/                  ServerSettings (DataStore), ConfigTemplates, ConfigFileManager
├── logs/                    AppLog, LogFiles, LogRepository
├── system/                  DeviceStatsProvider, NetworkInfoProvider
├── net/                     PortProbe (TCP, unix socket, HTTP)
├── security/                SecretStore (Keystore), SecurityChecklist
└── diagnostics/             end-to-end checks

:app  (Compose UI + Android glue)
├── service/                 ServerService (foreground), ServerController, SessionTracker, BootReceiver
└── ui/                      MVVM screens; ViewModels talk only to server-core APIs
```

**Rule:** the UI never touches processes or configuration files. Every
operation goes through `ServerManager` / `ServerComponent`, through
`ServerController` for starts, or through `ConfigFileManager`.

**DI:** a hand-written container (`ServerCore`, `AppContainer`). The graph is
small, and avoiding Hilt/KSP keeps the build simple.

## 4. Server lifecycle

```
start()
  ├─ kill stale instance (pid file + /proc cmdline check, left by a dead app process)
  ├─ port free?                     → "Port 8080 is already in use" + suggestion
  ├─ write configs (main: once; managed include: every start, backed up if changed)
  ├─ native config test (nginx -t, httpd -t, lighttpd -tt, php-fpm -t)
  ├─ spawn (stdout/stderr → log file, no pump threads)
  ├─ readiness probe (TCP connect / unix socket connect), with timeout
  │     └─ failure → ServerError(title, message, suggestion, log tail)
  └─ Running(pid, since) — only reported after the probe succeeds

process exits unexpectedly
  ├─ status Failed(error, restarting) + event → alert notification
  └─ auto-restart: max 3 within 5 min, back-off 2 s / 5 s / 15 s

stop(): SIGTERM → wait (8 s, MariaDB 30 s) → SIGKILL, then kill leftover workers
```

### Background operation

* `ServerService` is a foreground service of type `specialUse`. Starts are routed
  through it, so a server process never exists without a foreground service
  keeping the app process alive.
* It returns `START_STICKY`. `SessionTracker` persists which services were
  running. After a process kill the service restores them; if it can't, the
  dashboard says the servers were stopped and when.
* The service stops itself when nothing runs and no start/stop operation is
  pending.
* An optional Wi-Fi lock is on by default for LAN responsiveness. The partial
  wake lock is opt-in.
* **Android 12+ "phantom process" limit:** Android may kill an app's child
  processes when there are many of them (32 across all apps). The configs keep
  the process count low: nginx 1 worker, PHP-FPM `ondemand` with at most 4
  children, Apache worker MPM with 2 processes, threaded MariaDB. On Android
  12L+ the limit can be disabled with
  `adb shell settings put global settings_enable_monitor_phantom_procs false`.

## 5. Configuration model

Each server has two kinds of configuration file:

* **Main config** (`nginx.conf`, `httpd.conf`, `php.ini`, `my.cnf`, ...): created
  once and owned by the user. It can be edited in the in-app editor, is backed
  up before every write, and "Restore defaults" regenerates it.
* **Managed include** (`managed/default-site.conf`, `conf.d/99-phpserver.ini`):
  regenerated from the app settings (port, bind address, document root, PHP
  limits) before each start. It is shown read-only in the editor and is marked
  as generated.

`ConfigFileManager` writes atomically (temp file + rename) and keeps the last
20 backups per file.

## 6. Security model

* **Single UID.** All servers and all PHP code run as the app's Linux user.
  Anything PHP can reach, it can read. Mitigations:
  `open_basedir` = document root + temp, on by default. Credentials are never
  stored in plain config files. MariaDB client credentials go through a 0600
  option file that exists only for the duration of one command, and never on
  the command line.
* **MariaDB:** listens on 127.0.0.1 by default. root gets a random 24-character
  password generated at bootstrap and stored AES-GCM encrypted with an Android
  Keystore key. No anonymous accounts and no test database.
* **Web:** hidden files (`.ht*`, `.git`, `.env`) are denied and directory listing
  is off. LAN access is a visible, documented toggle.
* **Input validation:** ports (1024–65535), PHP size values, timezones, and
  document roots. Document roots are rejected if they contain path traversal,
  system directories, or characters that could break out of quoted config
  strings.
* **Archive handling:** the runtime zip is extracted with traversal checks
  (`RuntimeInstaller.safeChild`). The build script parses `.deb` files in memory
  and never writes paths taken from the archive.
* **Logs** pass through a redaction filter for `password=`-style values.
* **Network honesty:** diagnostics separate localhost, LAN interface, and
  internet. Internet reachability is never claimed. The public IP lookup is
  opt-in because it contacts a third party.

## 7. Storage

* Runtime, configs, logs, sockets, temp files and the MariaDB data directory
  always live in internal storage. MariaDB needs proper locking and unix
  sockets, which shared storage does not provide.
* The document root is either private (`filesDir/htdocs`, no permission needed)
  or shared (`/storage/emulated/0/htdocs`). The shared location needs
  `MANAGE_EXTERNAL_STORAGE` on Android 11+: native servers open files by path,
  and the Storage Access Framework only hands out `content://` URIs that a
  native process cannot use. Note that Google Play restricts this permission.
