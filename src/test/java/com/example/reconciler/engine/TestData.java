package com.example.reconciler.engine;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.model.*;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/** Small builders so tests read like scenarios. */
final class TestData {
    private TestData() {}

    static final LocalDate ISSUE = LocalDate.of(2026, 1, 10);
    static final LocalDate DUE = LocalDate.of(2026, 2, 9);
    static final LocalDate PAID = LocalDate.of(2026, 2, 5);

    static ClientView acme() {
        return new ClientView(1, "Acme Limited", List.of("ACME Trading"), Set.of("DE001"));
    }

    static InvoiceView invoice(long id, String no, String amount, String ccy) {
        Money m = Money.of(amount, ccy);
        return new InvoiceView(id, 1, no, ISSUE, DUE, m, m);
    }

    static PaymentView payment(long id, String payer, String ref, String amount, String ccy) {
        Money m = Money.of(amount, ccy);
        return new PaymentView(id, 1L, "DE001", payer, ref, PAID, m, m);
    }

    static PaymentView paymentNoAccount(long id, String payer, String ref, String amount, String ccy) {
        Money m = Money.of(amount, ccy);
        return new PaymentView(id, 1L, null, payer, ref, PAID, m, m);
    }

    static WorkUnit unit(List<InvoiceView> invoices, List<PaymentView> payments) {
        return new WorkUnit(acme(), invoices, payments);
    }

    static Decision decisionFor(List<Decision> ds, long paymentId) {
        for (Decision d : ds) if (d.paymentId() == paymentId) return d;
        throw new AssertionError("no decision for payment " + paymentId);
    }
}
