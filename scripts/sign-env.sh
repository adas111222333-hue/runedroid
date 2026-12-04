#!/usr/bin/env bash
# Signs files with the app's release key: writes <file>.sig next to each one (SHA-256, the same
# check EnvSignature.java does in the app). Needs KEYSTORE_B64 and KEYSTORE_PASSWORD (the CI
# secrets that sign the APK; key alias "runedroid").
#   scripts/sign-env.sh rootfs-arm64.tar.zst rootfs-arm64.tar.xz
set -euo pipefail

: "${KEYSTORE_B64:?missing}" "${KEYSTORE_PASSWORD:?missing}"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
umask 077
printf '%s' "$KEYSTORE_B64" | base64 -d > "$work/release.jks"

# PKCS12 keystores open straight away; older JKS ones are converted first.
p12="$work/release.jks"
if ! openssl pkcs12 -in "$p12" -nokeys -passin env:KEYSTORE_PASSWORD -out /dev/null 2>/dev/null \
   && ! openssl pkcs12 -legacy -in "$p12" -nokeys -passin env:KEYSTORE_PASSWORD -out /dev/null 2>/dev/null; then
  keytool -importkeystore -noprompt -srckeystore "$work/release.jks" -srcstoretype JKS \
    -srcstorepass:env KEYSTORE_PASSWORD -srcalias runedroid -srckeypass:env KEYSTORE_PASSWORD \
    -destkeystore "$work/release.p12" -deststoretype PKCS12 \
    -deststorepass:env KEYSTORE_PASSWORD -destkeypass:env KEYSTORE_PASSWORD >/dev/null
  p12="$work/release.p12"
fi
pk12() { openssl pkcs12 "$@" 2>/dev/null || openssl pkcs12 -legacy "$@"; }
pk12 -in "$p12" -nocerts -nodes -passin env:KEYSTORE_PASSWORD -out "$work/key.pem"
pk12 -in "$p12" -nokeys -clcerts -passin env:KEYSTORE_PASSWORD -out "$work/cert.pem"
openssl x509 -in "$work/cert.pem" -pubkey -noout > "$work/pub.pem"

for f in "$@"; do
  openssl dgst -sha256 -sign "$work/key.pem" -out "$f.sig" "$f"
  openssl dgst -sha256 -verify "$work/pub.pem" -signature "$f.sig" "$f" >/dev/null
  echo "Signed $f"
done
