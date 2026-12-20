#!/usr/bin/env bash
# Creates the release keystore ONCE. Losing it means you can never ship an update that installs
# over the old app (users would have to uninstall first). Back it up, never commit it.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KS="${VC_KEYSTORE:-$ROOT/keystore/release.jks}"
ALIAS="${VC_KEY_ALIAS:-videocompressor}"
PROPS="$(dirname "$KS")/keystore.properties"

[ -e "$KS" ] && { echo "Keystore already exists: $KS (not touching it)"; exit 0; }
command -v keytool >/dev/null || { echo "keytool (JDK) not found" >&2; exit 1; }
mkdir -p "$(dirname "$KS")"

PASS="${VC_KS_PASS:-$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)}"
keytool -genkeypair -v -keystore "$KS" -storetype PKCS12 \
  -alias "$ALIAS" -keyalg RSA -keysize 4096 -validity 10000 \
  -storepass "$PASS" -keypass "$PASS" \
  -dname "CN=Video Compressor, O=Video Compressor, C=US" >/dev/null 2>&1
chmod 600 "$KS"
umask 077
printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=%s\nkeyPassword=%s\n' "$KS" "$PASS" "$ALIAS" "$PASS" > "$PROPS"

cat <<EOF

Created: $KS
Passwords + alias: $PROPS

BACK THESE TWO FILES UP NOW (password manager attachment + an offline copy):
  $KS
  $PROPS
For GitHub Actions run:  base64 -w0 "$KS"   -> secret VC_KEYSTORE_B64
EOF
