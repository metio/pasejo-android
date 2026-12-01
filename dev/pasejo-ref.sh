#!/usr/bin/env bash
# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD

# Usage: dev/pasejo-ref.sh [--on-main] [FILE]
#
# Prints the metio/pasejo commit named in FILE (pasejo.ref), the one line that
# is neither empty nor a comment, after checking that it is a full SHA. With
# --on-main it also asks the GitHub API (through gh, with GH_TOKEN) whether
# that commit is on metio/pasejo's main and fails otherwise, so a release never
# ships a core commit that exists only on a pull request branch.

set -euo pipefail

on_main=false
if [ "${1:-}" = "--on-main" ]; then
  on_main=true
  shift
fi
file=${1:-pasejo.ref}

ref=$(grep -v -e '^[[:space:]]*#' -e '^[[:space:]]*$' "$file" || true)
if ! [[ "$ref" =~ ^[0-9a-f]{40}$ ]]; then
  echo "$file must name exactly one full metio/pasejo commit SHA, found: '$ref'" >&2
  exit 1
fi

if [ "$on_main" = true ]; then
  status=$(gh api "repos/metio/pasejo/compare/main...$ref" --jq .status)
  case "$status" in
    identical | behind) ;;
    *)
      echo "metio/pasejo@$ref is not on main (compare status: $status)" >&2
      exit 1
      ;;
  esac
fi

printf '%s\n' "$ref"
