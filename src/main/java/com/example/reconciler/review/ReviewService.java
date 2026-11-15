package com.example.reconciler.review;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.model.Allocation;
import com.example.reconciler.engine.model.Band;
import com.example.reconciler.engine.model.Decision;
import com.example.reconciler.engine.model.Outcome;
import com.example.reconciler.ledger.AllocationConflictException;
import com.example.reconciler.ledger.AuditService;
import com.example.reconciler.ledger.PostingService;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Human resolution of review cases. A resolution is posted through the SAME PostingService as an engine decision (same
 * invariants, ledger, idempotency) but with decided_by = the user and no run. Every resolution is audited.
 */
@Service
public class ReviewService {

    public enum Action { APPROVE_CANDIDATE, REJECT, MANUAL_ALLOCATE }

    /** amount is a decimal string in the invoice currency; null/blank = "as much as the payment and the invoice allow". */
    public record AllocationRequest(long invoiceId, String amount) {}

    public record Resolution(Action action, Long invoiceId, List<AllocationRequest> allocations, String note) {}

    public static class CaseNotFound extends RuntimeException {
        public CaseNotFound(long id) { super("Review case " + id + " not found"); }
    }

    public static class CaseNotOpen extends RuntimeException {
        public CaseNotOpen(long id) { super("Review case " + id + " is already resolved"); }
    }

    private final JdbcTemplate jdbc;
    private final PostingService posting;
    private final AuditService audit;

    public ReviewService(JdbcTemplate jdbc, PostingService posting, AuditService audit) {
        this.jdbc = jdbc;
        this.posting = posting;
        this.audit = audit;
    }

    @Transactional
    public long resolve(long caseId, Resolution r, String user) {
        // lock the case row: two reviewers cannot resolve it at the same time
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT c.payment_id, c.status, d.primary_invoice_id FROM review_case c JOIN match_decision d ON d.id = c.decision_id "
                        + "WHERE c.id = ? FOR UPDATE OF c", caseId);
        if (rows.isEmpty()) throw new CaseNotFound(caseId);
        if (!"OPEN".equals(rows.get(0).get("status"))) throw new CaseNotOpen(caseId);
        long paymentId = ((Number) rows.get(0).get("payment_id")).longValue();
        Long suggested = rows.get(0).get("primary_invoice_id") == null ? null : ((Number) rows.get(0).get("primary_invoice_id")).longValue();

