package com.example.reconciler.ledger;

import static com.example.reconciler.engine.model.RuleCodes.ALLOCATION_CONFLICT;

import com.example.reconciler.common.FlatJson;
import com.example.reconciler.common.Money;
import com.example.reconciler.engine.model.Allocation;
import com.example.reconciler.engine.model.Decision;
import com.example.reconciler.engine.model.EvidenceItem;
import com.example.reconciler.engine.model.Outcome;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The ONLY place where financial state changes. One call = one decision = one savepoint:
 *   1. insert the decision (UNIQUE(run, payment) makes a replay a no-op),
 *   2. insert its evidence,
 *   3. for each allocation: insert allocation (UNIQUE idempotency key) -> conditional UPDATE of payment -> conditional UPDATE of
 *      invoice -> append ledger entry,
 *   4. audit event.
 * "Conditional UPDATE" = "... WHERE outstanding >= :amount": if another run/user consumed the money first, 0 rows are changed,
 * the savepoint is rolled back and the decision is re-recorded as REVIEW_REQUIRED / ALLOCATION_CONFLICT. Money can never be
 * allocated twice, and no read-then-write race exists.
 */
@Service
public class PostingService {

    /** result.duplicate = the decision already existed (replay after restart/retry): nothing was changed. */
    public record Result(long decisionId, Decision effective, boolean duplicate, boolean skipped) {}

    private static final ResultSetExtractor<Long> FIRST_LONG = rs -> rs.next() ? rs.getLong(1) : null;
    private static final String ENGINE_FROM = "('UNRECONCILED','UNMATCHED')";
    private static final String MANUAL_FROM = "('UNRECONCILED','UNMATCHED','REVIEW')";

    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager tm;
    private final AuditService audit;
    private final MeterRegistry metrics;

    public PostingService(JdbcTemplate jdbc, PlatformTransactionManager tm, AuditService audit, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tm = tm;
        this.audit = audit;
        this.metrics = metrics;
    }

