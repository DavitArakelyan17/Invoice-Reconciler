package com.example.reconciler.bench;

import com.example.reconciler.engine.FxRateProvider;
import com.example.reconciler.engine.RuleConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * In-memory ENGINE benchmark (no database, no Spring Batch). Usage: EngineBenchmarkMain [outFile] [sizes comma list]
 * What is timed: ClientResolver build + payment resolution + grouping + ReconciliationEngine.decide for all work units.
 * What is NOT timed: dataset generation, JVM start. Method: 1 warm-up run, then 5 timed runs; reports median/min/max.
 * This is NOT the end-to-end Spring Batch + PostgreSQL job time (see DbBenchmarkRunner for that).
 */
public final class EngineBenchmarkMain {

    public static void main(String[] args) throws IOException {
        Path out = Path.of(args.length > 0 ? args[0] : "engine-benchmark.md");
        int[] sizes = args.length > 1 ? Arrays.stream(args[1].split(",")).mapToInt(Integer::parseInt).toArray()
                : new int[] {1_000, 5_000, 10_000, 50_000};
        InMemoryReconciler rec = new InMemoryReconciler();
        RuleConfig cfg = RuleConfig.defaults();
        int cores = Runtime.getRuntime().availableProcessors();
        StringBuilder md = new StringBuilder("# Engine benchmark (generated, in-memory, no database)\n\n");
        md.append(String.format("Environment: %s %s, Java %s, %d logical CPUs, max heap %d MB.%nMethod: 1 warm-up + 5 timed runs per cell; seed 42; config defaults (autoThreshold %d).%n%n",
                System.getProperty("os.name"), System.getProperty("os.version"), System.getProperty("java.version"), cores,
                Runtime.getRuntime().maxMemory() / (1024 * 1024), cfg.autoThreshold()));

        md.append("## 1. Blocked engine, single thread vs parallel work units\n\n");
        md.append("| clients | invoices | payments | serial median (ms) | serial min-max (ms) | payments/s (serial) | parallel median (ms) | speed-up |\n|---|---|---|---|---|---|---|---|\n");
        for (int n : sizes) {
            Dataset ds = new SyntheticDataGenerator(42, false).generate(n);
            rec.run(ds, cfg, FxRateProvider.NONE, false); // warm-up
            rec.run(ds, cfg, FxRateProvider.NONE, true);
            double[] serial = timeRuns(5, () -> rec.run(ds, cfg, FxRateProvider.NONE, false));
            double[] par = timeRuns(5, () -> rec.run(ds, cfg, FxRateProvider.NONE, true));
            double sm = median(serial), pm = median(par);
            md.append(String.format(Locale.ROOT, "| %d | %d | %d | %.0f | %.0f-%.0f | %.0f | %.0f | %.2fx |%n", n, ds.invoices().size(),
                    ds.payments().size(), sm, min(serial), max(serial), ds.payments().size() / (sm / 1000.0), pm, sm / pm));
            System.out.println(md.substring(md.lastIndexOf("| " + n)));
        }

        md.append("\n## 2. Naive O(P x I) baseline vs blocking (same rules, same hardware, single thread)\n\n");
        md.append("| clients | payments x invoices | pairs scored (naive) | naive median (ms) | blocked median (ms) | naive / blocked |\n|---|---|---|---|---|---|\n");
        NaiveMatcher naive = new NaiveMatcher();
        for (int n : new int[] {250, 500, 1_000, 2_000}) {
            Dataset ds = new SyntheticDataGenerator(42, false).generate(n);
            long[] pairs = new long[1];
            naive.run(ds, cfg, new HashMap<>()); // warm-up
            double[] tn = timeRuns(3, () -> pairs[0] = naive.run(ds, cfg, new HashMap<>()));
            rec.run(ds, cfg, FxRateProvider.NONE, false);
            double[] tb = timeRuns(3, () -> rec.run(ds, cfg, FxRateProvider.NONE, false));
            md.append(String.format(Locale.ROOT, "| %d | %d x %d | %d | %.0f | %.0f | %.0fx |%n", n, ds.payments().size(), ds.invoices().size(),
                    pairs[0], median(tn), median(tb), median(tn) / median(tb)));
            System.out.println("naive n=" + n + " done");
        }
        md.append("\n(Naive pairs counted after the same-currency hard constraint; 3 timed runs per cell because the naive run is slow.)\n");
        Files.writeString(out, md.toString());
        System.out.println(md);
    }

    private static double[] timeRuns(int runs, Runnable r) {
        double[] t = new double[runs];
        for (int i = 0; i < runs; i++) {
            long s = System.nanoTime();
            r.run();
            t[i] = (System.nanoTime() - s) / 1e6;
        }
        return t;
    }

    private static double median(double[] a) {
        double[] c = a.clone();
        Arrays.sort(c);
        return c[c.length / 2];
    }

    private static double min(double[] a) { return Arrays.stream(a).min().orElse(0); }
    private static double max(double[] a) { return Arrays.stream(a).max().orElse(0); }
}