        Decision decision = switch (r.action()) {
            case REJECT -> manualDecision(paymentId, Outcome.UNMATCHED, List.of(), List.of("MANUAL_REJECTED"));
            case APPROVE_CANDIDATE -> {
                long invoiceId = r.invoiceId() != null ? r.invoiceId() : requireCandidate(suggested);
                yield allocationDecision(paymentId, List.of(new AllocationRequest(invoiceId, null)), "MANUAL_APPROVAL");
            }
            case MANUAL_ALLOCATE -> {
                if (r.allocations() == null || r.allocations().isEmpty()) throw new IllegalArgumentException("allocations are required");
                yield allocationDecision(paymentId, r.allocations(), "MANUAL_ALLOCATION");
            }
        };
        PostingService.Result result;
        try {
            result = posting.post(null, "review-" + caseId, decision, user);
        } catch (AllocationConflictException e) {
            throw new IllegalStateException("Allocation conflict: " + e.getMessage());
        }
        if (result.effective().outcome() == Outcome.REVIEW_REQUIRED && decision.outcome().posts()) {
            // PostingService downgraded it because the money was no longer available
            throw new IllegalStateException("The payment or invoice changed in the meantime (allocation conflict); nothing was posted");
        }
        if (result.skipped()) throw new IllegalStateException("The payment is no longer in a reconcilable state");
        jdbc.update("UPDATE review_case SET status = 'RESOLVED', resolved_at = now() WHERE id = ?", caseId);
        jdbc.update("INSERT INTO review_resolution (case_id, action, resolved_by, note, resolution_decision_id) VALUES (?,?,?,?,?)",
                caseId, r.action().name(), user, r.note(), result.decisionId() < 0 ? null : result.decisionId());
        audit.record(user, "REVIEW_RESOLVED", "review_case", caseId, null,
                Map.of("action", r.action().name(), "paymentId", Long.toString(paymentId), "outcome", result.effective().outcome().name()));
        return result.decisionId();
    }

    private Decision allocationDecision(long paymentId, List<AllocationRequest> requested, String reason) {
        Map<String, Object> pay = jdbc.queryForMap("SELECT currency, unallocated_minor FROM bank_transaction WHERE id = ?", paymentId);
        Currency payCcy = Currency.getInstance(((String) pay.get("currency")).trim());
        Money left = Money.ofMinor(((Number) pay.get("unallocated_minor")).longValue(), payCcy);
        Money startLeft = left;
        List<Allocation> allocations = new ArrayList<>();
        boolean partialInvoice = false;
        Set<Long> seen = new HashSet<>();
        for (AllocationRequest a : requested) {
            if (!seen.add(a.invoiceId())) throw new IllegalArgumentException("Invoice " + a.invoiceId() + " listed twice");
            Map<String, Object> inv = jdbc.queryForMap("SELECT currency, outstanding_minor, status FROM invoice WHERE id = ?", a.invoiceId());
            Currency invCcy = Currency.getInstance(((String) inv.get("currency")).trim());
            if (!invCcy.equals(payCcy)) throw new IllegalArgumentException("Manual allocation across currencies is not supported (invoice " + a.invoiceId() + ")");
            Money outstanding = Money.ofMinor(((Number) inv.get("outstanding_minor")).longValue(), invCcy);
            if (!outstanding.isPositive()) throw new IllegalArgumentException("Invoice " + a.invoiceId() + " has nothing outstanding");
            Money amount = a.amount() == null || a.amount().isBlank() ? left.min(outstanding) : Money.of(a.amount(), invCcy.getCurrencyCode());
            if (!amount.isPositive()) throw new IllegalArgumentException("Allocation amount must be positive");
            if (amount.compareTo(outstanding) > 0) throw new IllegalArgumentException("Amount exceeds outstanding of invoice " + a.invoiceId());
            if (amount.compareTo(left) > 0) throw new IllegalArgumentException("Allocations exceed the unallocated payment amount");
            if (amount.compareTo(outstanding) < 0) partialInvoice = true;
            left = left.minus(amount);
            allocations.add(new Allocation(paymentId, a.invoiceId(), amount, amount, null));
        }
        Outcome outcome = left.isPositive() ? Outcome.OVERPAYMENT : partialInvoice ? Outcome.PARTIAL_MATCH : Outcome.AUTO_MATCH;
        if (left.compareTo(startLeft) == 0) throw new IllegalArgumentException("Nothing to allocate");
        return new Decision(paymentId, outcome, 100, Band.HIGH, allocations.get(0).invoiceId(), List.of(reason), List.of(), allocations, left, 0);
    }

    private Decision manualDecision(long paymentId, Outcome outcome, List<Allocation> allocations, List<String> reasons) {
        Map<String, Object> pay = jdbc.queryForMap("SELECT currency, unallocated_minor FROM bank_transaction WHERE id = ?", paymentId);
        Money credit = Money.ofMinor(((Number) pay.get("unallocated_minor")).longValue(), Currency.getInstance(((String) pay.get("currency")).trim()));
        return new Decision(paymentId, outcome, 0, Band.LOW, null, reasons, List.of(), allocations, credit, 0);
    }

    private static long requireCandidate(Long suggested) {
        if (suggested == null) throw new IllegalArgumentException("This case has no candidate invoice to approve; use MANUAL_ALLOCATE or REJECT");
        return suggested;
    }
}
