package com.example.reconciler.engine;

import static com.example.reconciler.engine.TestData.*;
import static com.example.reconciler.engine.model.RuleCodes.*;
import static org.junit.jupiter.api.Assertions.*;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.model.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

class ReconciliationEngineTest {

    private final ReconciliationEngine engine = ReconciliationEngine.standard();
    private final RuleConfig cfg = RuleConfig.defaults();

    private List<Decision> run(List<InvoiceView> inv, List<PaymentView> pay) {
        return engine.decide(unit(inv, pay), cfg, FxRateProvider.NONE);
    }

    @Test
    void exactReferenceAndAmountAutoMatches() {
        Decision d = decisionFor(run(List.of(invoice(10, "INV-2026-0042", "1250.00", "EUR")),
                List.of(payment(1, "ACME LTD.", "Payment INV-2026-0042", "1250.00", "EUR"))), 1);
        assertEquals(Outcome.AUTO_MATCH, d.outcome());
        assertEquals(Band.HIGH, d.band());
        assertEquals(1, d.allocations().size());
        assertEquals(Money.of("1250.00", "EUR"), d.allocations().get(0).invoiceAmount());
        assertTrue(d.reasonCodes().contains(REF_INVOICE_NO_EXACT));
        assertTrue(d.reasonCodes().contains(AMOUNT_EXACT));
        assertTrue(Money.zero(Money.of("0", "EUR").currency()).compareTo(d.creditRemaining()) == 0);
        assertFalse(d.evidence().isEmpty());
    }

    @Test
    void withoutReferenceOrRegisteredAccountExactAmountAndNameAreNotEnough() {
        Decision d = decisionFor(run(List.of(invoice(10, "INV-2026-0042", "1250.00", "EUR")),
                List.of(paymentNoAccount(1, "Acme Limited", "thanks", "1250.00", "EUR"))), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.allocations().isEmpty());
        assertTrue(d.reasonCodes().contains(BELOW_AUTO_THRESHOLD));
    }

    @Test
    void noReferenceButRegisteredAccountExactNameAmountAndDateAutoMatchesWhenUnique() {
        Decision d = decisionFor(run(List.of(invoice(10, "INV-2026-0042", "1250.00", "EUR")),
                List.of(payment(1, "Acme Limited", "thanks", "1250.00", "EUR"))), 1);
        assertEquals(Outcome.AUTO_MATCH, d.outcome());
        assertEquals(4, d.reasonCodes().stream().filter(c -> !c.equals(BELOW_AUTO_THRESHOLD)).count());
    }

    @Test
    void nameAloneNeverPosts() {
        Decision d = decisionFor(run(List.of(invoice(10, "INV-2026-0042", "999.00", "EUR")),
                List.of(paymentNoAccount(1, "Acme Limited", "", "10.00", "EUR"))), 1);
        assertFalse(d.outcome().posts());
    }

    @Test
    void twoIdenticalInvoicesWithoutReferenceAreAmbiguous() {
        Decision d = decisionFor(run(
                List.of(invoice(10, "INV-2026-0001", "500.00", "EUR"), invoice(11, "INV-2026-0002", "500.00", "EUR")),
                List.of(payment(1, "Acme Limited", "", "500.00", "EUR"))), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.reasonCodes().contains(AMBIGUOUS_CANDIDATES));
        assertTrue(d.allocations().isEmpty());
    }

    @Test
    void referenceBreaksTheTieBetweenIdenticalInvoices() {
        Decision d = decisionFor(run(
                List.of(invoice(10, "INV-2026-0001", "500.00", "EUR"), invoice(11, "INV-2026-0002", "500.00", "EUR")),
                List.of(payment(1, "Acme Limited", "INV-2026-0002", "500.00", "EUR"))), 1);
        assertEquals(Outcome.AUTO_MATCH, d.outcome());
        assertEquals(11L, d.primaryInvoiceId());
    }

    @Test
    void partialPaymentsAccumulateUntilInvoiceIsSettled() {
        List<Decision> ds = run(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(payment(1, "Acme Limited", "INV-2026-0042", "400.00", "EUR"),
                        payment(2, "Acme Limited", "INV-2026-0042", "600.00", "EUR")));
        Decision d1 = decisionFor(ds, 1), d2 = decisionFor(ds, 2);
        // processing order is deterministic; whichever is first is partial, the second settles exactly
        Set<Outcome> outcomes = EnumSet.of(d1.outcome(), d2.outcome());
        assertTrue(outcomes.contains(Outcome.PARTIAL_MATCH));
        assertTrue(outcomes.contains(Outcome.AUTO_MATCH));
        Money total = Money.zero(Money.of("0", "EUR").currency());
        for (Decision d : ds) for (Allocation a : d.allocations()) total = total.plus(a.invoiceAmount());
        assertEquals(Money.of("1000.00", "EUR"), total);
    }

