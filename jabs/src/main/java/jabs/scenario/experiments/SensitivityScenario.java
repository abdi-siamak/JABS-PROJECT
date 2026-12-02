package jabs.scenario.experiments;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import jabs.consensus.algorithm.BECP;
import jabs.log.BECPCSVLogger;
import jabs.scenario.BECPScenario;
import jabs.network.stats.wan.WANNetworkStats;

/**
 * Parameter sensitivity at a fixed whole-network proposal load.
 *
 * Each JVM runs one case and one seed. The settings are applied before
 * PerformanceScenario or BECPScenario is initialised, since those classes
 * read their parameters into static fields.
 *
 * The existing performance scenario supplies the seeded Poisson workload,
 * commitment milestones, communication counters and safety oracle.
 */
public final class SensitivityScenario {
    private static final int NODES = 1000;
    private static final double LAMBDA = 0.12;
    private static final double WARMUP = 20.0;
    private static final double LOAD_DURATION = 120.0;
    private static final double DRAIN = 30.0;
    private static final double MONITOR_INTERVAL = 0.10;
    private static final Map<String, Settings> CASES = createCases();

    private SensitivityScenario() {
    }

    private record Settings(double epsilon, int psi, int cacheSize, int pullTimeout, int repushTimeout) {
        void apply() {
            System.setProperty("jabs.becp.ssep", "false");
            System.setProperty("jabs.becp.reapPlus", "true");
            System.setProperty("jabs.becp.ptpVoteGate", "true");
            System.setProperty("jabs.becp.finalVoteWaitSeconds", "0.0");
            System.setProperty("jabs.becp.promptFinalVotes", "true");
            System.setProperty("jabs.network.latencyDistribution", "UNIFORM");
            System.setProperty("jabs.becp.epsilon", Double.toString(epsilon));
            System.setProperty("jabs.becp.psi", Integer.toString(psi));
            System.setProperty("jabs.becp.neighborCacheSize", Integer.toString(cacheSize));
            System.setProperty("jabs.becp.pullTimeoutCycles", Integer.toString(pullTimeout));
            System.setProperty("jabs.becp.repushTimeoutCycles", Integer.toString(repushTimeout));
        }

        void verifyAppliedSettings() {
            if (Double.compare(BECP.EPSILON_1, epsilon) != 0
                    || Double.compare(BECP.EPSILON_2, epsilon) != 0
                    || BECP.MIN_CONSECUTIVE_CYCLES_THRESHOLD != psi
                    || BECPScenario.NEIGHBOR_CACHE_SIZE != cacheSize
                    || BECP.PULL_TIMEOUT != pullTimeout
                    || BECP.REPUSH_TIMEOUT != repushTimeout
                    || BECP.SSEP || !BECP.REAP_PLUS
                    || !BECP.PTP_VOTE_GATE || BECP.FINAL_VOTE_WAIT_SECONDS != 0.0
                    || WANNetworkStats.DISTRIBUTION != WANNetworkStats.LatencyDistribution.UNIFORM) {
                throw new IllegalStateException(
                        "The active Java settings do not match the selected sensitivity case. "
                        + "Run each case and seed in a fresh JVM after a clean build.");
            }
        }
    }

    private static Map<String, Settings> createCases() {
        Map<String, Settings> cases = new LinkedHashMap<>();
        cases.put("baseline",       new Settings(0.05,  5, 100,  8,  9));
        cases.put("epsilon-0.025",  new Settings(0.025, 5, 100,  8,  9));
        cases.put("epsilon-0.100",  new Settings(0.10,  5, 100,  8,  9));
        cases.put("psi-3",          new Settings(0.05,  3, 100,  8,  9));
        cases.put("psi-7",          new Settings(0.05,  7, 100,  8,  9));
        cases.put("cache-50",       new Settings(0.05,  5,  50,  8,  9));
        cases.put("cache-200",      new Settings(0.05,  5, 200,  8,  9));
        cases.put("timeouts-1-2",   new Settings(0.05,  5, 100,  1,  2));
        cases.put("timeouts-16-17", new Settings(0.05,  5, 100, 16, 17));
        return Collections.unmodifiableMap(cases);
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && ("--list".equals(args[0]) || "--help".equals(args[0]))) {
            printCases();
            return;
        }

        Map<String, String> options = parseArguments(args);
        String caseName = options.get("case");
        String seedOption = options.get("seed");
        Settings settings = CASES.get(caseName);
        if (settings == null || seedOption == null) {
            printCases();
            throw new IllegalArgumentException("Provide --case CASE_NAME --seed SEED.");
        }
        long seed = Long.parseLong(seedOption);
        if (seed < 1 || seed > 20) {
            throw new IllegalArgumentException("The sensitivity study uses seeds 1-20.");
        }

        settings.apply();
        PerformanceScenario scenario = new PerformanceScenario("Journal Parameter Sensitivity - " + caseName, seed, NODES, LAMBDA, WARMUP, LOAD_DURATION, DRAIN, MONITOR_INTERVAL, "becp-sensitivity/" + caseName);
        settings.verifyAppliedSettings();

        scenario.AddNewLogger(new BECPCSVLogger(new File(scenario.getExperimentDirectory(), "messages.csv").toPath()));
        System.out.printf(
                "[Sensitivity] case=%s nodes=%d lambda=%.3f seed=%d "
                + "epsilon=%s psi=%d cache=%d Pull/RePush=%d/%d%n",
                caseName, NODES, LAMBDA, seed, settings.epsilon(),
                settings.psi(), settings.cacheSize(),
                settings.pullTimeout(), settings.repushTimeout());
        scenario.run();
        System.out.println("[Sensitivity] Results written to: " + scenario.getExperimentDirectory().getAbsolutePath());
    }

    private static Map<String, String> parseArguments(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 >= args.length || (!"--case".equals(args[i]) && !"--seed".equals(args[i]))) {
                throw new IllegalArgumentException("Expected --case CASE_NAME --seed SEED.");
            }
            String key = args[i].substring(2);
            if (options.put(key, args[i + 1]) != null) {
                throw new IllegalArgumentException("Repeated option: " + args[i]);
            }
        }
        return options;
    }

    private static void printCases() {
        System.out.println("Usage: SensitivityScenario --case CASE_NAME --seed SEED");
        System.out.println("All cases use 1,000 nodes, lambda 0.12, PTP readiness and uniform latency.");
        System.out.println("Run seeds 1-20 separately for each case (180 runs in total).");
        System.out.println("Case                epsilon  Psi  cache  Pull/RePush");
        CASES.forEach((name, settings) -> System.out.printf(
                "%-19s %-8s %-4d %-6d %d/%d%n",
                name, settings.epsilon(), settings.psi(),
                settings.cacheSize(), settings.pullTimeout(), settings.repushTimeout()));
    }
}
