#!/usr/bin/env bash
# Validates the app's generated server configurations with REAL server binaries
# on a Linux host (Debian/Ubuntu packages), then serves a PHP page through each
# web server and checks the response.
#
# This verifies the config templates and the FastCGI wiring. It does NOT verify
# Android-specific behaviour (W^X, SELinux, bionic binaries) — that requires a device.
#
# Requirements (Ubuntu 24.04): nginx-core apache2-bin lighttpd php8.3-fpm curl
# Usage: sudo scripts/validate_configs.sh        (root is needed to create a test user)
set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$REPO/build/config-validation"
PREFIX="$WORK/prefix"
USER_NAME=phpstest
PHP_FPM=$(command -v php-fpm8.3 || command -v php-fpm || true)
APACHE=$(command -v apache2 || echo /usr/sbin/apache2)

for b in nginx lighttpd "$APACHE" "$PHP_FPM" curl; do
  command -v "$b" >/dev/null || { echo "missing: $b"; exit 2; }
done

rm -rf "$WORK"; mkdir -p "$WORK"
(cd "$REPO" && ./gradlew -q :server-core:testDebugUnitTest --tests '*ConfigTemplatesTest*' \
   -Pphpserver.renderDir="$WORK" --rerun-tasks >/dev/null)

# Recreate the Termux prefix layout the templates expect, pointing at host files.
mkdir -p "$PREFIX/etc/nginx" "$PREFIX/etc/apache2" "$PREFIX/etc/lighttpd/conf.d" "$PREFIX/libexec" "$PREFIX/etc/tls"
ln -s /etc/nginx/mime.types "$PREFIX/etc/nginx/mime.types"
ln -s /etc/nginx/fastcgi_params "$PREFIX/etc/nginx/fastcgi_params"
ln -s /usr/lib/apache2/modules "$PREFIX/libexec/apache2"
ln -s /etc/mime.types "$PREFIX/etc/apache2/mime.types" 2>/dev/null || cp /etc/nginx/mime.types "$PREFIX/etc/apache2/mime.types"
ln -s /etc/ssl/certs/ca-certificates.crt "$PREFIX/etc/tls/cert.pem"
printf 'mimetype.assign = ( ".html" => "text/html", ".css" => "text/css", ".js" => "text/javascript" )\n' \
  > "$PREFIX/etc/lighttpd/conf.d/mime.conf"
grep -rl '@PREFIX@' "$WORK/conf" | xargs sed -i "s#@PREFIX@#$PREFIX#g"

mkdir -p "$WORK"/{logs,run,tmp/sessions,htdocs}
for d in client_body proxy fastcgi uwsgi scgi; do mkdir -p "$WORK/tmp/nginx/$d"; done
cat > "$WORK/htdocs/index.php" <<'PHP'
<?php echo "phpserver-ok:" . PHP_VERSION . ":" . ini_get('memory_limit') . ":" . (ini_get('open_basedir') ? 'basedir' : 'nobasedir');
PHP
echo '<h1>static</h1>' > "$WORK/htdocs/static.html"
echo 'SECRET=1' > "$WORK/htdocs/.env"

id "$USER_NAME" >/dev/null 2>&1 || useradd -r -M -s /usr/sbin/nologin "$USER_NAME"
chown -R "$USER_NAME" "$WORK"
chmod o+x "$REPO" "$REPO/build"
as_user() { runuser -u "$USER_NAME" -- env PHP_INI_SCAN_DIR="$WORK/conf/php/conf.d" "$@"; }

pass=0; fail=0
check() { if "${@:2}" >"$WORK/out.txt" 2>&1; then echo "PASS  $1"; pass=$((pass+1)); else echo "FAIL  $1"; sed 's/^/      /' "$WORK/out.txt"; fail=$((fail+1)); fi; }

C="$WORK/conf"
echo "== syntax checks (real binaries)"
check "nginx -t"        as_user nginx -t -p "$PREFIX/" -e "$WORK/logs/nginx-error.log" -c "$C/nginx/nginx.conf"
check "apache -t"       as_user "$APACHE" -t -d "$PREFIX" -f "$C/apache/httpd.conf"
check "lighttpd -tt"    as_user lighttpd -tt -f "$C/lighttpd/lighttpd.conf" -m /usr/lib/lighttpd
check "php-fpm -t"      as_user "$PHP_FPM" -t -y "$C/php/php-fpm.conf" -c "$C/php/php.ini"
# PHP must see the app's paths, not compiled-in defaults (regression: opcache lock file).
# Debian ships opcache as a loadable extension; PHP 8.5 (on the device) has it built in.
php_paths() {
  local ext; ext=$(php -n -r 'echo ini_get("extension_dir");')
  runuser -u "$USER_NAME" -- env PHP_INI_SCAN_DIR="$C/php/conf.d" php -c "$C/php/php.ini" \
    -d "zend_extension=$ext/opcache.so" \
    -r 'echo ini_get("opcache.lockfile_path"), "|", ini_get("session.save_path"), "|", sys_get_temp_dir();' \
    | grep -qx "$WORK/tmp|$WORK/tmp/sessions|$WORK/tmp"
}
check "php effective paths" php_paths

echo "== live requests"
pids=()
# runuser does not forward signals, so stop everything the test user owns.
cleanup() { pkill -u "$USER_NAME" 2>/dev/null || true; sleep 1; pkill -9 -u "$USER_NAME" 2>/dev/null || true; }
trap cleanup EXIT
as_user "$PHP_FPM" -F -y "$C/php/php-fpm.conf" -c "$C/php/php.ini" & pids+=($!)
as_user nginx -p "$PREFIX/" -e "$WORK/logs/nginx-error.log" -c "$C/nginx/nginx.conf" & pids+=($!)
as_user "$APACHE" -DFOREGROUND -d "$PREFIX" -f "$C/apache/httpd.conf" & pids+=($!)
as_user lighttpd -D -f "$C/lighttpd/lighttpd.conf" -m /usr/lib/lighttpd & pids+=($!)
sleep 2

for spec in nginx:18080 apache:18081 lighttpd:18082; do
  name=${spec%%:*}; port=${spec##*:}
  check "$name PHP via FastCGI"  bash -c "curl -fsS http://127.0.0.1:$port/ | grep -q '^phpserver-ok:.*:256M:basedir$'"
  check "$name static file"      bash -c "curl -fsS http://127.0.0.1:$port/static.html | grep -q static"
  check "$name blocks .env"      bash -c "code=\$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:$port/.env); [ \"\$code\" = 403 ] || [ \"\$code\" = 404 ]"
done

for spec in nginx:nginx-error.log apache:apache-error.log lighttpd:lighttpd-error.log php-fpm:php-fpm.log; do
  f="$WORK/logs/${spec##*:}"; [ -s "$f" ] && { echo "-- ${spec%%:*} log tail"; tail -5 "$f" | sed 's/^/      /'; }
done
echo "== $pass passed, $fail failed (logs: $WORK/logs)"
[ "$fail" -eq 0 ]
