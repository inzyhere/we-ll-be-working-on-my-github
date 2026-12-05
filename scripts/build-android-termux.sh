#!/usr/bin/env bash
# Build the Mobster ARM64 debug APK locally from Termux. No CI or artifact storage.
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# Keep the full build transcript outside the repository so it can be uploaded
# without adding large logs to Git history.
command -v tee >/dev/null 2>&1 || {
  printf 'ERROR: Missing command: tee (install coreutils in Termux).\n' >&2
  exit 1
}
LOG_DIR="${MOBSTER_BUILD_LOG_DIR:-$HOME/Mobster-build-logs}"
mkdir -p "$LOG_DIR"
LOG_FILE="${MOBSTER_BUILD_LOG:-$LOG_DIR/mobster-termux-$(date +%Y%m%d-%H%M%S).log}"
exec > >(tee -a "$LOG_FILE") 2>&1
finish_build_log() {
  local status=$?
  printf "\nBuild script exit status: %s\nFull build log: %s\n" "$status" "$LOG_FILE"
  local candidate
  for candidate in "/storage/emulated/0/Download" "$HOME/storage/shared/Download"; do
    if [[ -d "$candidate" && -w "$candidate" ]]; then
      local copy="$candidate/$(basename "$LOG_FILE")"
      if cp "$LOG_FILE" "$copy"; then
        printf 'Copied build log to: %s\n' "$copy"
      fi
      break
    fi
  done
}
trap finish_build_log EXIT

fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
need() { command -v "$1" >/dev/null 2>&1 || fail "Missing command: $1"; }

need java
need gradle
PYTHON_BIN="${CHAQUOPY_HOST_PYTHON:-python3.11}"
need "$PYTHON_BIN"
need curl
need sha256sum

JAVA_VERSION="$(java -version 2>&1 | awk -F '"' '/version/ {print $2; exit}')"
JAVA_MAJOR="${JAVA_VERSION%%.*}"
if [[ "$JAVA_MAJOR" == "1" ]]; then JAVA_MAJOR="$(cut -d. -f2 <<<"$JAVA_VERSION")"; fi
[[ "$JAVA_MAJOR" =~ ^[0-9]+$ ]] || fail "Could not parse Java version: $JAVA_VERSION"
(( JAVA_MAJOR >= 17 )) || fail "Java 17 or newer is required; found $JAVA_VERSION"

PYTHON_VERSION="$("$PYTHON_BIN" -c 'import sys; print("%d.%d" % sys.version_info[:2])')"
"$PYTHON_BIN" -c 'import sys; raise SystemExit(0 if sys.version_info[:2] == (3, 11) else 1)' \
  || fail "Chaquopy 17.2.0 is configured for Python 3.11; found $PYTHON_VERSION. Set CHAQUOPY_HOST_PYTHON to a Python 3.11 executable."

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
find_platform_37() {
  local root="$1" candidate
  for candidate in "$root"/platforms/android-37*; do
    if [[ -d "$candidate" && -s "$candidate/android.jar" ]]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  return 1
}
if [[ -z "$SDK_ROOT" ]]; then
  for candidate in "$HOME/Android/Sdk" "$HOME/android-sdk" "${PREFIX:-/nonexistent}/opt/android-sdk" "${PREFIX:-/nonexistent}/share/android-sdk"; do
    if PLATFORM_DIR="$(find_platform_37 "$candidate")"; then SDK_ROOT="$candidate"; break; fi
  done
fi
[[ -n "$SDK_ROOT" && -d "$SDK_ROOT" ]] || fail "Set ANDROID_HOME or ANDROID_SDK_ROOT to your Android SDK directory."
PLATFORM_DIR="$(find_platform_37 "$SDK_ROOT")" || fail "Android SDK Platform 37 is missing. Expected android.jar under $SDK_ROOT/platforms/android-37* (for example android-37.0)."
export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"

