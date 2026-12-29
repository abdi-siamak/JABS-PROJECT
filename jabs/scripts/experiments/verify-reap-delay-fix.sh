#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../.."

common=(
  -Djabs.becp.ptpVoteGate=true
  -Djabs.becp.finalVoteWaitSeconds=0.0
  -Djabs.becp.promptFinalVotes=true
  -Djabs.becp.pullTimeoutCycles=1
  -Djabs.becp.repushTimeoutCycles=2
  -Djabs.becp.tracePtpReadiness=false
)

# Final-vote safety fixtures run with normal SSEP.
mvn -q "${common[@]}" \
  -Djabs.becp.ssep=true \
  -Djabs.becp.reapPlus=false \
  -Dtest=FinalConfirmationSafetyTest \
  clean test

# Recovery tests run with REAP+ enabled.
mvn -q "${common[@]}" \
  -Djabs.becp.ssep=false \
  -Djabs.becp.reapPlus=true \
  '-Dtest=*Recovery*,*REAPPlus*,MembershipSnapshotTest' \
  test

printf '%s\n' \
  'Final-vote safety and REAP+ delayed-message checks passed.'