package com.example.reconciler.bench;

import com.example.reconciler.engine.FxRateProvider;
import com.example.reconciler.engine.RuleConfig;
import com.example.reconciler.engine.model.RuleCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Quality evaluation on labelled synthetic data. Usage: EvaluationMain [clients=3000] [seed=42] [outFile]
 * Writes a Markdown report: overall metrics, per-category table, threshold sweep, rule ablation, multi-invoice and FX scenarios,
 * and variance across several seeds. Everything is computed, nothing is hand-edited.
 */
public final class EvaluationMain {

    public static void main(String[] args) throws IOException {
        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 3000;
        long seed = args.length > 1 ? Long.parseLong(args[1]) : 42;
        Path out = Path.of(args.length > 2 ? args[2] : "evaluation-report.md");
        StringBuilder md = new StringBuilder();
        InMemoryReconciler rec = new InMemoryReconciler();
        RuleConfig cfg = RuleConfig.defaults();

        Dataset ds = new SyntheticDataGenerator(seed, false).generate(clients);
        md.append("# Evaluation report (generated)\n\n");
        md.append(String.format("Dataset: seed=%d, clients=%d, invoices=%d, payments=%d. Config: autoThreshold=%d, reviewThreshold=%d, margin=%d, cap=%d.%n%n",
                seed, ds.clients().size(), ds.invoices().size(), ds.payments().size(), cfg.autoThreshold(), cfg.reviewThreshold(), cfg.margin(), cfg.candidateCap()));

        Metrics m = Metrics.evaluate(ds, rec.run(ds, cfg, FxRateProvider.NONE, false).decisions());
        md.append("## 1. Overall (default configuration)\n\n").append(overallTable(m.overall())).append("\n");
        md.append("## 2. Per category\n\n").append(categoryTable(m)).append("\n");

        md.append("## 3. Threshold sweep (autoThreshold)\n\n");
        md.append("| T_auto | posted | correct | wrong | precision | recall | auto rate | review rate | safe routing |\n|---|---|---|---|---|---|---|---|---|\n");
        for (int t = 50; t <= 100; t += 5) {
            Metrics.Counts c = Metrics.evaluate(ds, rec.run(ds, cfg.withAutoThreshold(t), FxRateProvider.NONE, false).decisions()).overall();
            md.append(String.format(Locale.ROOT, "| %d | %d | %d | %d | %s | %s | %s | %s | %s |%n", t, c.posted, c.correct, c.wrong,
                    pct(c.precision()), pct(c.recall()), pct(c.autoRate()), pct(c.reviewRate()), pct(c.safeRouting())));
        }

        md.append("\n## 4. Rule ablation (one rule disabled at a time)\n\n");
        md.append("| disabled rule | posted | wrong | precision | recall | review rate |\n|---|---|---|---|---|---|\n");
        md.append(ablationRow("(none, baseline)", ds, rec, cfg));
        for (String rule : List.of(RuleCodes.REF_INVOICE_NO_EXACT, RuleCodes.REF_INVOICE_NUMERIC_CORE, RuleCodes.REF_INVOICE_NO_NEAR,
                RuleCodes.CLIENT_ACCOUNT_KNOWN, RuleCodes.AMOUNT_EXACT, RuleCodes.AMOUNT_PARTIAL, RuleCodes.NAME_EXACT_NORM,
                RuleCodes.NAME_FUZZY, RuleCodes.DATE_IN_WINDOW, RuleCodes.DATE_BEFORE_ISSUE, RuleCodes.DATE_LATE)) {
            md.append(ablationRow(rule, ds, rec, cfg.withDisabled(rule)));
        }
        md.append(ablationRow("MULTI_INVOICE (feature off)", ds, rec, cfg.withMultiInvoice(false)));

        md.append("\n## 5. Candidate cap sensitivity\n\n| cap K | precision | recall |\n|---|---|---|\n");
        for (int k : new int[] {1, 2, 3, 5, 20}) {
            Metrics.Counts c = Metrics.evaluate(ds, rec.run(ds, cfg.withCandidateCap(k), FxRateProvider.NONE, false).decisions()).overall();
            md.append(String.format(Locale.ROOT, "| %d | %s | %s |%n", k, pct(c.precision()), pct(c.recall())));
        }

        Dataset fxDs = new SyntheticDataGenerator(seed, true).generate(clients);
        md.append("\n## 6. FX scenario (dataset with cross-currency settlements, rate source = fixed demo table)\n\n");
        Metrics noFx = Metrics.evaluate(fxDs, rec.run(fxDs, cfg, FxRateProvider.NONE, false).decisions());
        Metrics withFx = Metrics.evaluate(fxDs, rec.run(fxDs, cfg.withFx(true), InMemoryReconciler.demoFx(), false).decisions());
        md.append("| mode | posted | wrong | precision | recall | FX_SETTLEMENT correct / total |\n|---|---|---|---|---|---|\n");
        md.append(fxRow("FX disabled (never converts)", noFx));
        md.append(fxRow("FX enabled (stored rate, 1% tolerance)", withFx));

        md.append("\n## 7. Stability across seeds (").append(clients).append(" clients each, default config)\n\n| seed | precision | recall | wrong | review rate | unmatched rate |\n|---|---|---|---|---|---|\n");
        double sp = 0, sr = 0;
        long[] seeds = {1, 2, 3, 4, 5};
        for (long s : seeds) {
            Dataset d = new SyntheticDataGenerator(s, false).generate(clients);
            Metrics.Counts c = Metrics.evaluate(d, rec.run(d, cfg, FxRateProvider.NONE, false).decisions()).overall();
            sp += c.precision();
            sr += c.recall();
            md.append(String.format(Locale.ROOT, "| %d | %s | %s | %d | %s | %s |%n", s, pct(c.precision()), pct(c.recall()), c.wrong, pct(c.reviewRate()), pct(c.unmatchedRate())));
        }
        md.append(String.format(Locale.ROOT, "| mean | %s | %s | | | |%n", pct(sp / seeds.length), pct(sr / seeds.length)));

        Files.writeString(out, md.toString());
        System.out.println(md);
    }