    @Test
    void overpaymentSettlesInvoiceAndKeepsCredit() {
        Decision d = decisionFor(run(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(payment(1, "Acme Limited", "INV-2026-0042", "1200.00", "EUR"))), 1);
        assertEquals(Outcome.OVERPAYMENT, d.outcome());
        assertEquals(Money.of("1000.00", "EUR"), d.allocations().get(0).invoiceAmount());
        assertEquals(Money.of("200.00", "EUR"), d.creditRemaining());
    }

    @Test
    void sameInvoiceIsNeverAllocatedTwice() {
        List<Decision> ds = run(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(payment(1, "Acme Limited", "INV-2026-0042", "1000.00", "EUR"),
                        payment(2, "Acme Limited", "INV-2026-0042", "1000.00", "EUR")));
        int posted = 0;
        for (Decision d : ds) if (d.outcome().posts()) posted++;
        assertEquals(1, posted);
        for (Decision d : ds) {
            if (!d.outcome().posts()) assertEquals(Outcome.UNMATCHED, d.outcome()); // nothing left to allocate to
        }
    }

    @Test
    void differentCurrencyIsNeverMatchedByNumber() {
        Decision d = decisionFor(run(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(payment(1, "Acme Limited", "INV-2026-0042", "1000.00", "USD"))), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.reasonCodes().contains(CURRENCY_MISMATCH));
        assertTrue(d.allocations().isEmpty());
    }

    @Test
    void negativePaymentGoesToReview() {
        Decision d = decisionFor(run(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(payment(1, "Acme Limited", "REFUND", "-50.00", "EUR"))), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.reasonCodes().contains(NEGATIVE_AMOUNT));
    }

    @Test
    void similarButDifferentPayerNameWithoutOtherEvidenceDoesNotPost() {
        Decision d = decisionFor(run(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(paymentNoAccount(1, "Acme Holdings", "", "1000.00", "EUR"))), 1);
        assertFalse(d.outcome().posts());
    }

    @Test
    void decisionsAreIndependentOfInputOrder() {
        List<InvoiceView> inv = List.of(invoice(10, "INV-2026-0001", "100.00", "EUR"), invoice(11, "INV-2026-0002", "200.00", "EUR"),
                invoice(12, "INV-2026-0003", "300.00", "EUR"));
        List<PaymentView> pay = new ArrayList<>(List.of(payment(1, "Acme Limited", "INV-2026-0001", "100.00", "EUR"),
                payment(2, "Acme Limited", "INV-2026-0002", "150.00", "EUR"),
                payment(3, "Acme Limited", "", "300.00", "EUR")));
        Map<Long, Outcome> base = outcomes(run(inv, pay));
        for (int i = 0; i < 20; i++) {
            Collections.shuffle(pay, new Random(i));
            assertEquals(base, outcomes(run(inv, pay)));
        }
    }

    private static Map<Long, Outcome> outcomes(List<Decision> ds) {
        Map<Long, Outcome> m = new TreeMap<>();
        for (Decision d : ds) m.put(d.paymentId(), d.outcome());
        return m;
    }

    @Test
    void candidateCapIsReported() {
        List<InvoiceView> inv = new ArrayList<>();
        for (int i = 0; i < 30; i++) inv.add(invoice(100 + i, "INV-2026-" + (1000 + i), "10.00", "EUR"));
        RuleConfig capped = cfg.withCandidateCap(5);
        Decision d = decisionFor(engine.decide(unit(inv, List.of(payment(1, "Acme Limited", "", "10.00", "EUR"))), capped, FxRateProvider.NONE), 1);
        assertTrue(d.reasonCodes().contains(CANDIDATE_CAP_HIT));
        assertFalse(d.outcome().posts());
    }

    // ------------------------------------------------------------ multi invoice

