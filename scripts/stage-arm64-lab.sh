#!/usr/bin/env bash
# Called only from the disposable validation job, after both release checks.
set -euo pipefail
umask 077
[[ $# == 2 && ${EXPORT_LAB:-} == true && ${GITHUB_EVENT_NAME:-} == workflow_dispatch &&
   ${GITHUB_REF:-} == refs/heads/main ]] || exit 2
tmp=$1
out=$2
[[ "$tmp" == "$RUNNER_TEMP"/fds-worker-validate.* && "$out" == "$RUNNER_TEMP/fds-lab" ]]
[[ "$FDS_PRODUCTION_KEYSTORE" == "$tmp/disposable.p12" ]]
mkdir "$out"
# Sign again from unsigned inputs, with NO legacy rotation. These files must
# never be accepted as upgrades over an old public-debug-key installation.
sign_lab() {
    "$APKSIGNER" sign --ks "$FDS_PRODUCTION_KEYSTORE" --ks-key-alias fds \
        --ks-pass env:FDS_PRODUCTION_STORE_PASSWORD --key-pass env:FDS_PRODUCTION_KEY_PASSWORD \
        --out "$tmp/lab-$2.apk" "$1"
}
sign_lab "$tmp/host.apk" host
sign_lab "$tmp/worker.apk" worker
sign_lab app/build/outputs/apk/release/app-release-unsigned.apk bridge
public_key=$(keytool -exportcert -keystore app/debug.keystore -alias androiddebugkey -storepass android |
    openssl x509 -inform DER -pubkey -noout | openssl pkey -pubin -outform DER | sha256sum | cut -d' ' -f1)
verify=(python3 scripts/verify-worker-pair.py --apksigner "$APKSIGNER" --apkanalyzer "$APKANALYZER"
        --pin "$FDS_PRODUCTION_CERT_SHA256" --forbidden-public-key-sha256 "$public_key")
"${verify[@]}" "$tmp/lab-host.apk" "$tmp/lab-worker.apk"
"${verify[@]}" --bridge "$tmp/lab-bridge.apk"
for role in bridge host worker; do
    install -m 600 "$tmp/lab-$role.apk" "$out/LAB-$role.apk"
done
(cd "$out" && sha256sum LAB-{bridge,host,worker}.apk > SHA256SUMS && sha256sum -c SHA256SUMS)
{
    echo '### Disposable ARM64 lab · clean spare device only · never install over personal FDS'
    echo "Commit $GITHUB_SHA · certificate SHA-256 $FDS_PRODUCTION_CERT_SHA256"
    echo '~~~'
    cat "$out/SHA256SUMS"
    echo '~~~'
} >> "$GITHUB_STEP_SUMMARY"
