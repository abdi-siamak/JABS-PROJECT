#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT_DIR"

export GIT_COMMIT="$(git rev-parse HEAD 2>/dev/null || echo unknown)"
export JABS_SOURCE_FINGERPRINT="$(cat \
    src/main/java/jabs/consensus/algorithm/BECP.java \
    src/main/java/jabs/scenario/BECPScenario.java \
    src/main/java/jabs/scenario/experiments/PerformanceScenario.java \
    src/main/java/jabs/scenario/experiments/SensitivityScenario.java | git hash-object --stdin)"
if git diff --quiet HEAD --; then
    export GIT_WORKTREE_DIRTY=false
else
    export GIT_WORKTREE_DIRTY=true
fi

echo "Sensitivity: nine cases, seeds 1-20 each; 180 runs in total."
echo "Nodes=1000; lambda=0.12; warmup=20; generation=120; drain=30."
echo "Rebuilding to remove previously inlined parameter constants..."
mvn -q -DskipTests clean compile

for CASE in baseline epsilon-0.025 epsilon-0.100 psi-3 psi-7 cache-50 cache-200 timeouts-1-2 timeouts-16-17; do
    for SEED in {1..20}; do
        echo
        echo "Sensitivity case=$CASE seed=$SEED (seeds 1-20)"
        mvn -q org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
            -Dexec.mainClass="jabs.scenario.experiments.SensitivityScenario" \
            -Dexec.args="--case $CASE --seed $SEED"
    done
done

echo "Sensitivity batch completed. Results: output/journal/performance/becp-sensitivity/"
