#!/usr/bin/env bash
# Run from a checkout with JDK 17+, kotlinc and serialization core/json jars.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
: "${ANDROID_JAR:?set ANDROID_JAR to the absolute path of android-35/android.jar}"
: "${SERIALIZATION_CP:?set SERIALIZATION_CP to absolute core and json jar paths separated by a colon}"
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
cd "$temp"
for id in client server www.12315.cn; do
  keytool -genkeypair -storetype PKCS12 -alias test -keyalg EC -dname "CN=$id" -ext "SAN=dns:$id" -validity 2 -keystore "$id.p12" -storepass changeit
done
src=java/app/fds/relay/link
cp="$ANDROID_JAR:$SERIALIZATION_CP"
kotlinc -cp "$cp" -include-runtime -d checks.jar \
  "$root/app/src/main/$src"/{LinkHost,LinkClient,LinkChannel,LinkCode,LinkPairing,LinkRegistry,LinkTls,LinkWire,StepLedger}.kt \
  "$root/app/src/debug/$src"/{GatewayCheck,GatewayRelay,GatewayBrowser}.kt \
  "$root/tools/gateway/GatewayLoopback.kt"
java -cp "checks.jar:$cp" app.fds.relay.link.GatewayLoopbackKt
