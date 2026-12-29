#!/usr/bin/env bash

set -euo pipefail

ROOT_DIR="$(
    cd "$(dirname "${BASH_SOURCE[0]}")/../.."
    pwd
)"

cd "$ROOT_DIR"

if [ "$#" -lt 1 ]; then
    echo "Usage:"
    echo "  $0 SEED [SEED ...]"
    echo
    echo "Optional environment variables:"
    echo "  NODES=1000"
    echo "  DURATION=180"
    exit 1
fi

NODES="${NODES:-1000}"
DURATION="${DURATION:-180}"

export GIT_COMMIT="$(git rev-parse HEAD 2>/dev/null || echo unknown)"

echo "========================================"
echo "Experiment 1: Conflicting Proposals"
echo "Nodes:       $NODES"
echo "Duration:    $DURATION seconds"
echo "Git commit:  $GIT_COMMIT"
echo "Seeds:       $*"
echo "========================================"

echo "Compiling..."
mvn -q -DskipTests compile

for SEED in "$@"; do
    echo
    echo "----------------------------------------"
    echo "Running seed $SEED"
    echo "----------------------------------------"

    mvn -q \
        org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
        -Djabs.conflicting.proposals=3 \
        -Djabs.becp.ssep=false \
        -Djabs.becp.reapPlus=true \
        -Djabs.becp.pullTimeoutCycles=8 \
        -Djabs.becp.repushTimeoutCycles=9 \
        -Djabs.network.latencyDistribution="${NETWORK_MODEL:-UNIFORM}" \
        -Djabs.becp.ptpVoteGate="${PTP_GATE:-true}" \
        -Djabs.becp.finalVoteWaitSeconds="${WAIT_SECONDS:-0.0}" \
        -Dexec.mainClass="jabs.scenario.experiments.ConflictingProposalsScenario" \
        -Dexec.args="--seed ${SEED} --nodes ${NODES} --duration ${DURATION}"

done

echo
echo "Experiment run(s) completed."