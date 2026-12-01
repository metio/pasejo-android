#!/usr/bin/env bash
# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD

# Usage: dev/core-version-test.sh [PASEJO_DIR]
#
# Tests dev/core-version.sh and, given the pasejo checkout the app builds,
# runs dev/set-core-version.sh on a worktree of that checkout's commit, so
# the checkout itself keeps its version.

set -uo pipefail

dir=$(cd "$(dirname "$0")" && pwd)
failures=0

derives() { # VERSION CORE
  out=$("$dir/core-version.sh" "$1") || { echo "FAIL: $1 was refused"; failures=$((failures + 1)); return; }
  if [ "$out" = "$2" ]; then echo "ok: $1 -> $2"; else echo "FAIL: $1 -> $out, not $2"; failures=$((failures + 1)); fi
}

refuses() { # VERSION
  if "$dir/core-version.sh" "$1" > /dev/null 2>&1; then
    echo "FAIL: $1 was accepted"; failures=$((failures + 1))
  else
    echo "ok: refuses $1"
  fi
}

derives 2026.1.1000001 2026.1.1
derives 2026.11.18071819 2026.11.18
derives 2026.11.9235959 2026.11.9
derives 2026.12.31000000 2026.12.31
derives 2092.7.18132000 2092.7.18

refuses 2026.11.18     # no time
refuses 2026.11.1807181  # day 1 at 80:71:81
refuses 2026.2.30120000  # no such day
refuses 2026.011.18071819
refuses v2026.11.18071819
refuses 1.0.0
refuses ""

if [ $# -gt 0 ]; then
  pasejo=$1
  work=$(mktemp -d)
  trap 'git -C "$pasejo" worktree remove --force "$work/core" > /dev/null 2>&1; rm -rf "$work"' EXIT
  git -C "$pasejo" worktree add --quiet --detach "$work/core" HEAD
  if out=$("$dir/set-core-version.sh" 2026.12.1093000 "$work/core"); then
    if [ "$out" = 2026.12.1 ]; then echo "ok: the core at $(git -C "$pasejo" rev-parse --short HEAD) takes 2026.12.1"; else echo "FAIL: set-core-version printed $out"; failures=$((failures + 1)); fi
  else
    echo "FAIL: set-core-version refused the core at $(git -C "$pasejo" rev-parse --short HEAD)"; failures=$((failures + 1))
  fi
fi

[ "$failures" = 0 ] || { echo "$failures failures"; exit 1; }
