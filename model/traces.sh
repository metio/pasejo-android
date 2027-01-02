#!/usr/bin/env sh
# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD
#
# Writes traces of routes.qnt for RouteModelReplayTest into DIR: one per
# witness, stopping at the first state where it holds, and SAMPLES random
# runs that check every invariant on the way.
#
#   ./traces.sh DIR [SEED] [SAMPLES]
set -eu

dir=${1:?usage: traces.sh DIR [SEED] [SAMPLES]}
seed=${2:-0x5eed}
samples=${3:-0}
here=$(cd "$(dirname "$0")" && pwd)
quint="${here}/node_modules/.bin/quint"
mkdir -p "${dir}"

for witness in conflictsShown storedDraftShown recipientDraftShown lockedSyncShown setupCancellable deployKeyShown \
  repositoryEntryShown signInShown filesLockedShown createdStoreShown phoneSyncShown draftDroppedByPolicy serverDraftReloaded serverReadOnlyShown serverDraftClosedByGrant serverSecretAdded migrationImported \
  organizationShown orgTeamShown organizationAfterUnlock settingsReviewed settingsAfterUnlock transferShown movedIntoServer movedIntoRepo deviceApproved approvalClosedByLock \
  reviewShown reviewOpenedFromForm reviewsAfterUnlock; do
  # Reaching the witness is a violation of its negation, so quint exits 1.
  if "${quint}" run "${here}/routes.qnt" --main routes --max-steps 40 --max-samples 20000 \
    --seed "${seed}" --verbosity 0 --invariant "not(${witness})" \
    --out-itf "${dir}/witness-${witness}.itf.json"; then
    echo "no run reached ${witness}" >&2
    exit 1
  fi
done

if [ "${samples}" -gt 0 ]; then
  "${quint}" run "${here}/routes.qnt" --main routes --max-steps 40 --max-samples "${samples}" \
    --n-traces "${samples}" --seed "${seed}" --verbosity 0 --invariant allInvariants \
    --out-itf "${dir}/random-{seq}.itf.json"
fi
