package com.example.reconciler.bench;

import com.example.reconciler.engine.model.Allocation;
import com.example.reconciler.engine.model.Decision;
import com.example.reconciler.engine.model.Outcome;
import java.util.*;

/**
 * Evaluation against ground truth.
 *  correct  = automatically posted AND the set of invoices allocated equals the labelled set
 *  wrong    = automatically posted but not correct (wrong invoice, or posted when nothing should be posted)
 * precision = correct / posted          recall = correct / labelled matches
 * FPR       = posted-on-negatives / negatives (negatives = payments labelled "must not post")
 */
public final class Metrics {

    public static final class Counts {
        public int total, matchLabels, negatives, posted, correct, wrong, wrongOnNegatives, review, unmatched,
                matchToReview, matchToUnmatched;

        public double precision() { return posted == 0 ? 1.0 : (double) correct / posted; }
        public double recall() { return matchLabels == 0 ? 1.0 : (double) correct / matchLabels; }
        public double fdr() { return posted == 0 ? 0.0 : (double) wrong / posted; }
        public double fpr() { return negatives == 0 ? 0.0 : (double) wrongOnNegatives / negatives; }
        public double autoRate() { return total == 0 ? 0 : (double) posted / total; }
        public double reviewRate() { return total == 0 ? 0 : (double) review / total; }
        public double unmatchedRate() { return total == 0 ? 0 : (double) unmatched / total; }
        /** Share of real matches that ended up either correctly posted or in front of a human (never silently wrong). */
        public double safeRouting() { return matchLabels == 0 ? 1.0 : (double) (correct + matchToReview) / matchLabels; }
    }

    private final Counts overall = new Counts();
    private final Map<Category, Counts> byCategory = new EnumMap<>(Category.class);

    public static Metrics evaluate(Dataset ds, Map<Long, Decision> decisions) {
        Metrics m = new Metrics();
        for (var p : ds.payments()) {
            Label label = ds.labels().get(p.id());
            Decision d = decisions.get(p.id());
            if (label == null || d == null) {
                throw new IllegalStateException("missing label or decision for payment " + p.id());
            }
            m.add(m.overall, label, d);
            m.add(m.byCategory.computeIfAbsent(label.category(), k -> new Counts()), label, d);
        }
        return m;
    }

    private void add(Counts c, Label label, Decision d) {
        c.total++;
        if (label.isMatch()) c.matchLabels++; else c.negatives++;
        if (d.outcome().posts()) {
            c.posted++;
            Set<Long> allocated = new HashSet<>();
            for (Allocation a : d.allocations()) allocated.add(a.invoiceId());
            if (label.isMatch() && allocated.equals(label.expectedInvoices())) {
                c.correct++;
            } else {
                c.wrong++;
                if (!label.isMatch()) c.wrongOnNegatives++;
            }
        } else if (d.outcome() == Outcome.REVIEW_REQUIRED) {
            c.review++;
            if (label.isMatch()) c.matchToReview++;
        } else {
            c.unmatched++;
            if (label.isMatch()) c.matchToUnmatched++;
        }
    }

    public Counts overall() { return overall; }
    public Map<Category, Counts> byCategory() { return byCategory; }
}
