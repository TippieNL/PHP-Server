#!/usr/bin/env python3
"""
Fetches Android-native server runtimes (PHP, nginx, Apache, lighttpd, MariaDB)
from the Termux package repository and converts them into a layout that an
Android app targeting API 29+ can execute.

Why this exists
---------------
Since Android 10, apps targeting API >= 29 may not exec() files stored in their
writable data directory (W^X). Files shipped inside the APK as native libraries
(jniLibs/<abi>/lib*.so) are extracted by the package manager into the read-only,
executable `nativeLibraryDir`, and *those* may be executed.

So every ELF file (executables, shared libraries, loadable modules) is packaged as
`jniLibs/<abi>/libpx_<mangled-path>.so`. Non-ELF data (SQL bootstrap files, mime
types, CA bundle, ...) goes into a zip asset. A manifest maps every packaged file
back to its original prefix-relative path; at runtime the app recreates the
original tree under filesDir/runtime/usr using symlinks into nativeLibraryDir.
Binaries are NOT modified (no patchelf); the dynamic linker finds libraries via
LD_LIBRARY_PATH pointing at the symlink tree.

Untrusted input handling: .deb archives are verified against the SHA-256 in the
signed-repo index, and are parsed fully in memory. Nothing from an archive is ever
written to a path derived from archive contents.

Usage:
    python3 -I scripts/fetch_runtimes.py --arch aarch64
    python3 -I scripts/fetch_runtimes.py --arch x86_64 --components php,nginx
"""
from __future__ import annotations

import argparse
import fnmatch
import hashlib
import io
import json
import posixpath
import re
import shutil
import struct
import sys
import tarfile
import urllib.request
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

REPO = "https://packages.termux.dev/apt/termux-main"
TERMUX_PREFIX = "data/data/com.termux/files/usr/"
ABI_FOR_ARCH = {"aarch64": "arm64-v8a", "x86_64": "x86_64", "arm": "armeabi-v7a"}

# Libraries provided by Android itself (bionic + NDK stable APIs).
SYSTEM_LIBS = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
    "libz.so", "libEGL.so", "libGLESv2.so", "libOpenSLES.so", "libmediandk.so",
}

# Prefix-relative paths. Globs allowed. `executables` maps a logical id -> path.
COMPONENTS: dict[str, dict] = {
    "base": {
        "packages": ["openssl", "ca-certificates"],
        "executables": {},
        "modules": [],
        "data": ["etc/tls/cert.pem", "etc/tls/openssl.cnf"],
    },
    "php": {
        # php-gd: the GD image extension (gd.so) built from the same PHP source/version.
        "packages": ["php", "php-fpm", "php-gd"],
        "executables": {"php": "bin/php", "php-fpm": "bin/php-fpm"},
        # Loadable PHP extensions (enabled per extension in the app's PHP settings).
        "modules": ["lib/php/*.so"],
        "data": [],
    },
    "nginx": {
        "packages": ["nginx"],
        "executables": {"nginx": "bin/nginx"},
        "modules": [],
        "data": ["etc/nginx/mime.types", "etc/nginx/fastcgi_params", "etc/nginx/fastcgi.conf"],
    },
    "lighttpd": {
        "packages": ["lighttpd"],
        "executables": {"lighttpd": "bin/lighttpd"},
        "modules": ["lib/lighttpd/*.so"],
        "data": ["etc/lighttpd/conf.d/mime.conf"],
    },
    "apache": {
        "packages": ["apache2"],
        "executables": {"httpd": "bin/httpd"},
        "modules": ["libexec/apache2/*.so"],
        "data": ["etc/apache2/mime.types", "etc/apache2/magic"],
    },
    "mariadb": {
        "packages": ["mariadb"],
        "executables": {
            "mariadbd": "bin/mariadbd",
            "mariadb": "bin/mariadb",
            "mariadb-dump": "bin/mariadb-dump",
            "mariadb-admin": "bin/mariadb-admin",
        },
        "modules": [],
        "data": [
            "share/mariadb/*.sql",
            "share/mariadb/english/*",
            "share/mariadb/charsets/*",
        ],
    },
}

# Searched in order when resolving DT_NEEDED; also exported as LD_LIBRARY_PATH at runtime.
LIB_DIRS = ["lib", "lib/aarch64-linux-android", "lib/x86_64-linux-android", "lib/arm-linux-androideabi",
            "libexec/apache2", "lib/lighttpd"]


