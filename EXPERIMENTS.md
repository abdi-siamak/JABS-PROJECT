# Experimental Evaluation

This document describes how to reproduce the experiments conducted
using the extended JABS simulator.

## 1. Requirements

- Java 25
- Apache Maven 3.9 or later
- Python 3.8 or later
- Bash
- Git

The experiments were conducted using OpenJDK 25.0.4.1.
The Python scripts use the standard library.

All commands below should be executed from the `jabs` directory.

```bash
cd jabs
mvn clean compile
```

## 2. Verification

Before running the experiments, execute the verification tests.

```bash
./scripts/experiments/verify-reap-delay-fix.sh
```

These tests cover final-confirmation safety, membership snapshots,
aggregation recovery and delayed-message handling.

## 3. Experimental Configuration

Unless otherwise specified, each configuration uses 1,000 nodes
and 20 independent runs with seeds 1–20. The same seeds are used
across configurations to support matched comparisons.

| Parameter | Value |
|---|---|
| Number of nodes | 1,000 |
| Random seeds | 1–20 |
| Cycle duration | 0.351 s |
| Uniform message delay | [0.05, 0.15) s |
| Pareto scale | 0.05 s |
| Pareto shape | 2 |
| Convergence tolerance | 0.05 |
| Consecutive cycles | 5 |
| Neighbour cache size | 100 |
| Aggregation protocol | REAP+ |
| Final-confirmation quorum | Strict majority |

Pull and RePush timeouts depend on the experimental scenario
and are expressed in protocol cycles.

## 4. Simultaneous Conflicting Proposals

Three competing candidates are proposed simultaneously at the
same ledger height. The experiment evaluates different
final-vote readiness rules.

- Simulation duration: 180 seconds
- Proposal injection: 10 seconds
- Pull/RePush timeouts: 8/9 cycles

### Uniform latency

PTP readiness:

```bash
NETWORK_MODEL=UNIFORM PTP_GATE=true \
./scripts/experiments/run-conflicting-proposals.sh {1..20}
```

Immediate voting:

```bash
NETWORK_MODEL=UNIFORM PTP_GATE=false WAIT_SECONDS=0 \
./scripts/experiments/run-conflicting-proposals.sh {1..20}
```

Fixed waiting periods:

```bash
for WAIT in 1 3 10; do
    NETWORK_MODEL=UNIFORM PTP_GATE=false WAIT_SECONDS="$WAIT" \
    ./scripts/experiments/run-conflicting-proposals.sh {1..20}
done
```

### Pareto latency

PTP readiness:

```bash
NETWORK_MODEL=PARETO PTP_GATE=true \
./scripts/experiments/run-conflicting-proposals.sh {1..20}
```

Fixed waiting periods:

```bash
for WAIT in 1 3; do
    NETWORK_MODEL=PARETO PTP_GATE=false WAIT_SECONDS="$WAIT" \
    ./scripts/experiments/run-conflicting-proposals.sh {1..20}
done
```

Generate the summaries for each configuration:

```bash
python3 scripts/experiments/summarize-conflicting-proposals.py 1000
```

## 5. Delayed Preferred Candidate

This experiment evaluates the effect of delaying the dissemination
of the preferred candidate while a competing candidate propagates
through the network.

- Simulation duration: 90 seconds
- Proposal injection: 10 seconds
- Preferred candidate release: 20 seconds
- Pull/RePush timeouts: 8/9 cycles

```bash
./scripts/experiments/run-delayed-candidate.sh {1..20}

python3 scripts/experiments/summarize-delayed-candidate.py 1000
```

## 6. Temporary 50/50 Network Partition

The network is divided into two groups of 500 nodes. Each group
receives a different candidate at the same ledger height.
Connectivity is subsequently restored.

The experiment compares PTP readiness with a fixed waiting
period of one second.

- Simulation duration: 90 seconds
- Partition start: 10 seconds
- Proposal injection: 10.702 seconds
- Partition healing: 30.702 seconds
- Pull/RePush timeouts: 8/9 cycles

### PTP readiness

```bash
MODE=ptp ./scripts/experiments/run-partition-50-50.sh {1..20}

PARTITION_LABEL=ptp \
python3 scripts/experiments/summarize-partition-50-50.py 1000
```

### Fixed waiting period

```bash
MODE=fixed-wait ./scripts/experiments/run-partition-50-50.sh {1..20}

PARTITION_LABEL=fixed-wait-1 \
python3 scripts/experiments/summarize-partition-50-50.py 1000
```

## 7. Temporary 60/40 Network Partition

The network is divided into groups of 600 and 400 nodes.
The larger group contains enough authorised voters to form
a strict majority.

