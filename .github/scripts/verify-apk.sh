#!/usr/bin/env bash
# Checks a release APK before it is handed out: package, version, and that our upload key signed it.
# Usage: verify-apk.sh <apk> <versionName> <versionCode>, with AIGLANCES_SIGNING_STORE_FILE and _STORE_PASSWORD set.
set -euo pipefail

apk=$1 name=$2 code=$3
tools="$ANDROID_HOME/build-tools/36.0.0"

fail() {
  echo "::error::$1"
  exit 1
}

badging=$("$tools/aapt2" dump badging "$apk")
expected="package: name='net.ramadas.aiglances' versionCode='$code' versionName='$name' "
[[ "$badging" == "$expected"* ]] || fail "Expected $expected but the APK has: ${badging%%$'\n'*}"
[[ "$badging" != *application-debuggable* ]] || fail "The APK is debuggable"

signature=$("$tools/apksigner" verify --print-certs "$apk")
actual=$(sed -n 's/^.*certificate SHA-256 digest: //p' <<< "$signature" | sort -u)
key=$(keytool -exportcert -keystore "$AIGLANCES_SIGNING_STORE_FILE" -storepass:env AIGLANCES_SIGNING_STORE_PASSWORD \
  -alias "${AIGLANCES_SIGNING_KEY_ALIAS:-upload}" | sha256sum | cut -d ' ' -f 1)
[ "$actual" = "$key" ] || fail "The APK isn't signed with the upload key"

echo "Verified $name ($code), signed by $actual"
