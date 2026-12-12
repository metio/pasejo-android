#!/usr/bin/env bash
# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD

# Installs the Android SDK components the build needs, the same list on a
# workstation and in CI, and creates the emulator the phone tests run on.
#
#   dev/android-sdk.sh                  # SDK, emulator, system image and AVD
#   dev/android-sdk.sh --no-emulator    # SDK only, for builds without a phone
#   dev/android-sdk.sh --build-tools    # prints the build-tools version
#
# ANDROID_HOME names the SDK (default: ~/.local/share/android-sdk). sdkmanager
# and avdmanager come from PATH, or from cmdline-tools/latest in the SDK as on
# GitHub's runners. The NDK version and the platform follow ndkVersion and
# compileSdk in app/build.gradle.kts. The system image matches the host's
# architecture, since an emulator runs only its own. A missing local.properties
# gets sdk.dir pointing at the SDK.

set -euo pipefail

build_tools="36.0.0"
avd="pasejo36-gapis"

emulator=true
case "${1:-}" in
  "") ;;
  --no-emulator) emulator=false ;;
  --build-tools) echo "${build_tools}"; exit 0 ;;
  *) echo "usage: $0 [--no-emulator | --build-tools]" >&2; exit 2 ;;
esac

root="$(cd "$(dirname "$0")/.." && pwd)"
gradle_file="${root}/app/build.gradle.kts"
ndk="$(sed -n 's/^ *ndkVersion = "\(.*\)"$/\1/p' "${gradle_file}")"
platform="$(sed -n 's/^ *compileSdk = \([0-9]*\)$/\1/p' "${gradle_file}")"
[ -n "${ndk}" ] && [ -n "${platform}" ] || {
  echo "no ndkVersion or compileSdk in ${gradle_file}" >&2
  exit 1
}

case "$(uname -m)" in
  arm64 | aarch64) abi="arm64-v8a" ;;
  x86_64 | amd64) abi="x86_64" ;;
  *) echo "no Android system image for $(uname -m)" >&2; exit 1 ;;
esac

export ANDROID_HOME="${ANDROID_HOME:-${HOME}/.local/share/android-sdk}"
mkdir -p "${ANDROID_HOME}"

tool() {
  if command -v "$1" > /dev/null; then
    command -v "$1"
  elif [ -x "${ANDROID_HOME}/cmdline-tools/latest/bin/$1" ]; then
    echo "${ANDROID_HOME}/cmdline-tools/latest/bin/$1"
  else
    echo "$1 is neither on PATH nor in ${ANDROID_HOME}/cmdline-tools/latest/bin" >&2
    exit 1
  fi
}
sdkmanager="$(tool sdkmanager)"

image="system-images;android-${platform};google_apis;${abi}"
packages=("platforms;android-${platform}" "ndk;${ndk}" "build-tools;${build_tools}" "platform-tools")
if "${emulator}"; then
  packages+=("emulator" "${image}")
fi

# yes ends with SIGPIPE once sdkmanager stops reading, which pipefail would
# report as a failure.
{ yes || true; } | "${sdkmanager}" --sdk_root="${ANDROID_HOME}" --licenses > /dev/null
"${sdkmanager}" --sdk_root="${ANDROID_HOME}" "${packages[@]}"

if "${emulator}"; then
  avdmanager="$(tool avdmanager)"
  # avdmanager has no --sdk_root and finds the SDK two levels above this
  # property, which defaults to its own directory; a breto installation sits
  # outside the SDK.
  export AVDMANAGER_OPTS="${AVDMANAGER_OPTS:-} -Dcom.android.sdkmanager.toolsdir=${ANDROID_HOME}/cmdline-tools/latest"
  if "${avdmanager}" list avd -c | grep -qx "${avd}"; then
    echo "AVD ${avd} exists"
  else
    # No device profile gives the 320x640 screen of CI's emulator.
    echo no | "${avdmanager}" create avd -n "${avd}" -k "${image}"
  fi
fi

if [ ! -e "${root}/local.properties" ]; then
  echo "sdk.dir=${ANDROID_HOME}" > "${root}/local.properties"
fi