- Simulation duration: 90 seconds
- Partition start: 10 seconds
- Proposal injection: 10.702 seconds
- Partition healing: 30.702 seconds
- Pull/RePush timeouts: 8/9 cycles

```bash
./scripts/experiments/run-partition-60-40.sh {1..20}

python3 scripts/experiments/summarize-partition-60-40.py 1000
```

## 8. False Crash Suspicion

A Pull response is deliberately delayed beyond the configured
timeout to trigger a false crash suspicion. The experiment
examines exchange recovery and subsequent agreement.

- Simulation duration: 75 seconds
- Delayed Pull latency: 1.404 seconds
- Pull/RePush timeouts: 1/2 cycles

```bash
./scripts/experiments/run-false-crash.sh {1..20}

python3 scripts/experiments/summarize-false-crash.py 1000
```

## 9. Crash Recovery with Persistent Final Votes

A node crashes after recording its final vote and before
committing the corresponding candidate. Upon recovery, the node
receives conflicting volatile state while retaining its
previous final vote.

Persistence is simulated by retaining the final-vote record
within the node object.

- Simulation duration: 60 seconds
- Recovery delay: 1 second
- Pull/RePush timeouts: 1/2 cycles

```bash
./scripts/experiments/run-crash-recovery.sh {1..20}

python3 scripts/experiments/summarize-crash-recovery.py 1000
```

## 10. Offered Load and Committed Throughput

Proposals are generated according to a seeded Poisson process.
The nominal arrival rate is defined for the entire network.

| Parameter | Value |
|---|---|
| Nodes | 1,000 |
| Warm-up | 20 seconds |
| Proposal generation | 120 seconds |
| Drain interval | 30 seconds |
| Total simulation duration | 170 seconds |
| Pull/RePush timeouts | 1/2 cycles |

Run all eight offered-load configurations:

```bash
for RATE in 0.04 0.08 0.12 0.16 0.20 0.24 0.28 0.32; do
    NODES=1000 ./scripts/experiments/run-performance.sh "$RATE" {1..20}
done
```

Generate the performance summary:

```bash
python3 scripts/experiments/summarize-performance.py 1000
```

## 11. Scalability

The scalability experiment uses a fixed nominal rate of
0.12 proposals per second across seven network sizes.

The warm-up, generation and drain intervals are the same as
those used in the offered-load experiment.

```bash
for N in 1000 2000 3000 4000 5000 10000 20000; do
    NODES="$N" ./scripts/experiments/run-performance.sh 0.12 {1..20}
done
```

The 1,000-node configuration at rate 0.12 is shared with the
offered-load experiment and can be reused.

Generate the summaries:

```bash
for N in 1000 2000 3000 4000 5000 10000 20000; do
    python3 scripts/experiments/summarize-performance.py "$N"
done
```

The larger network configurations require additional memory
and computation time. JVM heap settings should be adjusted
according to the available resources.

## 12. Parameter Sensitivity

The sensitivity study examines four parameters. Each alternative
changes one parameter or timeout pair while retaining the
remaining baseline settings.

| Parameter | Baseline | Alternative values |
|---|---|---|
| Convergence tolerance | 0.05 | 0.025, 0.10 |
| Consecutive cycles | 5 | 3, 7 |
| Neighbour cache size | 100 | 50, 200 |
| Pull/RePush timeouts | 8/9 | 1/2, 16/17 |

All nine configurations use 1,000 nodes, a nominal proposal
rate of 0.12 proposals per second and seeds 1–20.

```bash
./scripts/experiments/run-sensitivity.sh
```

This script executes 180 simulations and stores the results
separately for each configuration.

## 13. Output Files

Experimental results are generated under `output/journal/`.

Depending on the scenario, each run produces the following files:

| File | Description |
|---|---|
| `summary.csv` | Run-level measurements and outcomes |
| `metadata.txt` | Simulation parameters and run information |
| `commitments.csv` | Node-level commitment information |
| `latencies.csv` | Block-level commitment latencies |
| `vote-audit.csv` | Final-vote recovery information |
| `messages.csv` | Message logging output, when enabled |

The Python scripts generate combined CSV files and summary reports.

Running the same configuration and seed again may overwrite
existing output files. Preserve previous results before
repeating an experiment.

## 14. Statistical Analysis

The independent simulation run is the unit of statistical analysis.

Means and 95% confidence intervals are calculated across eligible
runs using Student's t-distribution.

For single-height experiments, commitment latency is calculated
over completed runs. The number of completed runs is reported
separately.

For performance experiments, mean quorum-commitment latency is
calculated across run-level means. Median, p95 and p99 values
are calculated within each run and subsequently averaged
across runs.

Safety violations and completion are evaluated separately.
An incomplete run does not necessarily indicate a safety violation.