package com.example.reconciler.engine;

import static com.example.reconciler.engine.model.RuleCodes.*;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Immutable, versionable rule configuration: weights, thresholds and feature switches.
 * A reconciliation run stores the version it used, so every decision can be reproduced.
 */
public record RuleConfig(
        int autoThreshold,        // score needed for automatic posting
        int reviewThreshold,      // below this: UNMATCHED instead of REVIEW_REQUIRED
        int margin,               // required lead of best candidate over the runner-up
        int candidateCap,         // max candidates scored per payment (top-K)
        int dueGraceDays,         // payments up to this many days after due date are "in window"
        double nameFuzzyMin,      // Jaro-Winkler floor for fuzzy name evidence
        boolean multiInvoiceEnabled,
        int multiInvoiceMaxSize,
        boolean fxEnabled,
        int fxToleranceBps,       // allowed relative FX difference, basis points (100 = 1%)
        Map<String, Integer> weights,
        Set<String> disabledRules) {

    public RuleConfig {
        weights = Map.copyOf(weights);
        disabledRules = Set.copyOf(disabledRules);
    }

    public static RuleConfig defaults() {
        Map<String, Integer> w = new HashMap<>();
        w.put(REF_INVOICE_NO_EXACT, 45);
        w.put(REF_INVOICE_NUMERIC_CORE, 35);
        w.put(REF_INVOICE_NO_NEAR, 18);
        w.put(CLIENT_ACCOUNT_KNOWN, 15);
        w.put(AMOUNT_EXACT, 35);
        w.put(AMOUNT_PARTIAL, 12);
        w.put(AMOUNT_FX_WITHIN_TOLERANCE, 25);
        w.put(NAME_EXACT_NORM, 15);
        w.put(NAME_FUZZY, 10);          // maximum; scaled by similarity
        w.put(DATE_IN_WINDOW, 10);
        w.put(DATE_BEFORE_ISSUE, -15);
        w.put(DATE_LATE, -5);
        // autoThreshold 75: chosen from the threshold sweep (docs/benchmark-results); held-out seeds showed 0 wrong postings
        return new RuleConfig(75, 50, 15, 20, 30, 0.92, true, 6, false, 100, w, Set.of());
    }

    public int weight(String ruleCode) {
        return weights.getOrDefault(ruleCode, 0);
    }

    public boolean enabled(String ruleCode) {
        return !disabledRules.contains(ruleCode);
    }

    public RuleConfig withAutoThreshold(int v) {
        return new RuleConfig(v, reviewThreshold, margin, candidateCap, dueGraceDays, nameFuzzyMin,
                multiInvoiceEnabled, multiInvoiceMaxSize, fxEnabled, fxToleranceBps, weights, disabledRules);
    }

    public RuleConfig withMargin(int v) {
        return new RuleConfig(autoThreshold, reviewThreshold, v, candidateCap, dueGraceDays, nameFuzzyMin,
                multiInvoiceEnabled, multiInvoiceMaxSize, fxEnabled, fxToleranceBps, weights, disabledRules);
    }

    public RuleConfig withFx(boolean enabled) {
        return new RuleConfig(autoThreshold, reviewThreshold, margin, candidateCap, dueGraceDays, nameFuzzyMin,
                multiInvoiceEnabled, multiInvoiceMaxSize, enabled, fxToleranceBps, weights, disabledRules);
    }

    public RuleConfig withMultiInvoice(boolean enabled) {
        return new RuleConfig(autoThreshold, reviewThreshold, margin, candidateCap, dueGraceDays, nameFuzzyMin,
                enabled, multiInvoiceMaxSize, fxEnabled, fxToleranceBps, weights, disabledRules);
    }

    public RuleConfig withCandidateCap(int cap) {
        return new RuleConfig(autoThreshold, reviewThreshold, margin, cap, dueGraceDays, nameFuzzyMin,
                multiInvoiceEnabled, multiInvoiceMaxSize, fxEnabled, fxToleranceBps, weights, disabledRules);
    }

    public RuleConfig withDisabled(String... codes) {
        Set<String> d = new HashSet<>(disabledRules);
        d.addAll(Set.of(codes));
        return new RuleConfig(autoThreshold, reviewThreshold, margin, candidateCap, dueGraceDays, nameFuzzyMin,
                multiInvoiceEnabled, multiInvoiceMaxSize, fxEnabled, fxToleranceBps, weights, d);
    }
}