# Google Maven's bundled AAPT2 is a glibc x86-64 executable and cannot run
# directly in Android/Termux ARM64. Use the native Termux AAPT2 instead.
AAPT2_BIN="${ANDROID_AAPT2:-$(command -v aapt2 || true)}"
[[ -n "$AAPT2_BIN" && -x "$AAPT2_BIN" ]] || fail "Termux AAPT2 is missing. Install it with: pkg install aapt2"
"$AAPT2_BIN" version >/dev/null 2>&1 || fail "AAPT2 is not executable in this Termux environment: $AAPT2_BIN"

printf '\n== Mobster Termux review build ==\n'
printf 'Project: %s\nJava: %s\nPython: %s\nSDK: %s\nPlatform: %s\nAAPT2: %s\nLog: %s\n' "$ROOT" "$JAVA_VERSION" "$PYTHON_VERSION" "$SDK_ROOT" "$PLATFORM_DIR" "$AAPT2_BIN" "$LOG_FILE"
gradle --version

# Chaquopy's yt-dlp Android runtime expects the pinned ARM64 QuickJS shared library.
QUICKJS_DIR="$ROOT/app/src/main/jniLibs/arm64-v8a"
QUICKJS_LIB="$QUICKJS_DIR/libqjs.so"
if [[ ! -s "$QUICKJS_LIB" ]]; then
  mkdir -p "$QUICKJS_DIR"
  QUICKJS_BASE="https://raw.githubusercontent.com/yausername/youtubedl-android/d725d5c9a18c3a99a13ee0308bf78275dc310760/library/src/main/jniLibs"
  printf '\nDownloading pinned ARM64 QuickJS runtime...\n'
  curl --fail --location --retry 3 "$QUICKJS_BASE/arm64-v8a/libqjs.so" -o "$QUICKJS_LIB"
fi
[[ -s "$QUICKJS_LIB" ]] || fail "QuickJS runtime is missing or empty."
"$PYTHON_BIN" - "$QUICKJS_LIB" <<'PY'
import pathlib, struct, sys
p = pathlib.Path(sys.argv[1])
b = p.read_bytes()[:20]
if len(b) < 20 or b[:4] != b"\x7fELF":
    raise SystemExit("QuickJS file is not a valid ELF shared library")
endian = "<" if b[5] == 1 else ">" if b[5] == 2 else None
if endian is None or struct.unpack(endian + "H", b[18:20])[0] != 183:
    raise SystemExit("QuickJS library is not an AArch64 (arm64-v8a) ELF binary")
print("QuickJS ELF architecture: AArch64")
PY

printf '\nBuilding debug APK (no test suites are run)...\n'
gradle --no-daemon --stacktrace --warning-mode all -Pandroid.aapt2FromMavenOverride="$AAPT2_BIN" :app:assembleDebug

APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
[[ -s "$APK" ]] || fail "Gradle finished without producing $APK"

APKSIGNER=""
for candidate in "$SDK_ROOT"/build-tools/*/apksigner; do
  if [[ -x "$candidate" ]]; then APKSIGNER="$candidate"; fi
done
[[ -n "$APKSIGNER" ]] || fail "Android SDK build-tools apksigner is missing."
printf '\nVerifying APK signature...\n'
"$APKSIGNER" verify --verbose --print-certs "$APK"

printf '\nAPK SHA-256: '
sha256sum "$APK"

DEST_DIR=""
for candidate in "/storage/emulated/0/Download" "$HOME/storage/shared/Download"; do
  if [[ -d "$candidate" && -w "$candidate" ]]; then DEST_DIR="$candidate"; break; fi
done
if [[ -n "$DEST_DIR" ]]; then
  DEST="$DEST_DIR/Mobster-Android-Review-ARM64-debug.apk"
  cp "$APK" "$DEST"
  printf '\nCopied APK to: %s\n' "$DEST"
else
  printf '\nAPK is ready at: %s\n' "$APK"
  printf 'If you want it in Android Downloads, grant Termux storage access with termux-setup-storage and rerun this script.\n'
fi

printf '\nBuild completed. This is a debug review APK, not a Play Store release.\n'
