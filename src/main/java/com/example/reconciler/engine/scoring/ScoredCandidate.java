package com.example.reconciler.engine.scoring;

import com.example.reconciler.engine.candidate.Candidate;
import com.example.reconciler.engine.model.SignalGroup;
import com.example.reconciler.engine.rules.RuleResult;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** A candidate with its rule results and aggregated score. */
public record ScoredCandidate(Candidate candidate, List<RuleResult> results, int score) {

    public static ScoredCandidate of(Candidate c, List<RuleResult> results) {
        int sum = 0;
        for (RuleResult r : results) {
            sum += r.points();
        }
        return new ScoredCandidate(c, results, Math.max(0, Math.min(100, sum)));
    }

    /** Distinct evidence groups that contributed positive points. */
    public Set<SignalGroup> groups() {
        Set<SignalGroup> g = EnumSet.noneOf(SignalGroup.class);
        for (RuleResult r : results) {
            if (r.points() > 0) {
                g.add(r.group());
            }
        }
        return g;
    }

    public boolean hasStrongSignal() {
        for (RuleResult r : results) {
            if (r.strong() && r.points() > 0) {
                return true;
            }
        }
        return false;
    }
}
