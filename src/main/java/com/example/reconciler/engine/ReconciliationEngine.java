package com.example.reconciler.engine;

import static com.example.reconciler.engine.model.RuleCodes.*;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.allocation.MultiInvoiceAllocator;
import com.example.reconciler.engine.candidate.Candidate;
import com.example.reconciler.engine.candidate.CandidateGenerator;
import com.example.reconciler.engine.model.*;
import com.example.reconciler.engine.normalize.ReferenceNormalizer;
import com.example.reconciler.engine.rules.RuleContext;
import com.example.reconciler.engine.rules.RuleResult;
import com.example.reconciler.engine.rules.RuleSet;
import com.example.reconciler.engine.scoring.ScoredCandidate;
import java.util.*;

/**
 * The decision engine: pure and deterministic (no database, no clock, no randomness). Input is one client's work unit;
 * output is one self-explaining Decision per payment. Payments are processed strongest-evidence-first so that a payment with
 * a clear invoice reference is never starved by a vaguer payment that happens to come earlier in time.
 */
public final class ReconciliationEngine {

    private static final int EVIDENCE_CANDIDATES = 3;

    private final RuleSet rules;
    private final CandidateGenerator generator = new CandidateGenerator();
    private final ReferenceNormalizer refs = new ReferenceNormalizer();

    public ReconciliationEngine(RuleSet rules) {
        this.rules = rules;
    }

    public static ReconciliationEngine standard() {
        return new ReconciliationEngine(RuleSet.standard());
    }

