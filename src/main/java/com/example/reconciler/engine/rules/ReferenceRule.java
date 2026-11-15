package com.example.reconciler.engine.rules;

import static com.example.reconciler.engine.model.RuleCodes.*;

import com.example.reconciler.engine.model.SignalGroup;
import com.example.reconciler.engine.normalize.ReferenceNormalizer;
import com.example.reconciler.engine.normalize.ReferenceNormalizer.Mention;
import com.example.reconciler.engine.similarity.Levenshtein;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Does the bank reference text point at this invoice? Exact > digits-only > one-digit-typo. Deterministic except the typo case. */
public final class ReferenceRule implements Rule {

    private static final Pattern DIGIT_RUN = Pattern.compile("[0-9]+");
    private static final int NEAR_MIN_LENGTH = 6; // typo tolerance only for reasonably long numbers

    private final ReferenceNormalizer normalizer = new ReferenceNormalizer();

    @Override
    public List<RuleResult> evaluate(RuleContext c) {
        String ref = c.payment().reference();
        String invNo = c.candidate().invoice().invoiceNo();
        Mention m = normalizer.mentions(ref, invNo);
        if (m == Mention.EXACT && c.config().enabled(REF_INVOICE_NO_EXACT)) {
            return List.of(new RuleResult(REF_INVOICE_NO_EXACT, SignalGroup.REFERENCE,
                    c.config().weight(REF_INVOICE_NO_EXACT), true, Map.of("invoiceNo", invNo)));
        }
        if (m == Mention.NUMERIC_CORE && c.config().enabled(REF_INVOICE_NUMERIC_CORE)) {
            return List.of(new RuleResult(REF_INVOICE_NUMERIC_CORE, SignalGroup.REFERENCE,
                    c.config().weight(REF_INVOICE_NUMERIC_CORE), true,
                    Map.of("invoiceNo", invNo, "core", normalizer.numericCore(invNo))));
        }
        if (m == Mention.NONE && c.config().enabled(REF_INVOICE_NO_NEAR)) {
            String core = normalizer.numericCore(invNo);
            if (core.length() >= NEAR_MIN_LENGTH) {
                Matcher dm = DIGIT_RUN.matcher(normalizer.canonicalKey(ref));
                while (dm.find()) {
                    String run = dm.group();
                    // same length, exactly one differing digit, and not the number of another open invoice: a typo
                    if (run.length() == core.length() && Levenshtein.distance(run, core) == 1
                            && !c.siblingCores().contains(run)) { // not another real invoice of this client
                        return List.of(new RuleResult(REF_INVOICE_NO_NEAR, SignalGroup.REFERENCE,
                                c.config().weight(REF_INVOICE_NO_NEAR), false,
                                Map.of("invoiceNo", invNo, "found", run, "editDistance", "1")));
                    }
                }
            }
        }
        return List.of();
    }
}
