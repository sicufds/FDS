#!/usr/bin/env bash
# Final signing stage only: do not invoke Gradle or read credentials in a build job.
# Usage: bash scripts/sign-worker-pair.sh HOST_UNSIGNED WORKER_UNSIGNED NEW_OUTPUT_DIR
# Explicit migration bridge: HOST_UNSIGNED --bridge NEW_OUTPUT_DIR
set -euo pipefail
umask 077
[[ $# == 3 ]] || { echo "Expected unsigned host, unsigned worker, new output directory" >&2; exit 2; }
: "${APKSIGNER:?Set Android SDK apksigner path}"
: "${APKANALYZER:?Set Android SDK apkanalyzer path}"
: "${FDS_PRODUCTION_KEYSTORE:?Set existing external FDS keystore}"
: "${FDS_PRODUCTION_STORE_PASSWORD:?Set signing password outside source checkout}"
: "${FDS_PRODUCTION_KEY_ALIAS:?Set existing FDS signing alias}"
: "${FDS_PRODUCTION_KEY_PASSWORD:?Set signing key password}"
: "${FDS_PRODUCTION_CERT_SHA256:?Set independently confirmed public certificate fingerprint}"
[[ "$FDS_PRODUCTION_CERT_SHA256" =~ ^[0-9a-f]{64}$ ]]
ROOT="$(cd "$(dirname "$0")/.." && pwd -P)"
KS="$(realpath -e "$FDS_PRODUCTION_KEYSTORE")"
HOST="$(realpath -e "$1")"
BRIDGE=false
WORKER=""
if [[ "$2" == "--bridge" ]]; then
    BRIDGE=true
    [[ -z "${FDS_PAIR_CHANNEL:-}" && -z "${FDS_PAIR_SEQUENCE:-}" ]] ||
        { echo "Bridge cannot emit a pair manifest" >&2; exit 1; }
else
    WORKER="$(realpath -e "$2")"
    [[ -f "$WORKER" && "$HOST" != "$WORKER" ]]
fi
OUT="$(realpath -m "$3")"
[[ -f "$KS" && -f "$HOST" ]]
[[ "$KS" != "$ROOT" && "$KS" != "$ROOT/"* ]]
[[ "$OUT" != "$ROOT" && "$OUT" != "$ROOT/"* && ! -e "$OUT" ]]
[[ -d "$(dirname "$OUT")" ]]
TMP="$(mktemp -d "$(dirname "$OUT")/.fds-worker-sign.XXXXXXXX")"
trap 'rm -rf -- "$TMP"' EXIT
# Compare public cert and SPKI before doing any signing. Never print passwords.
keytool -exportcert -keystore "$KS" -alias "$FDS_PRODUCTION_KEY_ALIAS" \
    -storepass:env FDS_PRODUCTION_STORE_PASSWORD > "$TMP/new.der"
keytool -exportcert -keystore "$ROOT/app/debug.keystore" -alias androiddebugkey \
    -storepass android > "$TMP/test.der"
digest() { sha256sum "$1" | cut -d' ' -f1; }
spki() { openssl x509 -inform DER -in "$1" -pubkey -noout | openssl pkey -pubin -outform DER | sha256sum | cut -d' ' -f1; }
[[ "$(digest "$TMP/new.der")" == "$FDS_PRODUCTION_CERT_SHA256" ]]
TEST_KEY="$(spki "$TMP/test.der")"
[[ "$(spki "$TMP/new.der")" != "$TEST_KEY" ]]
OLD=(--ks "$ROOT/app/debug.keystore" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android)
NEW=(--ks "$KS" --ks-pass env:FDS_PRODUCTION_STORE_PASSWORD --ks-key-alias "$FDS_PRODUCTION_KEY_ALIAS" --key-pass env:FDS_PRODUCTION_KEY_PASSWORD)
# Reuse the project's existing test->FDS signing lineage for the host. Restrict
# old-key capabilities, but do not claim this proves upgrade on real devices.
"$APKSIGNER" rotate --out "$TMP/lineage.bin" --old-signer "${OLD[@]}" \
    --set-installed-data true --set-shared-uid false --set-permission false --set-rollback false \
    --new-signer "${NEW[@]}"
"$APKSIGNER" sign "${OLD[@]}" --next-signer "${NEW[@]}" --lineage "$TMP/lineage.bin" \
    --rotation-min-sdk-version 28 --out "$TMP/FDS.apk" "$HOST"
VERIFY=(--apksigner "$APKSIGNER" --apkanalyzer "$APKANALYZER"
    --pin "$FDS_PRODUCTION_CERT_SHA256" --forbidden-public-key-sha256 "$TEST_KEY")
if [[ "$BRIDGE" == true ]]; then
    python3 "$ROOT/scripts/verify-worker-pair.py" "${VERIFY[@]}" --bridge "$TMP/FDS.apk"
else
    # New worker has no public-test ancestry.
    "$APKSIGNER" sign "${NEW[@]}" --out "$TMP/FDS-PythonWorker.apk" "$WORKER"
    python3 "$ROOT/scripts/verify-worker-pair.py" "${VERIFY[@]}" "$TMP/FDS.apk" "$TMP/FDS-PythonWorker.apk"
fi
# Release metadata is optional for local APK-only validation, mandatory for
# a pair release. Generate it only AFTER the final APKs passed verification.
if [[ -n "${FDS_PAIR_CHANNEL:-}" || -n "${FDS_PAIR_SEQUENCE:-}" ]]; then
    : "${FDS_PAIR_CHANNEL:?Specify stable or preview}"
    : "${FDS_PAIR_SEQUENCE:?Specify monotonic release sequence}"
    python3 "$ROOT/scripts/make-pair-manifest.py" "$APKANALYZER" "$TMP" \
        "$FDS_PAIR_CHANNEL" "$FDS_PAIR_SEQUENCE"
    (cd "$ROOT" && java scripts/PairManifestSigner.java "$TMP")
fi
# Only final verified APK bytes and public signed metadata leave staging;
# no keystore, lineage file or secrets.
rm -f -- "$TMP/new.der" "$TMP/test.der" "$TMP/lineage.bin" "$TMP/"*.idsig
(cd "$TMP"
 if [[ "$BRIDGE" == true ]]; then
     sha256sum FDS.apk > SHA256SUMS
 elif [[ -f pair.manifest ]]; then
     sha256sum FDS.apk FDS-PythonWorker.apk pair.manifest pair.cer pair.sig > SHA256SUMS
 else
     sha256sum FDS.apk FDS-PythonWorker.apk > SHA256SUMS
 fi)
[[ ! -e "$OUT" ]]
mv -T -- "$TMP" "$OUT"
trap - EXIT
echo "Verified ARM64 artifact(s) staged locally; no publish or install."
