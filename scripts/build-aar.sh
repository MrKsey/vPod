#!/usr/bin/env bash
# build-aar.sh — сборка vspherecore.aar через gomobile bind.
# Требования: Go 1.26+, JDK 17 (keytool/javac в PATH или JAVA_HOME), Android SDK/NDK,
# gomobile и gobind из версии golang.org/x/mobile, указанной в vspherecore/go.mod.
# Использование: scripts/build-aar.sh [путь-к-aar]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CORE="$ROOT/vspherecore"
OUT="${1:-$ROOT/android/app/libs/vspherecore.aar}"
API="${ANDROID_API:-26}"

fail() {
  echo "build-aar: $*" >&2
  exit 1
}

# --- NDK ---
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  if [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk" ]; then
    ANDROID_NDK_HOME="$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)"
  fi
fi
[ -n "${ANDROID_NDK_HOME:-}" ] && [ -d "$ANDROID_NDK_HOME" ] || fail "ANDROID_NDK_HOME не задан и NDK не найден в \$ANDROID_HOME/ndk"
[ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME" ] || fail "ANDROID_HOME не задан"
export ANDROID_NDK_HOME

# --- Инструменты ---
command -v go >/dev/null 2>&1 || fail "go не найден в PATH"
command -v gomobile >/dev/null 2>&1 || fail "gomobile не найден в PATH (go install golang.org/x/mobile/cmd/gomobile@<версия из go.mod>)"
command -v gobind >/dev/null 2>&1 || fail "gobind не найден в PATH (go install golang.org/x/mobile/cmd/gobind@<версия из go.mod>)"
JH="${JAVA_HOME:-}"
if [ -n "$JH" ] && command -v cygpath >/dev/null 2>&1; then
  JH="$(cygpath -u "$JH")"
fi
if [ -n "$JH" ] && { [ -x "$JH/bin/javac.exe" ] || [ -x "$JH/bin/javac" ]; }; then
  export JAVA_HOME="$JH"
  export PATH="$JH/bin:$PATH"
fi
command -v javac >/dev/null 2>&1 || fail "javac не найден (нужен JDK 17)"

# Windows-инструменты не понимают MSYS-пути.
if command -v cygpath >/dev/null 2>&1; then
  OUT_WIN="$(cygpath -w "$OUT")"
  CORE_WIN="$(cygpath -w "$CORE")"
  NDK_WIN="$(cygpath -w "$ANDROID_NDK_HOME")"
else
  OUT_WIN="$OUT"
  CORE_WIN="$CORE"
  NDK_WIN="$ANDROID_NDK_HOME"
fi
mkdir -p "$(dirname "$OUT")"

cd "$CORE"
XMOBILE_VER="$(go list -m -f '{{.Version}}' golang.org/x/mobile 2>/dev/null || echo unknown)"
echo "build-aar: go $(go version | awk '{print $3}'), NDK $(basename "$ANDROID_NDK_HOME"), x/mobile $XMOBILE_VER, androidapi $API, target android/arm,android/arm64"

# -extldflags: 16 КБ страницы памяти (требование Android 15+ для 64-битных ABI).
gomobile bind \
  -target=android/arm,android/arm64 \
  -androidapi="$API" \
  -javapkg=app.vpod.core \
  -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" \
  -o "$OUT_WIN" \
  ./mobile

[ -f "$OUT" ] || fail "AAR не создан: $OUT"
SIZE="$(stat -c %s "$OUT" 2>/dev/null || wc -c < "$OUT")"
echo "build-aar: $(basename "$OUT") $SIZE байт"

# --- Проверка выравнивания 16 КБ ---
PREBUILT="$(ls -d "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/* 2>/dev/null | head -n 1 || true)"
READELF="$PREBUILT/bin/llvm-readelf"
if [ -x "$READELF" ] && command -v unzip >/dev/null 2>&1; then
  TMP="$(mktemp -d)"
  trap 'rm -rf "$TMP"' EXIT
  unzip -q -o "$OUT" -d "$TMP"
  FOUND=0
  for SO in "$TMP"/jni/*/lib*.so; do
    [ -f "$SO" ] || continue
    FOUND=1
    ABI="$(basename "$(dirname "$SO")")"
    SO_WIN="$SO"
    if command -v cygpath >/dev/null 2>&1; then SO_WIN="$(cygpath -w "$SO")"; fi
    ALIGN="$("$READELF" -l "$SO_WIN" | awk '/LOAD/{print $NF}' | sort -u | tr '\n' ' ')"
    echo "build-aar: $ABI/$(basename "$SO") $(stat -c %s "$SO" 2>/dev/null || wc -c < "$SO") байт, LOAD align: $ALIGN"
    if [ "$ABI" = "arm64-v8a" ]; then
      case "$ALIGN" in
        *0x4000*) ;;
        *) fail "сегменты .so ($ABI) не выровнены на 16 КБ (ожидалось 0x4000, получено: $ALIGN)" ;;
      esac
    fi
  done
  [ "$FOUND" = "1" ] || fail "в AAR не найдено ни одного lib*.so"
else
  echo "build-aar: llvm-readelf/unzip недоступны — проверка выравнивания 16 КБ пропущена" >&2
fi

echo "build-aar: готово: $OUT"
