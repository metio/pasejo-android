#!/usr/bin/env bash
# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD

# Usage: dev/core-version.sh VERSION
#
# Prints the version the core of the release VERSION carries: the day
# YYYY.M.D of the calendar version YYYY.M.DHHMMSS. The core compares its own
# version with an organization's min_client_version, a day YYYY.M.D, number
# by number, so the time of day has to stay out of the third number: the
# release 2026.12.1093000 would otherwise count as newer than 2026.12.5.

set -euo pipefail

version=${1:?usage: dev/core-version.sh VERSION}

fail() { echo "core-version: $*" >&2; exit 1; }

[[ $version =~ ^([0-9]{4})\.([1-9][0-9]?)\.([1-9][0-9]?)([0-9]{2})([0-9]{2})([0-9]{2})$ ]] ||
  fail "$version is not a calendar version YYYY.M.DHHMMSS"
r=("${BASH_REMATCH[@]}")
date -u -d "${r[1]}-${r[2]}-${r[3]} ${r[4]}:${r[5]}:${r[6]}" > /dev/null 2>&1 || fail "$version names no valid time"
echo "${r[1]}.${r[2]}.${r[3]}"
