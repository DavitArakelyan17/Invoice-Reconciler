package com.example.reconciler.engine.rules;

import java.util.List;

/** A scoring rule. Pure function of its context (no clock, no I/O, no randomness) so decisions are reproducible. */
public interface Rule {
    List<RuleResult> evaluate(RuleContext ctx);
}