# --------------------------------------------------------------------------- #
# Package index
# --------------------------------------------------------------------------- #
@dataclass
class Pkg:
    name: str
    version: str
    filename: str
    sha256: str
    depends: list[str] = field(default_factory=list)


def http_get(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "php-server-runtime-fetch/1"})
    with urllib.request.urlopen(req, timeout=300) as r:
        return r.read()


def parse_index(text: str) -> dict[str, Pkg]:
    pkgs: dict[str, Pkg] = {}
    for stanza in text.split("\n\n"):
        fields: dict[str, str] = {}
        for line in stanza.splitlines():
            if ":" in line and not line.startswith(" "):
                k, v = line.split(":", 1)
                fields[k.strip()] = v.strip()
        if "Package" not in fields or "Filename" not in fields:
            continue
        deps = []
        for d in fields.get("Depends", "").split(","):
            d = d.strip()
            if not d:
                continue
            first = d.split("|")[0].strip()  # take first alternative
            deps.append(re.sub(r"\s*\(.*\)", "", first).strip())
        pkgs[fields["Package"]] = Pkg(
            fields["Package"], fields.get("Version", "?"), fields["Filename"],
            fields.get("SHA256", ""), deps,
        )
    return pkgs


def resolve(index: dict[str, Pkg], roots: list[str]) -> list[Pkg]:
    seen: dict[str, Pkg] = {}
    stack = list(roots)
    while stack:
        n = stack.pop()
        if n in seen:
            continue
        if n not in index:
            raise SystemExit(f"package not found in index: {n}")
        seen[n] = index[n]
        stack.extend(index[n].depends)
    return sorted(seen.values(), key=lambda p: p.name)


# --------------------------------------------------------------------------- #
# .deb parsing (in memory)
# --------------------------------------------------------------------------- #
@dataclass
class Entry:
    kind: str  # "file" | "link"
    data: bytes = b""
    target: str = ""
    mode: int = 0o644
    package: str = ""


def read_ar(blob: bytes) -> dict[str, bytes]:
    if not blob.startswith(b"!<arch>\n"):
        raise ValueError("not an ar archive")
    out, pos = {}, 8
    while pos + 60 <= len(blob):
        hdr = blob[pos:pos + 60]
        name = hdr[0:16].decode().strip().rstrip("/")
        size = int(hdr[48:58].decode().strip())
        pos += 60
        out[name] = blob[pos:pos + size]
        pos += size + (size % 2)
    return out


def read_deb(blob: bytes, package: str) -> dict[str, Entry]:
    members = read_ar(blob)
    data_name = next((n for n in members if n.startswith("data.tar")), None)
    if data_name is None:
        raise ValueError(f"{package}: no data.tar member")
    mode = {"data.tar.xz": "r:xz", "data.tar.gz": "r:gz", "data.tar": "r:"}.get(data_name)
    if mode is None:
        raise ValueError(f"{package}: unsupported compression {data_name}")
    files: dict[str, Entry] = {}
    with tarfile.open(fileobj=io.BytesIO(members[data_name]), mode=mode) as tf:
        for m in tf:
            name = posixpath.normpath(m.name.lstrip("./"))
            if not name.startswith(TERMUX_PREFIX):
                continue
            rel = name[len(TERMUX_PREFIX):]
            if rel.startswith("..") or rel.startswith("/"):
                continue
            if m.issym():
                files[rel] = Entry("link", target=m.linkname, package=package)
            elif m.isfile():
                f = tf.extractfile(m)
                files[rel] = Entry("file", data=f.read() if f else b"", mode=m.mode, package=package)
    return files


# --------------------------------------------------------------------------- #
# Virtual filesystem + ELF helpers
# --------------------------------------------------------------------------- #
class VFS:
    def __init__(self) -> None:
        self.entries: dict[str, Entry] = {}

    def add(self, files: dict[str, Entry]) -> None:
        self.entries.update(files)

    def resolve(self, rel: str, depth: int = 0) -> str | None:
        """Follow symlinks; returns the prefix-relative path of a regular file."""
        if depth > 20:
            return None
        e = self.entries.get(rel)
        if e is None:
            return None
        if e.kind == "file":
            return rel
        t = e.target
        if t.startswith("/"):
            t = t.lstrip("/")
            if not t.startswith(TERMUX_PREFIX):
                return None
            t = t[len(TERMUX_PREFIX):]
        else:
            t = posixpath.normpath(posixpath.join(posixpath.dirname(rel), t))
        return self.resolve(t, depth + 1)

    def glob(self, pattern: str) -> list[str]:
        return sorted(p for p in self.entries if fnmatch.fnmatchcase(p, pattern))


