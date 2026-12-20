#!/usr/bin/env bash
# One command: Rust (cargo-ndk) -> Gradle release APK -> zipalign -> apksigner -> verify.
# Output: dist/VideoCompressor.apk   (plus dist/verify.txt and dist/badging.txt)
#
#   ./build.sh
#
# Needs: Rust (+ cargo-ndk), JDK 17+, Android SDK with build-tools and platform 36, Android NDK,
#        Gradle 8.14+ (or a ./gradlew in android/), python3 not required.
# Env:   ANDROID_HOME / ANDROID_SDK_ROOT, ANDROID_NDK_HOME (auto-detected under $ANDROID_HOME/ndk)
#        VC_KEYSTORE (default keystore/release.jks), VC_KS_PASS, VC_KEY_ALIAS (default videocompressor),
#        VC_KEY_PASS (default = VC_KS_PASS). If the keystore does not exist it is created by
#        scripts/make-keystore.sh and the passwords are stored in keystore/keystore.properties.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"
DIST="$ROOT/dist"
ABIS=(${VC_ABIS:-arm64-v8a armeabi-v7a x86_64})

say() { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
die() { printf '\n\033[1;31mERROR: %s\033[0m\n' "$*" >&2; exit 1; }

# ---------------------------------------------------------------- tools ---
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -n "$SDK" ] && [ -d "$SDK" ] || die "Set ANDROID_HOME to your Android SDK folder."
export ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK"

if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  ANDROID_NDK_HOME="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
[ -n "$ANDROID_NDK_HOME" ] && [ -d "$ANDROID_NDK_HOME" ] || die "Android NDK not found. Install it: sdkmanager 'ndk;28.2.13676358'"
export ANDROID_NDK_HOME

BT="$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1 || true)"
[ -n "$BT" ] || die "Android build-tools not found. Install: sdkmanager 'build-tools;36.0.0'"
ZIPALIGN="$BT/zipalign"; APKSIGNER="$BT/apksigner"; AAPT2="$BT/aapt2"
for t in "$ZIPALIGN" "$APKSIGNER" "$AAPT2"; do [ -x "$t" ] || die "Missing $t"; done

command -v cargo >/dev/null || die "Rust is not installed (https://rustup.rs)."
command -v cargo-ndk >/dev/null || { say "Installing cargo-ndk"; cargo install cargo-ndk --locked; }

if [ -x android/gradlew ]; then GRADLE=(./gradlew)
elif command -v gradle >/dev/null; then GRADLE=(gradle)
else die "Gradle not found. Install Gradle 8.14+ or add a wrapper (cd android && gradle wrapper)."; fi

# ------------------------------------------------------------- keystore ---
KS="${VC_KEYSTORE:-$ROOT/keystore/release.jks}"
PROPS="$ROOT/keystore/keystore.properties"
if [ ! -f "$KS" ]; then
  say "No release keystore yet: creating one (BACK IT UP, see README)"
  VC_KEYSTORE="$KS" bash "$ROOT/scripts/make-keystore.sh"
fi
if [ -z "${VC_KS_PASS:-}" ] && [ -f "$PROPS" ]; then
  # shellcheck disable=SC1090
  VC_KS_PASS="$(grep '^storePassword=' "$PROPS" | cut -d= -f2-)"
  VC_KEY_PASS="${VC_KEY_PASS:-$(grep '^keyPassword=' "$PROPS" | cut -d= -f2-)}"
  VC_KEY_ALIAS="${VC_KEY_ALIAS:-$(grep '^keyAlias=' "$PROPS" | cut -d= -f2-)}"
fi
[ -n "${VC_KS_PASS:-}" ] || die "Set VC_KS_PASS (keystore password)."
VC_KEY_ALIAS="${VC_KEY_ALIAS:-videocompressor}"
VC_KEY_PASS="${VC_KEY_PASS:-$VC_KS_PASS}"

# ----------------------------------------------------------------- rust ---
say "Rust: unit tests (host)"
(cd rust && cargo test --quiet)

say "Rust: building libvideocompressor_core.so for: ${ABIS[*]}"
JNI="$ROOT/android/app/src/main/jniLibs"
rm -rf "$JNI"
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android >/dev/null 2>&1 || true
NDK_ARGS=(); for a in "${ABIS[@]}"; do NDK_ARGS+=(-t "$a"); done
(cd rust && cargo ndk --platform 26 "${NDK_ARGS[@]}" -o "$JNI" build --release)
for a in "${ABIS[@]}"; do [ -f "$JNI/$a/libvideocompressor_core.so" ] || die "Missing native library for $a"; done

# --------------------------------------------------------------- gradle ---
say "Gradle: assembleRelease (unsigned)"
(cd android && "${GRADLE[@]}" --no-daemon --console=plain :app:assembleRelease)
UNSIGNED="$(ls android/app/build/outputs/apk/release/*-unsigned.apk 2>/dev/null | head -1 || true)"
[ -n "$UNSIGNED" ] || die "Gradle did not produce an unsigned release APK."

# ---------------------------------------------------- align, then sign ---
mkdir -p "$DIST"; rm -f "$DIST"/*.apk "$DIST"/*.idsig "$DIST"/verify.txt "$DIST"/badging.txt
ALIGNED="$DIST/.aligned.apk"
say "zipalign -P 16 4 (4-byte align everything, 16 KB page-align stored .so files; superset of -p 4)"
"$ZIPALIGN" -f -P 16 4 "$UNSIGNED" "$ALIGNED"

export VC_KS_PASS VC_KEY_PASS
say "apksigner sign (v1 + v2 + v3)"
FINAL="$DIST/VideoCompressor.apk"
"$APKSIGNER" sign \
  --ks "$KS" --ks-key-alias "$VC_KEY_ALIAS" \
  --ks-pass env:VC_KS_PASS --key-pass env:VC_KEY_PASS \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --min-sdk-version 26 \
  --out "$FINAL" "$ALIGNED"
rm -f "$ALIGNED" "$FINAL.idsig"

# --------------------------------------------------------------- verify ---
say "Verifying"
{
  echo "### zipalign -c -P 16 -v 4  (must end with 'Verification successful')"
  "$ZIPALIGN" -c -P 16 -v 4 "$FINAL" | tail -3
  echo
  echo "### apksigner verify -v --print-certs"
  "$APKSIGNER" verify -v --print-certs "$FINAL"
} 2>&1 | tee "$DIST/verify.txt"

"$AAPT2" dump badging "$FINAL" > "$DIST/badging.txt" 2> "$DIST/badging.err" || true
if [ -s "$DIST/badging.err" ]; then echo "aapt2 warnings:"; cat "$DIST/badging.err"; fi
grep -E "^(package|sdkVersion|targetSdkVersion|application-label:|native-code|launchable-activity)" "$DIST/badging.txt" || true
grep -q "Verified using v2 scheme (APK Signature Scheme v2): true" "$DIST/verify.txt" || die "v2 signature missing"
grep -q "Verification successful" "$DIST/verify.txt" || die "zipalign verification failed"
rm -f "$DIST/badging.err"

SIZE=$(stat -c %s "$FINAL" 2>/dev/null || stat -f %z "$FINAL")
say "Done: $FINAL  ($((SIZE / 1024)) KB)"
