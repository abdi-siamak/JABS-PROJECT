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
    echo "  DURATION=90"
    exit 1
fi

NODES="${NODES:-1000}"
DURATION="${DURATION:-90}"
MODE="${MODE:-ptp}"
case "$MODE" in
    ptp)
        PTP_GATE=true
        WAIT_SECONDS=0.0
        export PARTITION_LABEL="ptp"
        ;;
    fixed-wait)
        PTP_GATE=false
        WAIT_SECONDS=1.0
        export PARTITION_LABEL="fixed-wait-1"
        ;;
    *)
        echo "Invalid MODE. Use ptp or fixed-wait."
        exit 1
        ;;
esac

export GIT_COMMIT="$(git rev-parse HEAD 2>/dev/null || echo unknown)"

echo "========================================"
echo "Experiment 3: 50/50 Partition + Healing"
echo "Nodes:       $NODES"
echo "Duration:    $DURATION seconds"
echo "Partition:   cut at t=10; candidates after stabilization; heal 20 s later"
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
        -Djabs.becp.ssep=false \
        -Djabs.becp.reapPlus=true \
        -Djabs.becp.pullTimeoutCycles=8 \
        -Djabs.becp.repushTimeoutCycles=9 \
        -Djabs.network.latencyDistribution=UNIFORM \
        -Djabs.becp.ptpVoteGate="${PTP_GATE}" \
        -Djabs.becp.finalVoteWaitSeconds="${WAIT_SECONDS}" \
        -Dexec.mainClass="jabs.scenario.experiments.PartitionScenario" \
        -Dexec.args="--seed ${SEED} --nodes ${NODES} --duration ${DURATION}"

done

echo
echo "Experiment run(s) completed."
