#!/usr/bin/env bash
# build-release.sh — сборка подписанного release APK vPod и проверка подписи (З.6, З.9).
#
# Использование: scripts/build-release.sh [--init-key] [--out-dir DIR]
#   --init-key  разрешает ОДНОКРАТНУЮ генерацию keystore, если файла нет
#               (нужен VPOD_KEYSTORE_PASSWORD; повторно ключ не создаётся — З.9)
#   --out-dir   каталог выдачи APK; по умолчанию не копирует
#
# Эталон отпечатка: VPOD_CERT_SHA256 или vpod.cert.sha256 из ~/.gradle/gradle.properties.
# Если отпечаток собранного APK не совпадает с эталоном — сборка не выдаётся (exit 1).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ANDROID_DIR="$ROOT/android"
KEYSTORE="${VPOD_KEYSTORE_PATH:-$ROOT/keys/vpod-release.p12}"
INIT_KEY=0
OUT_DIR="${VPOD_OUT_DIR:-}"

while [ $# -gt 0 ]; do
  case "$1" in
    --init-key) INIT_KEY=1 ;;
    --out-dir)
      shift
      OUT_DIR="${1:-}"
      ;;
    *)
      echo "build-release: неизвестный аргумент: $1" >&2
      exit 2
      ;;
  esac
  shift
done

fail() {
  echo "build-release: $*" >&2
  exit 1
}

# --- JDK ---
JH="${JAVA_HOME:-}"
if [ -n "$JH" ] && command -v cygpath >/dev/null 2>&1; then
  JH_U="$(cygpath -u "$JH")"
  JH_W="$(cygpath -m "$JH")"
  if [ -x "$JH_U/bin/java.exe" ] || [ -x "$JH_U/bin/java" ]; then
    export JAVA_HOME="$JH_W"
    export PATH="$JH_U/bin:$PATH"
  fi
fi
command -v java >/dev/null 2>&1 || fail "java не найден (нужен JDK 17: JAVA_HOME или PATH)"
[ -n "${ANDROID_HOME:-}" ] || fail "ANDROID_HOME не задан"
ANDROID_HOME_U="$ANDROID_HOME"
if command -v cygpath >/dev/null 2>&1; then
  ANDROID_HOME_U="$(cygpath -u "$ANDROID_HOME")"
fi
[ -d "$ANDROID_HOME_U" ] || fail "каталог ANDROID_HOME не найден: $ANDROID_HOME"
if command -v cygpath >/dev/null 2>&1; then
  export ANDROID_HOME="$(cygpath -m "$ANDROID_HOME")"
fi

# --- keystore ---
if [ ! -f "$KEYSTORE" ]; then
  if [ "$INIT_KEY" = "1" ]; then
    [ -n "${VPOD_KEYSTORE_PASSWORD:-}" ] || fail "для --init-key задайте VPOD_KEYSTORE_PASSWORD"
    VPOD_KEYSTORE_PATH="$KEYSTORE" bash "$ROOT/scripts/gen-keystore.sh"
    echo "build-release: пропишите vpod.keystore, vpod.keystore.password, vpod.key.alias, vpod.key.password в ~/.gradle/gradle.properties"
  else
    fail "keystore не найден: $KEYSTORE. Запустите с --init-key (однократно) или восстановите резервную копию."
  fi
fi

# --- Сборка ---
cd "$ANDROID_DIR"
./gradlew :app:testDebugUnitTest :app:assembleRelease --console=plain

APKS="$(ls "$ANDROID_DIR"/app/build/outputs/apk/release/vpod-*.apk 2>/dev/null || true)"
[ -n "$APKS" ] || fail "APK не найден в app/build/outputs/apk/release/"

# --- Эталонный отпечаток ---
PROPS="$HOME/.gradle/gradle.properties"
prop() {
  if [ -f "$PROPS" ]; then
    grep -E "^$1=" "$PROPS" | tail -n 1 | cut -d= -f2- | tr -d '\r' || true
  fi
}
EXPECT="${VPOD_CERT_SHA256:-$(prop vpod.cert.sha256)}"
[ -n "$EXPECT" ] || fail "не задан эталон отпечатка: VPOD_CERT_SHA256 или vpod.cert.sha256 в ~/.gradle/gradle.properties"
EXPECT_NORM="$(printf '%s' "$EXPECT" | tr -d ':' | tr 'A-F' 'a-f' | tr -d '[:space:]')"

# --- apksigner ---
BT_DIR="$(ls -d "$ANDROID_HOME_U"/build-tools/* 2>/dev/null | sort -V | tail -n 1 || true)"
[ -n "$BT_DIR" ] || fail "build-tools не найдены в $ANDROID_HOME"
APKSIGNER="$BT_DIR/apksigner.bat"
[ -f "$APKSIGNER" ] || APKSIGNER="$BT_DIR/apksigner"
[ -f "$APKSIGNER" ] || fail "apksigner не найден в $BT_DIR"

for APK in $APKS; do
  APK_ARG="$APK"
  if command -v cygpath >/dev/null 2>&1; then
    APK_ARG="$(cygpath -w "$APK")"
  fi
  CERT_OUT="$("$APKSIGNER" verify --verbose --print-certs "$APK_ARG" 2>&1)" || {
    printf '%s\n' "$CERT_OUT" >&2
    fail "apksigner verify: подпись недействительна ($(basename "$APK"))"
  }
  GOT="$(printf '%s\n' "$CERT_OUT" | grep -i 'certificate SHA-256 digest:' | head -n 1 | sed 's/.*digest:[[:space:]]*//' | tr -d '\r' | tr 'A-F' 'a-f' | tr -d '[:space:]')"
  [ -n "$GOT" ] || fail "не удалось извлечь SHA-256 сертификата из apksigner"
  if [ "$GOT" != "$EXPECT_NORM" ]; then
    echo "build-release: ОТПЕЧАТОК НЕ СОВПАДАЕТ С ЭТАЛОНОМ — сборка не выдаётся" >&2
    echo "  ожидался: $EXPECT_NORM" >&2
    echo "  получен:  $GOT" >&2
    exit 1
  fi
  echo "build-release: $(basename "$APK") подпись подтверждена: $GOT"
  printf '%s\n' "$CERT_OUT" | grep -E 'Verifies|Verified using v[123] scheme' | sed 's/^/build-release: /'
done

# --- Выдача ---
VERSION_NAME="$(grep -E '^versionName=' "$ANDROID_DIR/version.properties" | cut -d= -f2 | tr -d '\r')"
VERSION_CODE="$(grep -E '^versionCode=' "$ANDROID_DIR/version.properties" | cut -d= -f2 | tr -d '\r')"
for APK in $APKS; do
  SIZE="$(stat -c %s "$APK" 2>/dev/null || wc -c < "$APK")"
  APK_SHA="$(sha256sum "$APK" 2>/dev/null | awk '{print $1}' || true)"
  echo "build-release: $(basename "$APK") versionName=$VERSION_NAME versionCodeBase=$VERSION_CODE размер=$SIZE байт sha256=$APK_SHA"
done

if [ -n "$OUT_DIR" ]; then
  mkdir -p "$OUT_DIR"
  for APK in $APKS; do
    cp -f "$APK" "$OUT_DIR/$(basename "$APK")"
    echo "build-release: скопировано в $OUT_DIR/$(basename "$APK")"
  done
fi
