#!/usr/bin/env bash
# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD

# Tests the file parsing of dev/pasejo-ref.sh and that pasejo.ref passes it.
# The --on-main check needs the GitHub API and is left to the workflows.

set -uo pipefail

dir=$(dirname "$0")
script=$dir/pasejo-ref.sh
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
failures=0
sha=56516f41fc908fc87a6897dd8641ec1e4161eff1

accepts() { # NAME CONTENT
  printf '%b' "$2" > "$tmp/ref"
  if out=$("$script" "$tmp/ref") && [ "$out" = "$sha" ]; then
    echo "ok: accepts $1"
  else
    echo "FAIL: $1 printed '${out:-}'"; failures=$((failures + 1))
  fi
}

refuses() { # NAME CONTENT
  printf '%b' "$2" > "$tmp/ref"
  if "$script" "$tmp/ref" > /dev/null 2>&1; then
    echo "FAIL: $1 was accepted"; failures=$((failures + 1))
  else
    echo "ok: refuses $1"
  fi
}

accepts "a bare SHA" "$sha\n"
accepts "a SHA below comments and blank lines" "# comment\n\n  # indented comment\n$sha\n"
refuses "a short SHA" "${sha:0:7}\n"
refuses "a branch name" "main\n"
refuses "an upper-case SHA" "$(printf '%s' "$sha" | tr a-f A-F)\n"
refuses "two SHAs" "$sha\n$sha\n"
refuses "no SHA" "# only a comment\n"
refuses "a SHA with trailing text" "$sha main\n"

if "$script" "$dir/../pasejo.ref" > /dev/null; then
  echo "ok: pasejo.ref names a SHA"
else
  echo "FAIL: pasejo.ref"; failures=$((failures + 1))
fi

[ "$failures" -eq 0 ] || { echo "$failures failure(s)"; exit 1; }
