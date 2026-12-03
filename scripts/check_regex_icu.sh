#!/usr/bin/env bash
# Compiles and runs every regex literal of the app with ICU — the engine behind
# Android's java.util.regex — because the JVM engine used by unit tests accepts
# patterns Android rejects (a bare '}' crashed every code editor in 0.3.1).
# Requirements: gcc, libicu-dev (Ubuntu).
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$REPO/build/icu-check"; mkdir -p "$OUT"
(cd "$REPO" && ./gradlew -q :app:testDebugUnitTest --tests '*RegexPortabilityTest*' --rerun-tasks)
gcc -O1 -o "$OUT/icu_regex_check" "$REPO/scripts/icu/icu_regex_check.c" $(pkg-config --cflags --libs icu-i18n icu-uc)
{ cat "$REPO/app/src/test/resources/php-ini-0.1.0.ini"
  printf '%s\n' 'listen 0.0.0.0:8080;' 'try_files $uri $uri/ /index.php?$args;' '<Directory "/x">' \
    'LogFormat "%{Referer}i" combined' 'SELECT * FROM t WHERE id = 1;' 'ERROR 1064 (42000) at line 1: x' 'password=secret'
} > "$OUT/input.txt"
"$OUT/icu_regex_check" "$REPO/app/build/regex-patterns.txt" "$OUT/input.txt"
