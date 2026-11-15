package com.example.reconciler.engine.rules;

import com.example.reconciler.engine.normalize.NameNormalizer;
import java.util.ArrayList;
import java.util.List;

/** The ordered collection of rules applied to every candidate. */
public final class RuleSet {

    private final List<Rule> rules;

    public RuleSet(List<Rule> rules) {
        this.rules = List.copyOf(rules);
    }

    public static RuleSet standard() {
        return new RuleSet(List.of(new ReferenceRule(), new AccountRule(), new AmountRule(),
                new NameRule(new NameNormalizer()), new DateRule()));
    }

    public List<RuleResult> evaluateAll(RuleContext ctx) {
        List<RuleResult> out = new ArrayList<>();
        for (Rule r : rules) {
            out.addAll(r.evaluate(ctx));
        }
        return out;
    }
}
