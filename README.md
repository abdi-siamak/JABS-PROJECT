# JABS – Extended Blockchain Simulator

This repository extends [JABS (Just Another Blockchain Simulator)](https://github.com/hyajam/jabs), a Java-based discrete-event simulator for blockchain networks.

I developed this extension during my PhD research on decentralised consensus in large-scale distributed systems and subsequently extended it to investigate ledger agreement, crash recovery and scalability.

## Implemented protocols

The simulator includes implementations of the following consensus protocols:

- Paxos, Raft and PBFT
- Slush, Snowflake, Snowball, Avalanche, Snowflake+ and Snowman
- Epidemic Consensus Protocol (ECP)
- Blockchain Epidemic Consensus Protocol (BECP)

The BECP implementation includes the following components:

- System Size Estimation Protocol (SSEP)
- Node Cache Protocol (NCP)
- Robust Epidemic Aggregation Protocol (REAP and REAP+)
- Phase Transition Protocol (PTP)
- Final confirmation and block commitment

The implementation also includes membership management, failure detection, recovery mechanisms and additional network topologies.

## Requirements

- Java 25
- Apache Maven 3.9 or later
- Python 3.8 or later
- Bash
- Git

Python is used for processing experimental results.

## Installation

Clone the repository and compile the simulator.

```bash
git clone https://github.com/abdi-siamak/JABS-PROJECT.git
cd JABS-PROJECT/jabs
mvn clean compile
```

## Verification

Run the following command to execute the final-confirmation safety and REAP+ recovery tests.

```bash
./scripts/experiments/verify-reap-delay-fix.sh
```

## Experiments

The experimental evaluation covers:

- Simultaneous conflicting proposals
- Delayed preferred candidates
- Temporary 50/50 and 60/40 network partitions
- False crash suspicion
- Crash recovery with persistent final votes
- Offered load and committed throughput
- Scalability
- Parameter sensitivity

Experiment scripts are available in `jabs/scripts/experiments/`.

Simulation results are generated locally under `jabs/output/journal/`.

Detailed instructions for reproducing the experiments are provided in [EXPERIMENTS.md](EXPERIMENTS.md).

## Acknowledgements

This work builds on the original [JABS simulator](https://github.com/hyajam/jabs) developed by Habib Yajam and collaborators.

## Licence

This project is distributed under the MIT Licence. See [LICENSE](LICENSE) and the [original JABS licence](jabs/LICENSE).