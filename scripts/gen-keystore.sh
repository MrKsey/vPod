#!/usr/bin/env bash
# gen-keystore.sh — ОДНОКРАТНАЯ генерация release-keystore vPod (Приложение З.9).
# Повторная генерация запрещена: при существующем файле скрипт завершается с exit 1.
# Пароль: VPOD_KEYSTORE_PASSWORD (если не задан — генерируется случайный).
# Результат: PKCS12, alias vpod, RSA 4096, SHA256withRSA, validity 10000,
# dname "CN=vPod, OU=Mobile, O=vPod, C=RU", storepass = keypass.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KEYSTORE="${VPOD_KEYSTORE_PATH:-$ROOT/keys/vpod-release.p12}"
ALIAS="${VPOD_KEY_ALIAS:-vpod}"
DNAME="CN=vPod, OU=Mobile, O=vPod, C=RU"
VALIDITY=10000

fail() {
  echo "gen-keystore: $*" >&2
  exit 1
}

if [ -e "$KEYSTORE" ]; then
  echo "gen-keystore: keystore уже существует: $KEYSTORE" >&2
  echo "gen-keystore: повторная генерация запрещена (З.9). Используйте резервную копию." >&2
  exit 1
fi

JH="${JAVA_HOME:-}"
if [ -n "$JH" ] && command -v cygpath >/dev/null 2>&1; then
  JH="$(cygpath -u "$JH")"
fi
if [ -n "$JH" ] && [ -x "$JH/bin/keytool.exe" ]; then
  KEYTOOL="$JH/bin/keytool.exe"
elif [ -n "$JH" ] && [ -x "$JH/bin/keytool" ]; then
  KEYTOOL="$JH/bin/keytool"
elif command -v keytool >/dev/null 2>&1; then
  KEYTOOL="$(command -v keytool)"
else
  fail "keytool не найден (нужен JDK 17: JAVA_HOME или PATH)"
fi

PASS="${VPOD_KEYSTORE_PASSWORD:-}"
if [ -z "$PASS" ]; then
  if command -v openssl >/dev/null 2>&1; then
    PASS="$(openssl rand -base64 24 | tr -d '\r\n' | tr '+/' '-_')"
  else
    PASS="$(head -c 24 /dev/urandom | base64 | tr -d '\r\n' | tr '+/' '-_')"
  fi
fi
[ -n "$PASS" ] || fail "не удалось получить пароль"

mkdir -p "$(dirname "$KEYSTORE")"
chmod 700 "$(dirname "$KEYSTORE")" 2>/dev/null || true

GEN_OUT="$("$KEYTOOL" -genkeypair \
  -alias "$ALIAS" \
  -keyalg RSA \
  -keysize 4096 \
  -sigalg SHA256withRSA \
  -validity "$VALIDITY" \
  -dname "$DNAME" \
  -keystore "$KEYSTORE" \
  -storetype PKCS12 \
  -storepass "$PASS" \
  -keypass "$PASS" 2>&1)" || {
  printf '%s\n' "$GEN_OUT" | sed 's/[^[:print:]\t]/ /g' >&2
  fail "keytool -genkeypair завершился ошибкой"
}

chmod 600 "$KEYSTORE" 2>/dev/null || true

INFO="$("$KEYTOOL" -list -v -keystore "$KEYSTORE" -storepass "$PASS" -alias "$ALIAS" 2>/dev/null || true)"
SHA256="$(printf '%s\n' "$INFO" | grep -i 'SHA256:' | head -n 1 | sed 's/.*SHA256:[[:space:]]*//' | tr -d '\r' | tr -d ':' | tr 'A-F' 'a-f')"
VALID="$(printf '%s\n' "$INFO" | grep -i 'Valid from' | head -n 1 | sed 's/^[[:space:]]*//' | tr -d '\r')"
[ -n "$SHA256" ] || fail "не удалось получить SHA-256 отпечаток сертификата"

echo "gen-keystore: keystore создан (ОДНОКРАТНО, повторная генерация запрещена)"
echo "Keystore: $KEYSTORE"
echo "Alias: $ALIAS"
echo "Password: $PASS"
echo "SHA256: $SHA256"
echo "Valid: $VALID"
echo "Проверка: keytool -list -v -keystore \"$KEYSTORE\" -storepass <пароль> -alias $ALIAS"