    /**
     * @param runId        run this decision belongs to, or null for a manual (review) decision
     * @param idemScope    unique scope text for allocation idempotency keys, e.g. "run-17" or "review-5"
     * @param decidedBy    "ENGINE" or a user name
     */
    public Result post(Long runId, String idemScope, Decision decision, String decidedBy) {
        TransactionTemplate savepoint = new TransactionTemplate(tm);
        savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED); // joins the caller's tx via a savepoint
        try {
            return savepoint.execute(status -> doPost(runId, idemScope, decision, decidedBy));
        } catch (AllocationConflictException e) {
            metrics.counter("recon.allocation.conflicts").increment();
            List<String> reasons = new ArrayList<>(decision.reasonCodes());
            reasons.add(ALLOCATION_CONFLICT);
            Money full = decision.creditRemaining();
            for (Allocation a : decision.allocations()) {
                full = full.plus(a.paymentAmount());
            }
            Decision downgraded = decision.downgradedToReview(reasons, full);
            try {
                return savepoint.execute(status -> doPost(runId, idemScope, downgraded, decidedBy));
            } catch (PaymentStateException inner) {
                return new Result(-1, decision, false, true);
            }
        } catch (PaymentStateException e) {
            return new Result(-1, decision, false, true);
        }
    }

    private Result doPost(Long runId, String idemScope, Decision d, String decidedBy) {
        Long decisionId = jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO match_decision (run_id, payment_id, outcome, score, band, primary_invoice_id, reason_codes, "
                            + "credit_remaining_minor, runner_up_score, decided_by) VALUES (?,?,?,?,?,?,string_to_array(?, ','),?,?,?) "
                            + "ON CONFLICT (run_id, payment_id) DO NOTHING RETURNING id");
            setLong(ps, 1, runId);
            ps.setLong(2, d.paymentId());
            ps.setString(3, d.outcome().name());
            ps.setInt(4, d.score());
            ps.setString(5, d.band().name());
            setLong(ps, 6, d.primaryInvoiceId());
            ps.setString(7, String.join(",", d.reasonCodes()));
            ps.setLong(8, d.creditRemaining().minorUnits());
            ps.setInt(9, d.runnerUpScore());
            ps.setString(10, decidedBy);
            return ps;
        }, FIRST_LONG);
        if (decisionId == null) {
            return new Result(-1, d, true, false); // already decided in this run: idempotent replay
        }
        insertEvidence(decisionId, d.evidence());

        if (d.outcome().posts()) {
            for (Allocation a : d.allocations()) {
                applyAllocation(decisionId, idemScope, a);
            }
        } else {
            markNonPosting(runId, d);
            if (d.outcome() == Outcome.REVIEW_REQUIRED) {
                jdbc.update("INSERT INTO review_case (decision_id, payment_id) VALUES (?,?) ON CONFLICT DO NOTHING", decisionId, d.paymentId());
            }
        }
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("paymentId", Long.toString(d.paymentId()));
        payload.put("outcome", d.outcome().name());
        payload.put("score", Integer.toString(d.score()));
        payload.put("reasons", String.join(",", d.reasonCodes()));
        payload.put("allocations", Integer.toString(d.allocations().size()));
        audit.record(decidedBy, "DECISION_RECORDED", "match_decision", decisionId, runId, payload);
        metrics.counter("recon.decisions", "outcome", d.outcome().name()).increment();
        return new Result(decisionId, d, false, false);
    }

    private void insertEvidence(long decisionId, List<EvidenceItem> evidence) {
        if (evidence.isEmpty()) return;
        List<Object[]> rows = new ArrayList<>();
        for (EvidenceItem e : evidence) {
            rows.add(new Object[] {decisionId, e.invoiceId(), e.ruleCode(), e.points(), FlatJson.write(e.detail())});
        }
        jdbc.batchUpdate("INSERT INTO match_evidence (decision_id, invoice_id, rule_code, points, detail) VALUES (?,?,?,?,?::jsonb)", rows);
    }

    private void applyAllocation(long decisionId, String idemScope, Allocation a) {
        String key = idemScope + ":" + a.paymentId() + ":" + a.invoiceId();
        Long allocationId = jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO allocation (decision_id, payment_id, invoice_id, payment_currency, invoice_currency, "
                            + "payment_amount_minor, invoice_amount_minor, fx_rate_id, idempotency_key) VALUES (?,?,?,?,?,?,?,?,?) "
                            + "ON CONFLICT (idempotency_key) DO NOTHING RETURNING id");
            ps.setLong(1, decisionId);
            ps.setLong(2, a.paymentId());
            ps.setLong(3, a.invoiceId());
            ps.setString(4, a.paymentAmount().currency().getCurrencyCode());
            ps.setString(5, a.invoiceAmount().currency().getCurrencyCode());
            ps.setLong(6, a.paymentAmount().minorUnits());
            ps.setLong(7, a.invoiceAmount().minorUnits());
            setLong(ps, 8, a.fxRateId());
            ps.setString(9, key);
            return ps;
        }, FIRST_LONG);
        if (allocationId == null) {
            return; // this exact allocation was already posted
        }
        long payMinor = a.paymentAmount().minorUnits();
        int payRows = jdbc.update("UPDATE bank_transaction SET unallocated_minor = unallocated_minor - ?, "
                        + "status = CASE WHEN unallocated_minor - ? = 0 THEN 'MATCHED' ELSE 'PARTIALLY_ALLOCATED' END, version = version + 1 "
                        + "WHERE id = ? AND unallocated_minor >= ? AND status IN ('UNRECONCILED','UNMATCHED','REVIEW','PARTIALLY_ALLOCATED')",
                payMinor, payMinor, a.paymentId(), payMinor);
        if (payRows == 0) {
            throw new AllocationConflictException("Payment " + a.paymentId() + " has insufficient unallocated amount or changed state");
        }
        long invMinor = a.invoiceAmount().minorUnits();
        Long outstandingAfter = jdbc.query(
                "UPDATE invoice SET outstanding_minor = outstanding_minor - ?, "
                        + "status = CASE WHEN outstanding_minor - ? = 0 THEN 'PAID' ELSE 'PARTIALLY_PAID' END, version = version + 1 "
                        + "WHERE id = ? AND outstanding_minor >= ? AND status IN ('OPEN','PARTIALLY_PAID') RETURNING outstanding_minor",
                FIRST_LONG, invMinor, invMinor, a.invoiceId(), invMinor);
        if (outstandingAfter == null) {
            throw new AllocationConflictException("Invoice " + a.invoiceId() + " has insufficient outstanding amount or is closed");
        }
        jdbc.update("INSERT INTO ledger_entry (allocation_id, client_id, invoice_id, entry_type, amount_minor, currency, outstanding_after_minor) "
                + "SELECT ?, i.client_id, i.id, 'PAYMENT_APPLIED', ?, i.currency, ? FROM invoice i WHERE i.id = ?",
                allocationId, invMinor, outstandingAfter, a.invoiceId());
    }

    private void markNonPosting(Long runId, Decision d) {
        String from = runId == null ? MANUAL_FROM : ENGINE_FROM;
        String newStatus = d.outcome() == Outcome.REVIEW_REQUIRED ? "REVIEW" : "UNMATCHED";
        int rows = jdbc.update("UPDATE bank_transaction SET status = ?, version = version + 1 WHERE id = ? AND status IN " + from,
                newStatus, d.paymentId());
        if (rows == 0) {
            throw new PaymentStateException("Payment " + d.paymentId() + " is not in a reconcilable state");
        }
    }

    // ------------------------------------------------------------------ JDBC helper

    public static void setLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) ps.setNull(index, Types.BIGINT); else ps.setLong(index, value);
    }
}
