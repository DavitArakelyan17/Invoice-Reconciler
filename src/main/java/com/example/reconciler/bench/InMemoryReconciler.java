package com.example.reconciler.bench;

import static com.example.reconciler.engine.model.RuleCodes.*;

import com.example.reconciler.engine.FxRateProvider;
import com.example.reconciler.engine.ReconciliationEngine;
import com.example.reconciler.engine.RuleConfig;
import com.example.reconciler.engine.client.ClientResolver;
import com.example.reconciler.engine.model.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The complete reconciliation pipeline without a database: resolve client -> group into work units -> decide.
 * The Spring Batch job runs exactly these two engine components (ClientResolver, ReconciliationEngine); this class exists so the
 * decision quality and engine speed can be measured in isolation, repeatably, without database noise.
 */
public final class InMemoryReconciler {

    public record Result(Map<Long, Decision> decisions, long resolveNanos, long decideNanos) {}

    private final ReconciliationEngine engine = ReconciliationEngine.standard();

    public Result run(Dataset ds, RuleConfig cfg, FxRateProvider fx, boolean parallel) {
        long t0 = System.nanoTime();
        ClientResolver resolver = new ClientResolver(ds.clients(), ds.invoices());
        Map<Long, List<PaymentView>> byClient = new HashMap<>();
        Map<Long, Decision> decisions = new HashMap<>();
        for (PaymentView p : ds.payments()) {
            ClientResolver.Resolution r = resolver.resolve(p);
            if (r.resolved()) {
                byClient.computeIfAbsent(r.clientId(), k -> new ArrayList<>()).add(p.withClient(r.clientId()));
            } else {
                Outcome o = CLIENT_UNRESOLVED.equals(r.reasonCode()) ? Outcome.UNMATCHED : Outcome.REVIEW_REQUIRED;
                decisions.put(p.id(), new Decision(p.id(), o, 0, Band.LOW, null, List.of(r.reasonCode()), List.of(), List.of(),
                        p.unallocated(), 0));
            }
        }
        long t1 = System.nanoTime();
        Map<Long, ClientView> clients = ds.clients().stream().collect(Collectors.toMap(ClientView::id, c -> c));
        Map<Long, List<InvoiceView>> invoices = new HashMap<>();
        for (InvoiceView i : ds.invoices()) {
            invoices.computeIfAbsent(i.clientId(), k -> new ArrayList<>()).add(i);
        }
        var stream = byClient.entrySet().stream();
        if (parallel) {
            stream = stream.parallel();
        }
        List<Decision> all = stream.flatMap(e -> engine.decide(
                new WorkUnit(clients.get(e.getKey()), invoices.getOrDefault(e.getKey(), List.of()), e.getValue()), cfg, fx).stream())
                .toList();
        for (Decision d : all) {
            decisions.put(d.paymentId(), d);
        }
        long t2 = System.nanoTime();
        return new Result(decisions, t1 - t0, t2 - t1);
    }

    /** Demo FX provider backed by the fixed generator rates (foreign -> EUR). */
    public static FxRateProvider demoFx() {
        return (from, to, asOf) -> {
            if (!to.getCurrencyCode().equals("EUR") || !SyntheticDataGenerator.EUR_PER_UNIT.containsKey(from.getCurrencyCode())) {
                return Optional.empty();
            }
            return Optional.of(new FxRateProvider.Quote(from.getCurrencyCode().hashCode(),
                    new java.math.BigDecimal(SyntheticDataGenerator.EUR_PER_UNIT.get(from.getCurrencyCode())), "DEMO"));
        };
    }
}
