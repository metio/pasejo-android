#!/usr/bin/env bash
# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD

# Checks what a built APK holds of the sign-up: the store flavor must carry
# the hosted package and the hosted service's address, the F-Droid flavor
# neither. The class descriptors and string constants of the dex files are
# plain text, so a grep over them finds both; the store flavor's check is
# what shows that the grep would find them. Neither flavor may hold Play
# Services or ML Kit, which F-Droid does not accept.
#
#   dev/flavor-check.sh store app/build/outputs/apk/store/release/app-store-release-unsigned.apk
#   dev/flavor-check.sh fdroid app/build/outputs/apk/fdroid/release/app-fdroid-release-unsigned.apk

set -euo pipefail

[ $# -eq 2 ] || { echo "usage: $0 store|fdroid <apk>" >&2; exit 2; }
flavor="$1"
apk="$2"
[ -f "${apk}" ] || { echo "${apk} does not exist" >&2; exit 2; }

markers=("Lwtf/metio/pasejo/hosted/SignUpActivity;" "https://app.pasejo.org")
# The dex files are unpacked first: grep -q stops reading at the first
# match, and under pipefail the SIGPIPE that leaves unzip would read as no match.
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT
unzip -q "${apk}" 'classes*.dex' -d "${work}" || { echo "${apk} holds no dex file" >&2; exit 1; }

failures=0
for marker in "${markers[@]}"; do
  found=false
  if grep -qaF "${marker}" "${work}"/classes*.dex; then found=true; fi
  case "${flavor}:${found}" in
    store:true | fdroid:false) echo "${flavor}: ${marker} $([ "${found}" = true ] && echo present || echo absent), as it should be" ;;
    store:false) echo "store: ${marker} is missing from ${apk}" >&2; failures=$((failures + 1)) ;;
    fdroid:true) echo "fdroid: ${marker} is in ${apk}" >&2; failures=$((failures + 1)) ;;
    *) echo "unknown flavor ${flavor}" >&2; exit 2 ;;
  esac
done
for marker in "Lcom/google/android/gms/" "Lcom/google/mlkit/"; do
  if grep -qaF "${marker}" "${work}"/classes*.dex; then
    echo "${flavor}: ${marker} is in ${apk}" >&2
    failures=$((failures + 1))
  else
    echo "${flavor}: ${marker} absent, as it should be"
  fi
done
[ "${failures}" -eq 0 ]