def is_elf(data: bytes) -> bool:
    return data[:4] == b"\x7fELF"


def elf_needed(data: bytes) -> list[str]:
    """Minimal ELF parser: returns DT_NEEDED entries (32/64-bit, little-endian)."""
    if not is_elf(data):
        return []
    is64 = data[4] == 2
    if data[5] != 1:
        raise ValueError("big-endian ELF not supported")
    if is64:
        e_phoff, = struct.unpack_from("<Q", data, 0x20)
        e_phentsize, e_phnum = struct.unpack_from("<HH", data, 0x36)
    else:
        e_phoff, = struct.unpack_from("<I", data, 0x1C)
        e_phentsize, e_phnum = struct.unpack_from("<HH", data, 0x2A)
    loads, dyn = [], None
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if is64:
            p_type, _flags, p_offset, p_vaddr, _pa, p_filesz = struct.unpack_from("<IIQQQQ", data, off)
        else:
            p_type, p_offset, p_vaddr, _pa, p_filesz = struct.unpack_from("<IIIII", data, off)
        if p_type == 1:
            loads.append((p_vaddr, p_offset, p_filesz))
        elif p_type == 2:
            dyn = (p_offset, p_filesz)
    if dyn is None:
        return []

    def v2o(vaddr: int) -> int:
        for va, off, sz in loads:
            if va <= vaddr < va + sz:
                return vaddr - va + off
        raise ValueError("vaddr not mapped")

    needed_offs, strtab = [], None
    entsize = 16 if is64 else 8
    fmt = "<qQ" if is64 else "<iI"
    for i in range(dyn[1] // entsize):
        tag, val = struct.unpack_from(fmt, data, dyn[0] + i * entsize)
        if tag == 0:
            break
        if tag == 1:
            needed_offs.append(val)
        elif tag == 5:
            strtab = v2o(val)
    if strtab is None:
        return []
    out = []
    for o in needed_offs:
        end = data.index(b"\0", strtab + o)
        out.append(data[strtab + o:end].decode())
    return out


SAFE = re.compile(r"[^A-Za-z0-9._+-]")


def mangle(rel: str) -> str:
    """bin/php -> libpx_bin__php.so ; lib/libssl.so.3 -> libpx_lib__libssl.so.3.so"""
    return "libpx_" + SAFE.sub("_", rel.replace("/", "__")) + ".so"


# --------------------------------------------------------------------------- #
# Main
# --------------------------------------------------------------------------- #
def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--arch", default="aarch64", choices=sorted(ABI_FOR_ARCH))
    ap.add_argument("--components", default="php,nginx,lighttpd,apache,mariadb",
                    help="comma separated subset of: " + ",".join(c for c in COMPONENTS if c != "base"))
    ap.add_argument("--out", default="runtime-dist", help="output root (jniLibs/ and assets/ are created)")
    ap.add_argument("--cache", default=".runtime-cache", help="download cache directory")
    args = ap.parse_args()

    comps = ["base"] + [c.strip() for c in args.components.split(",") if c.strip()]
    for c in comps:
        if c not in COMPONENTS:
            raise SystemExit(f"unknown component {c}")

    cache = Path(args.cache) / args.arch
    cache.mkdir(parents=True, exist_ok=True)
    out = Path(args.out)
    abi = ABI_FOR_ARCH[args.arch]
    jni_dir = out / "jniLibs" / abi
    asset_dir = out / "assets" / "runtime"
    # Only ever wipe our own output dirs.
    for d in (jni_dir, asset_dir):
        if d.exists():
            shutil.rmtree(d)
        d.mkdir(parents=True)

    print(f"[index] {args.arch}")
    index = parse_index(http_get(f"{REPO}/dists/stable/main/binary-{args.arch}/Packages").decode())
    roots = sorted({p for c in comps for p in COMPONENTS[c]["packages"]})
    pkgs = resolve(index, roots)
    print(f"[resolve] {len(pkgs)} packages: {' '.join(p.name for p in pkgs)}")

    vfs = VFS()
    licenses: dict[str, bytes] = {}
    for p in pkgs:
        local = cache / Path(p.filename).name.replace(":", "_")
        if not local.exists():
            print(f"[download] {p.name} {p.version}")
            local.write_bytes(http_get(f"{REPO}/{p.filename}"))
        blob = local.read_bytes()
        digest = hashlib.sha256(blob).hexdigest()
        if p.sha256 and digest != p.sha256:
            local.unlink()
            raise SystemExit(f"sha256 mismatch for {p.name}: {digest} != {p.sha256}")
        files = read_deb(blob, p.name)
        for rel, e in files.items():
            if rel.startswith(f"share/doc/{p.name}/") and e.kind == "file" and \
                    re.search(r"(copyright|LICENSE|COPYING)", rel, re.I):
                licenses[p.name] = licenses.get(p.name, b"") + e.data
        vfs.add(files)

    lib_index: dict[str, str] = {}
    for d in LIB_DIRS:
        for rel in vfs.entries:
            if posixpath.dirname(rel) == d:
                lib_index.setdefault(posixpath.basename(rel), rel)

    # ELF closure ------------------------------------------------------------
    roots_elf: list[str] = []
    executables: dict[str, dict] = {}
    component_info: dict[str, dict] = {}
    for c in comps:
        spec = COMPONENTS[c]
        comp_exec = {}
        for exe_id, rel in spec["executables"].items():
            real = vfs.resolve(rel)
            if real is None:
                raise SystemExit(f"{c}: executable {rel} missing")
            comp_exec[exe_id] = rel
            executables[exe_id] = {"path": rel, "lib": mangle(real)}
            roots_elf.append(real)
        modules = []
        for pat in spec["modules"]:
            for rel in vfs.glob(pat):
                real = vfs.resolve(rel)
                if real and is_elf(vfs.entries[real].data):
                    modules.append(rel)
                    roots_elf.append(real)
        component_info[c] = {
            "packages": [p.name for p in pkgs if p.name in spec["packages"]],
            "executables": comp_exec,
            "modules": modules,
        }

    included: set[str] = set()
    links: dict[str, str] = {}  # prefix-relative path -> mangled lib name
    missing: set[str] = set()
    queue = list(roots_elf)
    while queue:
        real = queue.pop()
        if real in included:
            continue
        included.add(real)
        for need in elf_needed(vfs.entries[real].data):
            src = lib_index.get(need)
            if src is None:
                if need not in SYSTEM_LIBS:
                    missing.add(f"{need} (needed by {real})")
                continue
            target = vfs.resolve(src)
            if target is None:
                missing.add(f"{need} (dangling link {src})")
                continue
            links[src] = mangle(target)
            queue.append(target)
    if missing:
        raise SystemExit("unresolved libraries:\n  " + "\n  ".join(sorted(missing)))

    total = 0
    for real in sorted(included):
        data = vfs.entries[real].data
        (jni_dir / mangle(real)).write_bytes(data)
        total += len(data)
        links.setdefault(real, mangle(real))
    # Module paths as referenced by configs (may be symlinks inside the package)
    for c in component_info.values():
        for rel in c["modules"]:
            links[rel] = mangle(vfs.resolve(rel))
    print(f"[elf] {len(included)} files, {total / 1e6:.1f} MB uncompressed")

    # Data files ---------------------------------------------------------------
    data_files: list[str] = []
    zbuf = io.BytesIO()
    with zipfile.ZipFile(zbuf, "w", zipfile.ZIP_DEFLATED) as z:
        for c in comps:
            for pat in COMPONENTS[c]["data"]:
                matched = vfs.glob(pat)
                if not matched:
                    print(f"[warn] {c}: no data matches {pat}")
                for rel in matched:
                    real = vfs.resolve(rel)
                    if real is None or is_elf(vfs.entries[real].data):
                        continue
                    z.writestr("usr/" + rel, vfs.entries[real].data)
                    data_files.append(rel)
        for name, text in sorted(licenses.items()):
            z.writestr(f"licenses/{name}.txt", text)
    (asset_dir / "runtime-data.zip").write_bytes(zbuf.getvalue())

    manifest = {
        "format": 1,
        "arch": args.arch,
        "abi": abi,
        "source": REPO,
        "packages": [{"name": p.name, "version": p.version} for p in pkgs],
        "components": {k: v for k, v in component_info.items() if k != "base"},
        "executables": executables,
        "libraryPaths": [d for d in LIB_DIRS if any(posixpath.dirname(k) == d for k in links)],
        "links": dict(sorted(links.items())),
        "dataFiles": sorted(data_files),
        "licenses": sorted(licenses),
        "contentHash": hashlib.sha256(
            json.dumps(sorted(links.items())).encode() + zbuf.getvalue()).hexdigest()[:16],
    }
    (asset_dir / "manifest.json").write_text(json.dumps(manifest, indent=1))
    print(f"[done] {jni_dir} ({len(included)} libs) + {asset_dir} "
          f"({len(data_files)} data files, {len(licenses)} licenses)")


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(130)
