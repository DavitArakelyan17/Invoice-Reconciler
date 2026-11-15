package com.example.reconciler.engine.candidate;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.FxRateProvider;
import com.example.reconciler.engine.RuleConfig;
import com.example.reconciler.engine.model.InvoiceView;
import com.example.reconciler.engine.model.PaymentView;
import com.example.reconciler.engine.normalize.ReferenceNormalizer;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Blocking step: the candidate set of a payment is the open invoices of ITS client (the work unit), in the payment currency
 * (or convertible with a stored rate). Candidates are ordered by a cheap pre-score and capped at K, so scoring cost per
 * payment is O(min(i_c, K)) instead of O(I) for all invoices.
 */
public final class CandidateGenerator {

    public record Result(List<Candidate> candidates, boolean capHit, boolean currencyMismatchSeen, boolean fxRateMissing) {}

    private final ReferenceNormalizer refs = new ReferenceNormalizer();

    public Result generate(PaymentView p, Money paymentLeft, List<InvoiceView> invoices, Map<Long, Money> remaining,
                           RuleConfig cfg, FxRateProvider fx) {
        List<Candidate> all = new ArrayList<>();
        boolean mismatch = false;
        boolean rateMissing = false;
        for (InvoiceView inv : invoices) {
            Money rem = remaining.get(inv.id());
            if (rem == null || !rem.isPositive()) {
                continue;
            }
            if (rem.currency().equals(paymentLeft.currency())) {
                all.add(new Candidate(inv, rem, paymentLeft, null));
            } else if (cfg.fxEnabled()) {
                var quote = fx.find(paymentLeft.currency(), rem.currency(), p.valueDate());
                if (quote.isPresent()) {
                    BigDecimal converted = paymentLeft.amount().multiply(quote.get().rate());
                    all.add(new Candidate(inv, rem, Money.ofRounded(converted, rem.currency()), quote.get()));
                } else {
                    rateMissing = true;
                }
            } else {
                mismatch = true;
            }
        }
        all.sort(Comparator.comparingInt((Candidate c) -> -preScore(p, c)).thenComparingLong(c -> c.invoice().id()));
        boolean capHit = all.size() > cfg.candidateCap();
        List<Candidate> capped = capHit ? new ArrayList<>(all.subList(0, cfg.candidateCap())) : all;
        return new Result(capped, capHit, mismatch, rateMissing);
    }

    /** Very cheap ordering heuristic (no fuzzy string work): reference mention and equal amounts first. */
    private int preScore(PaymentView p, Candidate c) {
        int s = 0;
        var m = refs.mentions(p.reference(), c.invoice().invoiceNo());
        if (m == ReferenceNormalizer.Mention.EXACT) s += 4;
        else if (m == ReferenceNormalizer.Mention.NUMERIC_CORE) s += 3;
        if (!c.crossCurrency() && c.comparable().compareTo(c.remaining()) == 0) s += 2;
        return s;
    }
}
