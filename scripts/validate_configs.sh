#!/usr/bin/env bash
# Validates the app's generated server configurations with REAL server binaries
# on a Linux host (Debian/Ubuntu packages):
#   - each server's own config checker,
#   - PHP through FastCGI, static files, hidden-file blocking on Nginx/Apache/Lighttpd,
#   - phpMyAdmin downloaded + installed by the app's own code (pinned SHA-256),
#     served via the alias mount and its isolated PHP-FPM pool, with a real login
#     against MariaDB initialised the way the app does it.
#
# It does NOT verify Android-specific behaviour (W^X, SELinux, bionic binaries).
#
# Requirements (Ubuntu 24.04): nginx-core apache2-bin lighttpd php8.3-fpm php8.3-cli
#   php8.3-mysql php8.3-mbstring php8.3-xml php8.3-gd mariadb-server-core mariadb-client curl
# Usage: sudo scripts/validate_configs.sh        (root is needed to create a test user)
set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$REPO/build/config-validation"
PREFIX="$WORK/prefix"
CACHE="$REPO/build/validation-cache"
USER_NAME=phpstest
DB_PW=ValidatePw$(date +%s)
PHP_FPM=$(command -v php-fpm8.3 || command -v php-fpm || true)
APACHE=$(command -v apache2 || echo /usr/sbin/apache2)

for b in nginx lighttpd "$APACHE" "$PHP_FPM" php curl mariadbd mariadb mariadb-dump; do
  command -v "$b" >/dev/null || { echo "missing: $b"; exit 2; }
done

rm -rf "$WORK"; mkdir -p "$WORK" "$CACHE"
# 1) Real download through the app's code (verifies the pinned checksum), cached between runs.
(cd "$REPO" && ./gradlew -q :server-core:testDebugUnitTest --tests '*PhpMyAdminTest.realDownload*' \
   -Pphpserver.pmaDownloadTo="$CACHE/phpmyadmin.zip" --rerun-tasks >/dev/null)
# 2) Render all configs and install phpMyAdmin through the app's code.
(cd "$REPO" && ./gradlew -q :server-core:testDebugUnitTest --tests '*ConfigTemplatesTest*' \
   -Pphpserver.renderDir="$WORK" -Pphpserver.pmaZip="$CACHE/phpmyadmin.zip" --rerun-tasks >/dev/null)

# Recreate the Termux prefix layout the templates expect, pointing at host files.
EXT_DIR=$(php -n -r 'echo ini_get("extension_dir");')
mkdir -p "$PREFIX/etc/nginx" "$PREFIX/etc/apache2" "$PREFIX/etc/lighttpd/conf.d" "$PREFIX/libexec" "$PREFIX/etc/tls" "$PREFIX/lib"
ln -s /etc/nginx/mime.types "$PREFIX/etc/nginx/mime.types"
ln -s /etc/nginx/fastcgi_params "$PREFIX/etc/nginx/fastcgi_params"
ln -s /usr/lib/apache2/modules "$PREFIX/libexec/apache2"
ln -s "$EXT_DIR" "$PREFIX/lib/php"
ln -s /etc/mime.types "$PREFIX/etc/apache2/mime.types" 2>/dev/null || cp /etc/nginx/mime.types "$PREFIX/etc/apache2/mime.types"
ln -s /etc/ssl/certs/ca-certificates.crt "$PREFIX/etc/tls/cert.pem"
printf 'mimetype.assign = ( ".html" => "text/html", ".css" => "text/css", ".js" => "text/javascript", ".svg" => "image/svg+xml", ".png" => "image/png" )\n' \
  > "$PREFIX/etc/lighttpd/conf.d/mime.conf"
