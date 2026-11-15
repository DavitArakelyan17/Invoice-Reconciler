package com.example.reconciler.engine.rules;

import com.example.reconciler.engine.RuleConfig;
import com.example.reconciler.engine.candidate.Candidate;
import com.example.reconciler.engine.model.ClientView;
import com.example.reconciler.engine.model.PaymentView;

/**
 * Everything a rule may look at. siblingCores = digit cores of ALL the client's open invoice numbers; the typo rule uses it so
 * that a reference naming invoice ...0002 is never read as a typo of its sibling ...0001.
 */
public record RuleContext(PaymentView payment, Candidate candidate, ClientView client, RuleConfig config,
                          java.util.Set<String> siblingCores) {}
