package com.example.reconciler.engine.rules;

import static com.example.reconciler.engine.model.RuleCodes.*;

import com.example.reconciler.engine.model.SignalGroup;
import com.example.reconciler.engine.normalize.NameNormalizer;
import com.example.reconciler.engine.similarity.TokenSetSimilarity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Payer name vs client name/aliases. Exact normalised match, else fuzzy similarity above a floor (points scaled). Never strong. */
public final class NameRule implements Rule {

    private final NameNormalizer normalizer;

    public NameRule(NameNormalizer normalizer) {
        this.normalizer = normalizer;
    }

    @Override
    public List<RuleResult> evaluate(RuleContext c) {
        List<String> payer = normalizer.tokens(c.payment().payerName());
        if (payer.isEmpty()) {
            return List.of();
        }
        List<List<String>> known = new ArrayList<>();
        known.add(normalizer.tokens(c.client().name()));
        for (String alias : c.client().aliases()) {
            known.add(normalizer.tokens(alias));
        }
        double best = 0.0;
        String bestName = "";
        boolean exact = false;
        for (List<String> k : known) {
            if (k.isEmpty()) {
                continue;
            }
            if (k.equals(payer)) {
                exact = true;
                bestName = String.join(" ", k);
                best = 1.0;
                break;
            }
            double s = TokenSetSimilarity.similarity(payer, k);
            if (s > best) {
                best = s;
                bestName = String.join(" ", k);
            }
        }
        Map<String, String> detail = Map.of("payer", String.join(" ", payer), "client", bestName,
                "similarity", String.format(Locale.ROOT, "%.4f", best));
        if (exact && c.config().enabled(NAME_EXACT_NORM)) {
            return List.of(new RuleResult(NAME_EXACT_NORM, SignalGroup.NAME, c.config().weight(NAME_EXACT_NORM), false, detail));
        }
        double min = c.config().nameFuzzyMin();
        if (best >= min && c.config().enabled(NAME_FUZZY)) {
            int max = c.config().weight(NAME_FUZZY);
            int pts = (int) Math.round(max * 0.6 + max * 0.4 * (best - min) / (1.0 - min)); // 60%..100% of the weight
            return List.of(new RuleResult(NAME_FUZZY, SignalGroup.NAME, Math.min(pts, max), false, detail));
        }
        return List.of();
    }
}