    @Test
    void oneUniqueSubsetWithReferenceAutoMatchesSeveralInvoices() {
        List<InvoiceView> inv = List.of(invoice(10, "INV-2026-0001", "300.00", "EUR"), invoice(11, "INV-2026-0002", "700.00", "EUR"),
                invoice(12, "INV-2026-0003", "500.00", "EUR"));
        Decision d = decisionFor(run(inv, List.of(payment(1, "Acme Limited", "INV-2026-0001 and INV-2026-0002", "1000.00", "EUR"))), 1);
        assertEquals(Outcome.AUTO_MATCH, d.outcome());
        assertEquals(2, d.allocations().size());
        assertTrue(d.reasonCodes().contains(MULTI_INVOICE_SUBSET));
    }

    @Test
    void subsetWithoutReferenceIsOnlyProposed() {
        List<InvoiceView> inv = List.of(invoice(10, "INV-2026-0001", "300.00", "EUR"), invoice(11, "INV-2026-0002", "700.00", "EUR"));
        Decision d = decisionFor(run(inv, List.of(payment(1, "Acme Limited", "", "1000.00", "EUR"))), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.reasonCodes().contains(MULTI_INVOICE_PROPOSAL));
        assertTrue(d.allocations().isEmpty());
    }

    @Test
    void severalPossibleSubsetsAreAmbiguous() {
        List<InvoiceView> inv = List.of(invoice(10, "INV-2026-0001", "300.00", "EUR"), invoice(11, "INV-2026-0002", "700.00", "EUR"),
                invoice(12, "INV-2026-0003", "200.00", "EUR"), invoice(13, "INV-2026-0004", "800.00", "EUR"));
        Decision d = decisionFor(run(inv, List.of(payment(1, "Acme Limited", "", "1000.00", "EUR"))), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.reasonCodes().contains(MULTI_INVOICE_AMBIGUOUS));
    }

    @Test
    void multiInvoiceCanBeDisabled() {
        List<InvoiceView> inv = List.of(invoice(10, "INV-2026-0001", "300.00", "EUR"), invoice(11, "INV-2026-0002", "700.00", "EUR"));
        Decision d = decisionFor(engine.decide(unit(inv, List.of(payment(1, "Acme Limited", "INV-2026-0001 INV-2026-0002", "1000.00", "EUR"))),
                cfg.withMultiInvoice(false), FxRateProvider.NONE), 1);
        assertFalse(d.allocations().size() > 1);
    }

    // ------------------------------------------------------------ FX

    private static FxRateProvider usdToEur(String rate) {
        return (from, to, asOf) -> from.getCurrencyCode().equals("USD") && to.getCurrencyCode().equals("EUR")
                ? Optional.of(new FxRateProvider.Quote(77, new BigDecimal(rate), "TEST")) : Optional.empty();
    }

    @Test
    void crossCurrencyPaymentMatchesWithAuditableRate() {
        RuleConfig fx = cfg.withFx(true);
        Decision d = decisionFor(engine.decide(unit(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(payment(1, "Acme Limited", "INV-2026-0042", "1086.96", "USD"))), fx, usdToEur("0.92")), 1);
        assertEquals(Outcome.AUTO_MATCH, d.outcome());
        Allocation a = d.allocations().get(0);
        assertEquals(Money.of("1000.00", "EUR"), a.invoiceAmount());
        assertEquals(Money.of("1086.96", "USD"), a.paymentAmount());
        assertEquals(77L, a.fxRateId());
        assertTrue(d.reasonCodes().contains(FX_DIFFERENCE_WITHIN_TOLERANCE) || d.reasonCodes().contains(AMOUNT_FX_WITHIN_TOLERANCE));
    }

    @Test
    void missingRateGoesToReview() {
        Decision d = decisionFor(engine.decide(unit(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(payment(1, "Acme Limited", "INV-2026-0042", "1086.96", "USD"))), cfg.withFx(true), FxRateProvider.NONE), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.reasonCodes().contains(FX_RATE_MISSING));
    }

    @Test
    void crossCurrencyOverpaymentGoesToReview() {
        Decision d = decisionFor(engine.decide(unit(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(payment(1, "Acme Limited", "INV-2026-0042", "1300.00", "USD"))), cfg.withFx(true), usdToEur("0.92")), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.reasonCodes().contains(FX_OVERPAYMENT));
    }

    // ------------------------------------------------------------ conservation property

