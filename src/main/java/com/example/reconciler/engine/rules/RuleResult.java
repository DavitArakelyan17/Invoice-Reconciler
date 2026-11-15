package com.example.reconciler.engine.rules;

import com.example.reconciler.engine.model.SignalGroup;
import java.util.Map;

/**
 * Outcome of one rule for one candidate. points may be negative (penalty) or zero (informational).
 * strong = independent proof-grade evidence (invoice reference, exact amount); name/date/account alone are never strong.
 */
public record RuleResult(String code, SignalGroup group, int points, boolean strong, Map<String, String> detail) {}