grep -rl '@PREFIX@' "$WORK/conf" | xargs sed -i "s#@PREFIX@#$PREFIX#g"
# Debian builds extensions as modules (Termux PHP has them compiled in): load the host's set
# before the app's own ini files, which sort later and therefore still take precedence.
# gd is skipped on purpose: the app's managed ini (extension=gd) must be what loads it.
for f in /etc/php/8.3/fpm/conf.d/*.ini; do
  case "$f" in *-gd.ini) continue ;; esac
  cp "$f" "$WORK/conf/php/conf.d/00-host-$(basename "$f")"
done

mkdir -p "$WORK"/{logs,run,tmp/sessions,htdocs,data}
for d in client_body proxy fastcgi uwsgi scgi; do mkdir -p "$WORK/tmp/nginx/$d"; done
cat > "$WORK/htdocs/index.php" <<'PHP'
<?php echo "phpserver-ok:" . PHP_VERSION . ":" . ini_get('memory_limit') . ":" . (ini_get('open_basedir') ? 'basedir' : 'nobasedir');
PHP
echo '<h1>static</h1>' > "$WORK/htdocs/static.html"
cat > "$WORK/htdocs/gd.php" <<'PHP'
<?php
$im = imagecreatetruecolor(8, 8);
imagefilledrectangle($im, 0, 0, 7, 7, imagecolorallocate($im, 0, 128, 255));
header('Content-Type: image/png');
imagepng($im);
PHP
echo 'SECRET=1' > "$WORK/htdocs/.env"
# Test-only probe inside phpMyAdmin: shows which pool and restrictions handle it.
PMA="$WORK/apps/phpmyadmin"
echo '<?php echo ini_get("open_basedir"), "|", ini_get("display_errors"), "|", error_reporting();' > "$PMA/__probe.php"

id "$USER_NAME" >/dev/null 2>&1 || useradd -r -M -s /usr/sbin/nologin "$USER_NAME"
chown -R "$USER_NAME" "$WORK"
chmod o+x "$REPO" "$REPO/build"
as_user() { runuser -u "$USER_NAME" -- env PHP_INI_SCAN_DIR="$WORK/conf/php/conf.d" "$@"; }

pass=0; fail=0
check() { if "${@:2}" >"$WORK/out.txt" 2>&1; then echo "PASS  $1"; pass=$((pass+1)); else echo "FAIL  $1"; sed 's/^/      /' "$WORK/out.txt" | head -20; fail=$((fail+1)); fi; }
status_is() { local code; code=$(curl -s -o /dev/null -w '%{http_code}' "$1"); [[ " ${*:2} " == *" $code "* ]] || { echo "HTTP $code for $1"; return 1; }; }

C="$WORK/conf"
echo "== syntax checks (real binaries)"
check "nginx -t"        as_user nginx -t -p "$PREFIX/" -e "$WORK/logs/nginx-error.log" -c "$C/nginx/nginx.conf"
check "apache -t"       as_user "$APACHE" -t -d "$PREFIX" -f "$C/apache/httpd.conf"
check "lighttpd -tt"    as_user lighttpd -tt -f "$C/lighttpd/lighttpd.conf" -m /usr/lib/lighttpd
check "php-fpm -t"      as_user "$PHP_FPM" -t -y "$C/php/php-fpm.conf" -c "$C/php/php.ini"
# PHP must see the app's paths, not compiled-in defaults (regression: opcache lock file).
php_paths() {
  as_user php -c "$C/php/php.ini" \
    -r 'echo ini_get("opcache.lockfile_path"), "|", ini_get("session.save_path"), "|", sys_get_temp_dir(), "\n";' \
    | grep -qx "$WORK/tmp|$WORK/tmp/sessions|$WORK/tmp"
}
check "php effective paths" php_paths
php_gd_loaded() { as_user php -c "$C/php/php.ini" -m | grep -qx gd; }
check "GD loaded via managed ini (CLI)" php_gd_loaded

echo "== MariaDB (initialised like the app does)"
cleanup() { pkill -u "$USER_NAME" 2>/dev/null || true; sleep 1; pkill -9 -u "$USER_NAME" 2>/dev/null || true; }
trap cleanup EXIT
S=/usr/share/mysql
{ printf 'create database if not exists mysql;\nuse mysql;\nSET @auth_root_socket=NULL;\n'
  for f in mysql_system_tables.sql mysql_performance_tables.sql mysql_system_tables_data.sql fill_help_tables.sql maria_add_gis_sp_bootstrap.sql mysql_sys_schema.sql; do cat "$S/$f"; echo; done
  printf "\nDELETE FROM mysql.global_priv WHERE User='';\nDELETE FROM mysql.global_priv WHERE User='root' AND Host NOT IN ('localhost', '127.0.0.1', '::1');\nUPDATE mysql.global_priv SET Priv=JSON_SET(Priv, '\$.plugin', 'mysql_native_password', '\$.authentication_string', PASSWORD('%s')) WHERE User='root';\n" "$DB_PW"
} > "$WORK/tmp/bootstrap.sql"
DBARGS=(--defaults-file="$C/mariadb/my.cnf" --basedir=/usr --datadir="$WORK/data" --tmpdir="$WORK/tmp")
check "mariadb bootstrap" bash -c "runuser -u $USER_NAME -- mariadbd ${DBARGS[*]} --bootstrap --log-warnings=0 --enforce-storage-engine= --skip-networking < $WORK/tmp/bootstrap.sql"
runuser -u "$USER_NAME" -- mariadbd "${DBARGS[@]}" --port=13306 --bind-address=127.0.0.1 \
  --socket="$WORK/run/mysqld.sock" --pid-file="$WORK/run/mariadb.pid" --log-error="$WORK/logs/mariadb.log" &

echo "== live requests"
as_user "$PHP_FPM" -F -y "$C/php/php-fpm.conf" -c "$C/php/php.ini" &
as_user nginx -p "$PREFIX/" -e "$WORK/logs/nginx-error.log" -c "$C/nginx/nginx.conf" &
as_user "$APACHE" -DFOREGROUND -d "$PREFIX" -f "$C/apache/httpd.conf" &
as_user lighttpd -D -f "$C/lighttpd/lighttpd.conf" -m /usr/lib/lighttpd &
for _ in $(seq 1 40); do [ -S "$WORK/run/mysqld.sock" ] && [ -S "$WORK/run/php-fpm-pma.sock" ] && break; sleep 0.5; done
check "phpMyAdmin pool socket" test -S "$WORK/run/php-fpm-pma.sock"

pma_login() {  # $1 = port: full cookie login through the phpMyAdmin UI
  local base="http://127.0.0.1:$1/phpmyadmin" jar="$WORK/tmp/jar-$1" page token sess
  rm -f "$jar"
  page=$(curl -fsS -c "$jar" -b "$jar" "$base/")
  token=$(grep -o 'name="token" value="[^"]*"' <<<"$page" | head -1 | sed 's/.*value="//;s/"$//')
  sess=$(grep -o 'name="set_session" value="[^"]*"' <<<"$page" | head -1 | sed 's/.*value="//;s/"$//')
  [ -n "$token" ] || { echo "no login token on the page"; return 1; }
  curl -fsS -L -c "$jar" -b "$jar" "$base/index.php?route=/" \
    --data-urlencode "pma_username=root" --data-urlencode "pma_password=$DB_PW" \
    --data-urlencode "server=1" --data-urlencode "route=/" --data-urlencode "token=$token" \
    --data-urlencode "set_session=$sess" > "$WORK/tmp/after-login-$1.html"
  grep -q 'route=/logout' "$WORK/tmp/after-login-$1.html" || { echo "not logged in"; grep -o 'class="alert[^"]*"[^<]*<[^<]*' "$WORK/tmp/after-login-$1.html" | head -3; return 1; }
  # Capture first: `curl | grep -q` fails under pipefail when grep exits early.
  curl -fsS -c "$jar" -b "$jar" "$base/index.php?route=/server/databases" > "$WORK/tmp/dbs-$1.html"
  grep -q 'information_schema' "$WORK/tmp/dbs-$1.html" || { echo "database list not shown"; return 1; }
}

for spec in nginx:18080 apache:18081 lighttpd:18082; do
  name=${spec%%:*}; port=${spec##*:}; u="http://127.0.0.1:$port"
  check "$name PHP via FastCGI"           bash -c "curl -fsS $u/ | grep -q '^phpserver-ok:.*:256M:basedir$'"
  check "$name static file"               bash -c "curl -fsS $u/static.html | grep -q static"
  check "$name GD renders a PNG"          bash -c "curl -fsS $u/gd.php -o $WORK/tmp/gd-$name.png && head -c4 $WORK/tmp/gd-$name.png | od -An -tx1 | grep -q '89 50 4e 47'"
  check "$name blocks .env"               status_is "$u/.env" 403 404
  check "$name /phpmyadmin redirects"     status_is "$u/phpmyadmin" 301
  check "$name phpMyAdmin login page"     bash -c "curl -fsS $u/phpmyadmin/ | grep -q 'pma_username'"
  check "$name phpMyAdmin static assets"  status_is "$u/phpmyadmin/favicon.ico" 200
  check "$name blocks pma libraries/"     status_is "$u/phpmyadmin/libraries/classes/Config.php" 403 404
  check "$name blocks pma vendor/"        status_is "$u/phpmyadmin/vendor/autoload.php" 403 404
  check "$name setup/ removed+blocked"    status_is "$u/phpmyadmin/setup/" 403 404
  check "$name no alias traversal"        status_is "$u/phpmyadmin../phpmyadmin/config.inc.php" 400 403 404
  check "$name pma runs in its own pool"  bash -c "curl -fsS $u/phpmyadmin/__probe.php | grep -qx '$PMA:$WORK/tmp|0|8191'"
  check "$name phpMyAdmin login (root)"   pma_login "$port"
done

echo "== database management (DatabaseService against the real MariaDB)"
db_e2e() {
  (cd "$REPO" && ./gradlew -q :server-core:testDebugUnitTest --tests '*DatabaseServiceHostTest*' \
     -Pphpserver.mariadbSocket="$WORK/run/mysqld.sock" -Pphpserver.mariadbPassword="$DB_PW" --rerun-tasks) || return 1
  # A skipped test must not count as a pass.
  grep -q 'skipped="0" failures="0" errors="0"' "$REPO"/server-core/build/test-results/testDebugUnitTest/*DatabaseServiceHostTest.xml
}
check "databases, SQL editor, users, backup/restore, import" db_e2e

for spec in nginx:nginx-error.log apache:apache-error.log lighttpd:lighttpd-error.log php-fpm:php-fpm.log php:php-error.log; do
  f="$WORK/logs/${spec##*:}"; [ -s "$f" ] && { echo "-- ${spec%%:*} log tail"; tail -4 "$f" | sed 's/^/      /'; }
done
echo "== $pass passed, $fail failed (logs: $WORK/logs)"
[ "$fail" -eq 0 ]