    @Test
    void randomWorkloadsNeverOverAllocate() {
        for (int seed = 0; seed < 300; seed++) {
            Random r = new Random(seed);
            List<InvoiceView> inv = new ArrayList<>();
            int n = 1 + r.nextInt(6);
            for (int i = 0; i < n; i++) inv.add(invoice(100 + i, "INV-2026-" + (1000 + i), (10 * (1 + r.nextInt(100))) + ".00", "EUR"));
            List<PaymentView> pay = new ArrayList<>();
            int m = 1 + r.nextInt(8);
            for (int i = 0; i < m; i++) {
                InvoiceView target = inv.get(r.nextInt(n));
                String amount = r.nextInt(3) == 0 ? target.outstanding().amount().toPlainString() : (5 * (1 + r.nextInt(300))) + ".00";
                String ref = r.nextBoolean() ? target.invoiceNo() : "";
                pay.add(payment(i + 1, "Acme Limited", ref, amount, "EUR"));
            }
            List<Decision> ds = run(inv, pay);
            Map<Long, Long> perInvoice = new HashMap<>();
            for (Decision d : ds) {
                long perPayment = 0;
                for (Allocation a : d.allocations()) {
                    perInvoice.merge(a.invoiceId(), a.invoiceAmount().minorUnits(), Long::sum);
                    perPayment += a.paymentAmount().minorUnits();
                }
                PaymentView p = pay.stream().filter(x -> x.id() == d.paymentId()).findFirst().orElseThrow();
                assertTrue(perPayment <= p.amount().minorUnits(), "payment over-allocated, seed " + seed);
            }
            for (InvoiceView iv : inv) {
                assertTrue(perInvoice.getOrDefault(iv.id(), 0L) <= iv.outstanding().minorUnits(), "invoice over-allocated, seed " + seed);
            }
        }
    }

    // ------------------------------------------------------------ regressions found by the evaluation harness

    @Test
    void paymentCoveringTwoNamedInvoicesIsNotAnOverpaymentOfTheFirst() {
        List<InvoiceView> inv = List.of(invoice(10, "INV-2026-0001", "300.00", "EUR"), invoice(11, "INV-2026-0002", "700.00", "EUR"));
        Decision d = decisionFor(run(inv, List.of(payment(1, "Acme Limited", "INV-2026-0001 + INV-2026-0002", "1000.00", "EUR"))), 1);
        assertEquals(Outcome.AUTO_MATCH, d.outcome());
        assertEquals(2, d.allocations().size());
    }

    @Test
    void overpaymentThatFitsOtherInvoicesButNamesOnlyOneIsSentToReview() {
        List<InvoiceView> inv = List.of(invoice(10, "INV-2026-0001", "300.00", "EUR"), invoice(11, "INV-2026-0002", "700.00", "EUR"));
        Decision d = decisionFor(run(inv, List.of(payment(1, "Acme Limited", "INV-2026-0001", "1000.00", "EUR"))), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome()); // ambiguous: overpayment or two invoices?
        assertTrue(d.reasonCodes().contains(MULTI_INVOICE_PROPOSAL));
        assertTrue(d.allocations().isEmpty());
    }

    @Test
    void crossCurrencyPartialPaymentIsNeverAutoPosted() {
        Decision d = decisionFor(engine.decide(unit(List.of(invoice(10, "INV-2026-0042", "1000.00", "EUR")),
                List.of(payment(1, "Acme Limited", "INV-2026-0042", "500.00", "USD"))), cfg.withFx(true), usdToEur("0.92")), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.reasonCodes().contains(FX_AMOUNT_MISMATCH));
    }

    @Test
    void referenceNamingOneInvoiceWhileAmountFitsAnotherIsConflictingEvidence() {
        List<InvoiceView> inv = List.of(invoice(10, "INV-2026-0332", "2854.69", "EUR"), invoice(11, "INV-2026-0335", "5000.00", "EUR"));
        Decision d = decisionFor(run(inv, List.of(paymentNoAccount(1, "Acme Limited", "INV-2026-0335", "2854.69", "EUR"))), 1);
        assertEquals(Outcome.REVIEW_REQUIRED, d.outcome());
        assertTrue(d.reasonCodes().contains(CONFLICTING_EVIDENCE));
    }

    @Test
    void sequentialInvoiceNumbersAreNotConfusedAsTypos() {
        List<InvoiceView> inv = List.of(invoice(10, "INV-2026-0001", "500.00", "EUR"), invoice(11, "INV-2026-0002", "500.00", "EUR"));
        Decision d = decisionFor(run(inv, List.of(payment(1, "Acme Limited", "INV-2026-0002", "500.00", "EUR"))), 1);
        assertEquals(Outcome.AUTO_MATCH, d.outcome());
        assertEquals(11L, d.primaryInvoiceId());
    }
}
