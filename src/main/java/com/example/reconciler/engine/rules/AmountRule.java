package com.example.reconciler.engine.rules;

import static com.example.reconciler.engine.model.RuleCodes.*;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.candidate.Candidate;
import com.example.reconciler.engine.model.SignalGroup;
import java.util.List;
import java.util.Map;

/**
 * Amount evidence in the invoice currency. Same currency: exact (strong) / partial / exceeds (0 points, reason only).
 * Cross currency: only a converted amount within the configured tolerance scores, and it is never "strong".
 */
public final class AmountRule implements Rule {

    /** Tolerance in minor units for a cross-currency comparison: remaining * bps / 10000, rounded down. */
    public static long fxToleranceMinor(Money remaining, int bps) {
        return remaining.minorUnits() * bps / 10_000L;
    }

    @Override
    public List<RuleResult> evaluate(RuleContext c) {
        Candidate cand = c.candidate();
        Money remaining = cand.remaining();
        Money cmp = cand.comparable();
        if (cand.crossCurrency()) {
            long diff = Math.abs(cmp.minorUnits() - remaining.minorUnits());
            long tol = fxToleranceMinor(remaining, c.config().fxToleranceBps());
            Map<String, String> d = Map.of("converted", cmp.toString(), "outstanding", remaining.toString(),
                    "rate", cand.fx().rate().toPlainString(), "rateId", Long.toString(cand.fx().rateId()),
                    "differenceMinor", Long.toString(diff));
            if (diff <= tol && c.config().enabled(AMOUNT_FX_WITHIN_TOLERANCE)) {
                return List.of(new RuleResult(AMOUNT_FX_WITHIN_TOLERANCE, SignalGroup.AMOUNT,
                        c.config().weight(AMOUNT_FX_WITHIN_TOLERANCE), false, d));
            }
            if (cmp.compareTo(remaining) < 0 && c.config().enabled(AMOUNT_PARTIAL)) {
                return List.of(new RuleResult(AMOUNT_PARTIAL, SignalGroup.AMOUNT, c.config().weight(AMOUNT_PARTIAL), false, d));
            }
            return List.of(new RuleResult(AMOUNT_EXCEEDS_OUTSTANDING, SignalGroup.AMOUNT, 0, false, d));
        }
        int cmpResult = cmp.compareTo(remaining);
        Map<String, String> d = Map.of("payment", cmp.toString(), "outstanding", remaining.toString());
        if (cmpResult == 0 && c.config().enabled(AMOUNT_EXACT)) {
            return List.of(new RuleResult(AMOUNT_EXACT, SignalGroup.AMOUNT, c.config().weight(AMOUNT_EXACT), true, d));
        }
        if (cmpResult < 0 && c.config().enabled(AMOUNT_PARTIAL)) {
            return List.of(new RuleResult(AMOUNT_PARTIAL, SignalGroup.AMOUNT, c.config().weight(AMOUNT_PARTIAL), false, d));
        }
        if (cmpResult > 0) {
            return List.of(new RuleResult(AMOUNT_EXCEEDS_OUTSTANDING, SignalGroup.AMOUNT, 0, false, d));
        }
        return List.of();
    }
}
