#!/usr/bin/env bash
# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD

# Installs a minified release APK on the attached device or emulator, signed
# with a throwaway key, launches it and fails when it does not stay running.
# Shrinking only happens in the release variant, so a rule R8 needs and lacks
# surfaces nowhere else before the release.
#
#   dev/release-smoke.sh app/build/outputs/apk/store/release/app-store-release-unsigned.apk
#
# ANDROID_HOME names the SDK (default: sdk.dir in local.properties) and
# ANDROID_SERIAL the device when several are attached. The script refuses a
# device that already has the release package, so it never removes an
# installation somebody uses.

set -euo pipefail

apk="$1"
package="wtf.metio.pasejo"
sdk="${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null)}"
[ -n "${sdk}" ] || { echo "set ANDROID_HOME or sdk.dir in local.properties" >&2; exit 2; }
adb="${sdk}/platform-tools/adb"
apksigner="$(find "${sdk}/build-tools" -name apksigner -type f | sort -V | tail -n 1)"
[ -n "${apksigner}" ] || { echo "no apksigner below ${sdk}/build-tools" >&2; exit 2; }

if "${adb}" shell pm path "${package}" | grep -q '^package:'; then
  echo "${package} is already installed; uninstall it first or pick another device" >&2
  exit 2
fi

work="$(mktemp -d)"
trap 'rm -rf "${work}"; "${adb}" uninstall "${package}" > /dev/null 2>&1 || true' EXIT

keytool -genkeypair -keystore "${work}/smoke.p12" -storetype PKCS12 -storepass smoke-only \
  -alias smoke -keyalg EC -groupname secp256r1 -dname CN=smoke -validity 1 2> /dev/null
"${apksigner}" sign --ks "${work}/smoke.p12" --ks-pass pass:smoke-only --ks-key-alias smoke \
  --out "${work}/smoke.apk" "${apk}"
"${adb}" install "${work}/smoke.apk" > /dev/null
"${adb}" logcat -b crash -c
activity="$("${adb}" shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "${package}" | tail -n 1 | tr -d '\r')"
"${adb}" shell am start -W -n "${activity}" > /dev/null
sleep 5

if "${adb}" logcat -b crash -d | grep -q "Process: ${package},"; then
  "${adb}" logcat -b crash -d >&2
  echo "${package} crashed after launch" >&2
  exit 1
fi
if ! "${adb}" shell pidof "${package}" > /dev/null; then
  echo "${package} is not running five seconds after launch" >&2
  exit 1
fi
echo "${package} started and kept running"
