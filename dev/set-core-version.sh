#!/usr/bin/env bash
# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD

# Usage: dev/set-core-version.sh VERSION [PASEJO_DIR]
#
# Gives every crate of the pasejo workspace in PASEJO_DIR (default: pasejo)
# the core version of the release VERSION (dev/core-version.sh) through the
# workspace's own dev/set-version.sh, moves the workspace's entries in
# Cargo.lock along, so the app's `cargo build --locked` accepts the
# workspace, and fails unless cargo then reports pasejo-mobile and
# pasejo-protocol at that version. pasejo-mobile reports the version of
# pasejo-protocol to the server and compares it with min_client_version; a
# core built without this step reports 1.0.0. Prints the core version.

set -euo pipefail

version=${1:?usage: dev/set-core-version.sh VERSION [PASEJO_DIR]}
dir=${2:-pasejo}

core=$("$(dirname "$0")/core-version.sh" "$version")
"$dir/dev/set-version.sh" "$core" >&2
# cargo runs inside the workspace, so rustup takes the toolchain its
# rust-toolchain.toml names.
cargo() { (cd "$dir" && command cargo "$@"); }
cargo update --quiet --workspace
metadata=$(cargo metadata --locked --offline --no-deps --format-version 1)
for package in pasejo-mobile pasejo-protocol; do
  grep -qF "\"name\":\"$package\",\"version\":\"$core\"" <<< "$metadata" ||
    { echo "set-core-version: $package in $dir does not have version $core" >&2; exit 1; }
done
echo "$core"