    private static String overallTable(Metrics.Counts c) {
        return String.format(Locale.ROOT, """
                | metric | value |
                |---|---|
                | payments | %d (labelled matches %d, must-not-post %d) |
                | automatically posted | %d (auto rate %s) |
                | correct postings | %d |
                | wrong postings | %d (on must-not-post payments: %d) |
                | **precision** | %s |
                | **recall** (correct auto / labelled matches) | %s |
                | false-discovery rate | %s |
                | **false-positive rate** (posted on must-not-post / must-not-post) | %s |
                | review rate | %s |
                | unmatched rate | %s |
                | safe routing (correct or reviewed / labelled matches) | %s |
                """, c.total, c.matchLabels, c.negatives, c.posted, pct(c.autoRate()), c.correct, c.wrong, c.wrongOnNegatives,
                pct(c.precision()), pct(c.recall()), pct(c.fdr()), pct(c.fpr()), pct(c.reviewRate()), pct(c.unmatchedRate()), pct(c.safeRouting()));
    }

    private static String categoryTable(Metrics m) {
        StringBuilder sb = new StringBuilder("| category | n | auto-correct | auto-WRONG | review | unmatched |\n|---|---|---|---|---|---|\n");
        for (Category cat : Category.values()) {
            Metrics.Counts c = m.byCategory().get(cat);
            if (c == null) continue;
            sb.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %d |%n", cat, c.total, c.correct, c.wrong, c.review, c.unmatched));
        }
        return sb.toString();
    }

    private static String ablationRow(String name, Dataset ds, InMemoryReconciler rec, RuleConfig cfg) {
        Metrics.Counts c = Metrics.evaluate(ds, rec.run(ds, cfg, FxRateProvider.NONE, false).decisions()).overall();
        return String.format(Locale.ROOT, "| %s | %d | %d | %s | %s | %s |%n", name, c.posted, c.wrong, pct(c.precision()), pct(c.recall()), pct(c.reviewRate()));
    }

    private static String fxRow(String name, Metrics m) {
        Metrics.Counts o = m.overall();
        Metrics.Counts f = m.byCategory().get(Category.FX_SETTLEMENT);
        return String.format(Locale.ROOT, "| %s | %d | %d | %s | %s | %d / %d |%n", name, o.posted, o.wrong, pct(o.precision()), pct(o.recall()),
                f == null ? 0 : f.correct, f == null ? 0 : f.total);
    }

    static String pct(double v) {
        return String.format(Locale.ROOT, "%.2f%%", v * 100);
    }
}
