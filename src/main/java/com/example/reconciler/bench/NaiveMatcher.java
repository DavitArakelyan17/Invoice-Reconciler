package com.example.reconciler.bench;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.RuleConfig;
import com.example.reconciler.engine.candidate.Candidate;
import com.example.reconciler.engine.model.ClientView;
import com.example.reconciler.engine.model.InvoiceView;
import com.example.reconciler.engine.model.PaymentView;
import com.example.reconciler.engine.rules.RuleContext;
import com.example.reconciler.engine.rules.RuleResult;
import com.example.reconciler.engine.rules.RuleSet;
import java.util.*;
import java.util.stream.Collectors;

/**
 * BASELINE for the complexity comparison only: scores every payment against EVERY invoice (O(P x I)), no blocking, no client
 * resolution. Same rules as the real engine, so the timing difference isolates the effect of blocking.
 */
public final class NaiveMatcher {

    private final RuleSet rules = RuleSet.standard();

    /** Returns the number of (payment, invoice) pairs scored; best[paymentId] = invoiceId of the top candidate. */
    public long run(Dataset ds, RuleConfig cfg, Map<Long, Long> best) {
        Map<Long, ClientView> clients = ds.clients().stream().collect(Collectors.toMap(ClientView::id, c -> c));
        Set<String> noSiblings = Set.of();
        long pairs = 0;
        for (PaymentView p : ds.payments()) {
            int bestScore = -1;
            long bestInv = -1;
            for (InvoiceView inv : ds.invoices()) {
                if (!inv.outstanding().currency().equals(p.unallocated().currency())) {
                    continue; // same hard constraint as the real engine
                }
                Money rem = inv.outstanding();
                Candidate c = new Candidate(inv, rem, p.unallocated(), null);
                int sum = 0;
                for (RuleResult r : rules.evaluateAll(new RuleContext(p, c, clients.get(inv.clientId()), cfg, noSiblings))) {
                    sum += r.points();
                }
                pairs++;
                if (sum > bestScore) {
                    bestScore = sum;
                    bestInv = inv.id();
                }
            }
            best.put(p.id(), bestInv);
        }
        return pairs;
    }
}