    public List<Decision> decide(WorkUnit unit, RuleConfig cfg, FxRateProvider fx) {
        Map<Long, Money> remaining = new HashMap<>();
        for (InvoiceView inv : unit.invoices()) {
            remaining.put(inv.id(), inv.outstanding());
        }
        List<PaymentView> ordered = new ArrayList<>(unit.payments());
        Map<Long, Integer> strength = new HashMap<>();
        for (PaymentView p : ordered) {
            strength.put(p.id(), initialStrength(p, unit.invoices()));
        }
        ordered.sort(Comparator.comparingInt((PaymentView p) -> -strength.get(p.id()))
                .thenComparing(PaymentView::valueDate, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(PaymentView::id));

        Set<String> cores = new HashSet<>();
        for (InvoiceView inv : unit.invoices()) {
            cores.add(refs.numericCore(inv.invoiceNo()));
        }
        List<Decision> out = new ArrayList<>();
        for (PaymentView p : ordered) {
            Decision d = decideOne(p, unit, remaining, cfg, fx, cores);
            for (Allocation a : d.allocations()) { // apply to engine state so later payments see the consumed amounts
                remaining.computeIfPresent(a.invoiceId(), (id, m) -> m.minus(a.invoiceAmount()));
            }
            out.add(d);
        }
        return out;
    }

    private int initialStrength(PaymentView p, List<InvoiceView> invoices) {
        int best = 0;
        for (InvoiceView inv : invoices) {
            var m = refs.mentions(p.reference(), inv.invoiceNo());
            int s = m == ReferenceNormalizer.Mention.EXACT ? 3 : m == ReferenceNormalizer.Mention.NUMERIC_CORE ? 2 : 0;
            if (inv.outstanding().currency().equals(p.unallocated().currency())
                    && inv.outstanding().compareTo(p.unallocated()) == 0) {
                s += 1;
            }
            best = Math.max(best, s);
        }
        return best;
    }

    // ---------------------------------------------------------------- one payment

    private Decision decideOne(PaymentView p, WorkUnit unit, Map<Long, Money> remaining, RuleConfig cfg, FxRateProvider fx,
                               Set<String> siblingCores) {
        Money left = p.unallocated();
        if (!p.amount().isPositive() || !left.isPositive()) {
            return plain(p, Outcome.REVIEW_REQUIRED, List.of(NEGATIVE_AMOUNT), left);
        }
        var gen = generator.generate(p, left, unit.invoices(), remaining, cfg, fx);
        List<ScoredCandidate> scored = new ArrayList<>();
        for (Candidate c : gen.candidates()) {
            List<RuleResult> results = rules.evaluateAll(new RuleContext(p, c, unit.client(), cfg, siblingCores));
            scored.add(ScoredCandidate.of(c, results));
        }
        scored.sort(Comparator.comparingInt((ScoredCandidate s) -> -s.score())
                .thenComparingLong(s -> s.candidate().invoice().id()));

        Decision single = single(p, left, gen, scored, cfg);
        boolean settledSingle = single.outcome() == Outcome.AUTO_MATCH || single.outcome() == Outcome.PARTIAL_MATCH;
        if (settledSingle || !cfg.multiInvoiceEnabled()) {
            return single;
        }
        // An "overpayment" whose excess exactly fits further invoices is more likely ONE payment for SEVERAL invoices:
        // the multi-invoice reading takes precedence, and may auto-post only if every member is named in the reference.
        Decision multi = multi(p, left, unit, remaining, cfg, single, single.outcome() == Outcome.OVERPAYMENT);
        return multi != null ? multi : single;
    }

    private Decision single(PaymentView p, Money left, CandidateGenerator.Result gen, List<ScoredCandidate> scored, RuleConfig cfg) {
        if (scored.isEmpty()) {
            if (gen.fxRateMissing()) return plain(p, Outcome.REVIEW_REQUIRED, List.of(FX_RATE_MISSING), left);
            if (gen.currencyMismatchSeen()) return plain(p, Outcome.REVIEW_REQUIRED, List.of(CURRENCY_MISMATCH), left);
            return plain(p, Outcome.UNMATCHED, List.of(NO_CANDIDATE), left);
        }
        ScoredCandidate best = scored.get(0);
        ScoredCandidate second = scored.size() > 1 ? scored.get(1) : null;
        int runnerUp = second == null ? 0 : second.score();
        Band band = best.score() >= cfg.autoThreshold() ? Band.HIGH : best.score() >= cfg.reviewThreshold() ? Band.MEDIUM : Band.LOW;
        List<EvidenceItem> evidence = evidence(scored);
        List<String> reasons = new ArrayList<>();
        for (RuleResult r : best.results()) {
            reasons.add(r.code());
        }
        if (gen.capHit()) reasons.add(CANDIDATE_CAP_HIT);
        long bestId = best.candidate().invoice().id();

        if (best.score() < cfg.reviewThreshold()) {
            reasons.add(LOW_SCORE);
            return new Decision(p.id(), Outcome.UNMATCHED, best.score(), band, null, reasons, evidence, List.of(), left, runnerUp);
        }
        List<String> blockers = new ArrayList<>();
        if (best.score() < cfg.autoThreshold()) blockers.add(BELOW_AUTO_THRESHOLD);
        if (best.groups().size() < 2) blockers.add(INSUFFICIENT_INDEPENDENT_SIGNALS);
        if (!best.hasStrongSignal()) blockers.add(NO_STRONG_SIGNAL);
        if (second != null && second.score() >= cfg.reviewThreshold() && best.score() - second.score() < cfg.margin()) {
            blockers.add(AMBIGUOUS_CANDIDATES);
        }
        if (!best.results().stream().anyMatch(r -> r.code().equals(AMOUNT_EXACT) && r.points() > 0)) {
            // best candidate does not fit the amount exactly, yet ANOTHER open invoice does: the signals disagree -> human decides
            for (int i = 1; i < scored.size(); i++) {
                ScoredCandidate other = scored.get(i);
                if (other.score() >= cfg.reviewThreshold()
                        && other.results().stream().anyMatch(r -> r.code().equals(AMOUNT_EXACT) && r.points() > 0)) {
                    blockers.add(CONFLICTING_EVIDENCE);
                    break;
                }
            }
        }
        if (!blockers.isEmpty()) {
            reasons.addAll(blockers);
            return new Decision(p.id(), Outcome.REVIEW_REQUIRED, best.score(), band, bestId, reasons, evidence, List.of(), left, runnerUp);
        }
        return allocate(p, left, best, band, reasons, evidence, runnerUp, cfg);
    }

    /** Turns an accepted candidate into an allocation and classifies it as AUTO/PARTIAL/OVERPAYMENT. */
    private Decision allocate(PaymentView p, Money left, ScoredCandidate best, Band band, List<String> reasons,
                              List<EvidenceItem> evidence, int runnerUp, RuleConfig cfg) {
        Candidate c = best.candidate();
        Money rem = c.remaining();
        long id = c.invoice().id();
        if (!c.crossCurrency()) {
            Money invAmt = left.min(rem);
            Outcome o = left.compareTo(rem) == 0 ? Outcome.AUTO_MATCH : left.compareTo(rem) < 0 ? Outcome.PARTIAL_MATCH : Outcome.OVERPAYMENT;
            if (o == Outcome.OVERPAYMENT) reasons.add(AMOUNT_EXCEEDS_OUTSTANDING);
            return new Decision(p.id(), o, best.score(), band, id, reasons, evidence,
                    List.of(new Allocation(p.id(), id, invAmt, invAmt, null)), left.minus(invAmt), runnerUp);
        }
        // cross-currency: settle only when the converted amount does not exceed the outstanding beyond the tolerance
        long tol = com.example.reconciler.engine.rules.AmountRule.fxToleranceMinor(rem, cfg.fxToleranceBps());
        long conv = c.comparable().minorUnits();
        long remMinor = rem.minorUnits();
        if (conv > remMinor + tol) {
            reasons.add(FX_OVERPAYMENT);
            return new Decision(p.id(), Outcome.REVIEW_REQUIRED, best.score(), band, id, reasons, evidence, List.of(), left, runnerUp);
        }
        boolean settles = Math.abs(conv - remMinor) <= tol;
        if (!settles) { // an FX-converted partial payment cannot be validated by amount: a human decides
            reasons.add(FX_AMOUNT_MISMATCH);
            return new Decision(p.id(), Outcome.REVIEW_REQUIRED, best.score(), band, id, reasons, evidence, List.of(), left, runnerUp);
        }
        if (conv != remMinor) reasons.add(FX_DIFFERENCE_WITHIN_TOLERANCE);
        return new Decision(p.id(), Outcome.AUTO_MATCH, best.score(), band, id, reasons, evidence,
                List.of(new Allocation(p.id(), id, rem, left, c.fx().rateId())), Money.zero(left.currency()), runnerUp);
    }

    // ---------------------------------------------------------------- one payment -> several invoices

    /** Returns a decision only when a subset-sum solution exists; null means "no multi-invoice interpretation". */
    private Decision multi(PaymentView p, Money left, WorkUnit unit, Map<Long, Money> remaining, RuleConfig cfg, Decision single,
                           boolean requireAllMentioned) {
        List<MultiInvoiceAllocator.Item> items = new ArrayList<>();
        Map<Long, InvoiceView> byId = new HashMap<>();
        for (InvoiceView inv : unit.invoices()) {
            Money rem = remaining.get(inv.id());
            if (rem != null && rem.isPositive() && rem.currency().equals(left.currency())) {
                items.add(new MultiInvoiceAllocator.Item(inv.id(), rem.minorUnits()));
                byId.put(inv.id(), inv);
            }
        }
        List<List<Long>> subsets = new MultiInvoiceAllocator(cfg.multiInvoiceMaxSize()).findSubsets(left.minorUnits(), items);
        if (subsets.isEmpty()) {
            return null;
        }
        if (subsets.size() > 1) {
            if (single.outcome() == Outcome.UNMATCHED) {
                return plain(p, Outcome.REVIEW_REQUIRED, List.of(MULTI_INVOICE_AMBIGUOUS), left);
            }
            return null;
        }
        List<Long> members = subsets.get(0);
        List<EvidenceItem> evidence = new ArrayList<>();
        boolean anyRef = false;
        int mentioned = 0;
        for (long id : members) {
            InvoiceView inv = byId.get(id);
            var m = refs.mentions(p.reference(), inv.invoiceNo());
            if (m != ReferenceNormalizer.Mention.NONE) {
                anyRef = true;
                mentioned++;
                evidence.add(new EvidenceItem(id, m == ReferenceNormalizer.Mention.EXACT ? REF_INVOICE_NO_EXACT : REF_INVOICE_NUMERIC_CORE,
                        cfg.weight(m == ReferenceNormalizer.Mention.EXACT ? REF_INVOICE_NO_EXACT : REF_INVOICE_NUMERIC_CORE),
                        Map.of("invoiceNo", inv.invoiceNo())));
            }
        }
        int amountPts = cfg.weight(AMOUNT_EXACT);
        evidence.add(new EvidenceItem(members.get(0), MULTI_INVOICE_SUBSET, amountPts,
                Map.of("invoiceIds", members.toString(), "sum", left.toString())));
        int score = Math.min(100, amountPts + (anyRef ? cfg.weight(REF_INVOICE_NO_EXACT) : 0));
        Band band = score >= cfg.autoThreshold() ? Band.HIGH : score >= cfg.reviewThreshold() ? Band.MEDIUM : Band.LOW;
        boolean auto = anyRef && score >= cfg.autoThreshold() && (!requireAllMentioned || mentioned == members.size());
        List<String> reasons = new ArrayList<>(List.of(MULTI_INVOICE_SUBSET));
        if (!auto) {
            reasons.add(MULTI_INVOICE_PROPOSAL);
            return new Decision(p.id(), Outcome.REVIEW_REQUIRED, score, band, members.get(0), reasons, evidence, List.of(), left, 0);
        }
        List<Allocation> allocs = new ArrayList<>();
        for (long id : members) {
            Money rem = remaining.get(id);
            allocs.add(new Allocation(p.id(), id, rem, rem, null));
        }
        return new Decision(p.id(), Outcome.AUTO_MATCH, score, band, members.get(0), reasons, evidence, allocs,
                Money.zero(left.currency()), 0);
    }

    // ---------------------------------------------------------------- helpers

    private static Decision plain(PaymentView p, Outcome o, List<String> reasons, Money left) {
        return new Decision(p.id(), o, 0, Band.LOW, null, new ArrayList<>(reasons), List.of(), List.of(), left, 0);
    }

    private static List<EvidenceItem> evidence(List<ScoredCandidate> scored) {
        List<EvidenceItem> items = new ArrayList<>();
        for (int i = 0; i < Math.min(EVIDENCE_CANDIDATES, scored.size()); i++) {
            ScoredCandidate s = scored.get(i);
            for (RuleResult r : s.results()) {
                items.add(new EvidenceItem(s.candidate().invoice().id(), r.code(), r.points(), r.detail()));
            }
        }
        return items;
    }
}
