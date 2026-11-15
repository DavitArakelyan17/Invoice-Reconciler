package com.example.reconciler.ledger;

import com.example.reconciler.common.FlatJson;
import com.example.reconciler.common.RunStats;
import com.example.reconciler.engine.model.Allocation;
import com.example.reconciler.engine.model.Decision;
import com.example.reconciler.engine.model.EvidenceItem;
import com.example.reconciler.engine.model.Outcome;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Posts a whole PAGE of engine decisions with set-based SQL (about a dozen statements per page instead of about ten per decision).
 *
 * Safety design: this is an optimisation of PostingService, not a second set of rules. The fast path runs inside a savepoint and
 * only accepts the plain case: every conditional UPDATE changed exactly the expected rows, no decision existed yet, every
 * generated key came back. On ANY deviation (a concurrent change, a replay after a crash, insufficient amount, a database
 * error) the savepoint is rolled back and the page is posted decision by decision through PostingService, which keeps the
 * detailed conflict handling (downgrade to REVIEW / ALLOCATION_CONFLICT). RunStats counts how often that happens.
 * Amounts are still protected by the same conditional "WHERE outstanding_minor >= amount" updates.
 */
@Service
public class PagePoster {

    private static final Logger log = LoggerFactory.getLogger(PagePoster.class);
    private static final ResultSetExtractor<List<long[]>> PAIRS = rs -> {
        List<long[]> out = new ArrayList<>();
        while (rs.next()) out.add(new long[] {rs.getLong(1), rs.getLong(2)});
        return out;
    };
    private static final ResultSetExtractor<List<Long>> IDS = rs -> {
        List<Long> out = new ArrayList<>();
        while (rs.next()) out.add(rs.getLong(1));
        return out;
    };
    private static final int CHUNK = 500;

    private static final class BulkFallback extends RuntimeException {
        BulkFallback(String m) {
            super(m, null, false, false);
        }
    }

    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager tm;
    private final PostingService slowPath;
    private final MeterRegistry metrics;
    private final RunStats stats;

    public PagePoster(JdbcTemplate jdbc, PlatformTransactionManager tm, PostingService slowPath, MeterRegistry metrics, RunStats stats) {
        this.jdbc = jdbc;
        this.tm = tm;
        this.slowPath = slowPath;
        this.metrics = metrics;
        this.stats = stats;
    }

    /** Must be called inside a transaction (the caller's page transaction). Engine decisions only (run id required). */
    public void postPage(long runId, String idemScope, List<Decision> decisions, String decidedBy) {
        if (decisions.isEmpty()) return;
        TransactionTemplate savepoint = new TransactionTemplate(tm);
        savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        try {
            savepoint.executeWithoutResult(status -> bulk(runId, idemScope, decisions, decidedBy));
            stats.bulkPages.increment();
        } catch (RuntimeException e) {
            stats.fallbackPages.increment();
            log.info("Bulk posting of a page ({} decisions) fell back to per-decision posting: {}", decisions.size(), e.getMessage());
            for (Decision d : decisions) {
                slowPath.post(runId, idemScope, d, decidedBy);
            }
        }
    }

    private void bulk(long runId, String scope, List<Decision> all, String by) {
        List<Decision> nonPosting = new ArrayList<>(), posting = new ArrayList<>();
        for (Decision d : all) {
            if (d.outcome().posts()) {
                if (d.allocations().isEmpty()) throw new BulkFallback("posting decision without allocations");
                posting.add(d);
            } else {
                nonPosting.add(d);
            }
        }

        // 1) payment and invoice state, guarded by conditional updates
        setNonPostingStatus(nonPosting, Outcome.REVIEW_REQUIRED, "REVIEW");
        setNonPostingStatus(nonPosting, null, "UNMATCHED");
        Map<Long, Long> payAmount = new LinkedHashMap<>(), invAmount = new LinkedHashMap<>();
        for (Decision d : posting) {
            for (Allocation a : d.allocations()) {
                payAmount.merge(a.paymentId(), a.paymentAmount().minorUnits(), Long::sum);
                invAmount.merge(a.invoiceId(), a.invoiceAmount().minorUnits(), Long::sum);
            }
        }
        List<long[]> payRows = new ArrayList<>(), invRows = new ArrayList<>();
        payAmount.forEach((id, amt) -> payRows.add(new long[] {id, amt}));
        invAmount.forEach((id, amt) -> invRows.add(new long[] {id, amt}));
        List<long[]> paid = valuesUpdate(
                "UPDATE bank_transaction b SET unallocated_minor = b.unallocated_minor - v.amt, "
                        + "status = CASE WHEN b.unallocated_minor - v.amt = 0 THEN 'MATCHED' ELSE 'PARTIALLY_ALLOCATED' END, version = b.version + 1 FROM (VALUES ",
                ") AS v(id, amt) WHERE b.id = v.id AND b.unallocated_minor >= v.amt "
                        + "AND b.status IN ('UNRECONCILED','UNMATCHED','REVIEW','PARTIALLY_ALLOCATED') RETURNING b.id, b.unallocated_minor",
                payRows);
        if (paid.size() != payRows.size()) throw new BulkFallback("payment state or amount changed");
        List<long[]> invoices = valuesUpdate(
                "UPDATE invoice i SET outstanding_minor = i.outstanding_minor - v.amt, "
                        + "status = CASE WHEN i.outstanding_minor - v.amt = 0 THEN 'PAID' ELSE 'PARTIALLY_PAID' END, version = i.version + 1 FROM (VALUES ",
                ") AS v(id, amt) WHERE i.id = v.id AND i.outstanding_minor >= v.amt AND i.status IN ('OPEN','PARTIALLY_PAID') "
                        + "RETURNING i.id, i.outstanding_minor",
                invRows);
        if (invoices.size() != invRows.size()) throw new BulkFallback("invoice closed or insufficient outstanding amount");
        Map<Long, Long> running = new HashMap<>(); // outstanding before the first allocation of this page; decremented per allocation below
        for (long[] r : invoices) running.put(r[0], r[1] + invAmount.get(r[0]));

        // 2) decisions
        Map<Long, Long> decisionByPayment = insertDecisions(runId, all, by);
        if (decisionByPayment.size() != all.size()) throw new BulkFallback("a decision already exists for this run");

        // 3) evidence
        List<Object[]> evidence = new ArrayList<>();
        for (Decision d : all) {
            long decisionId = decisionByPayment.get(d.paymentId());
            for (EvidenceItem e : d.evidence()) {
                evidence.add(new Object[] {decisionId, e.invoiceId(), e.ruleCode(), e.points(), FlatJson.write(e.detail())});
            }
        }
        multiInsert("INSERT INTO match_evidence (decision_id, invoice_id, rule_code, points, detail) VALUES ", "(?,?,?,?,?::jsonb)", "", evidence);

        // 4) allocations and ledger
        List<Object[]> allocRows = new ArrayList<>(); // decisionId, Allocation, key
        for (Decision d : posting) {
            long decisionId = decisionByPayment.get(d.paymentId());
            for (Allocation a : d.allocations()) {
                allocRows.add(new Object[] {decisionId, a, scope + ":" + a.paymentId() + ":" + a.invoiceId()});
            }
        }
        Map<String, Long> allocationIds = insertAllocations(allocRows);
        if (allocationIds.size() != allocRows.size()) throw new BulkFallback("allocation already posted or duplicated");
        List<Object[]> ledger = new ArrayList<>();
        for (Object[] row : allocRows) {
            Allocation a = (Allocation) row[1];
            long after = running.merge(a.invoiceId(), -a.invoiceAmount().minorUnits(), Long::sum);
            ledger.add(new Object[] {allocationIds.get((String) row[2]), a.invoiceAmount().minorUnits(), after, a.invoiceId(), (long) ledger.size()});
        }
        for (int from = 0; from < ledger.size(); from += CHUNK) {
            List<Object[]> part = ledger.subList(from, Math.min(ledger.size(), from + CHUNK));
            Integer written = ledgerInsert(part);
            if (written != part.size()) throw new BulkFallback("ledger entry not written");
        }

        // 5) review cases, 6) audit
        List<Object[]> reviews = new ArrayList<>(), audit = new ArrayList<>();
        for (Decision d : all) {
            long decisionId = decisionByPayment.get(d.paymentId());
            if (d.outcome() == Outcome.REVIEW_REQUIRED) reviews.add(new Object[] {decisionId, d.paymentId()});
            Map<String, String> payload = new LinkedHashMap<>();
            payload.put("paymentId", Long.toString(d.paymentId()));
            payload.put("outcome", d.outcome().name());
            payload.put("score", Integer.toString(d.score()));
            payload.put("reasons", String.join(",", d.reasonCodes()));
            payload.put("allocations", Integer.toString(d.allocations().size()));
            audit.add(new Object[] {by, "DECISION_RECORDED", "match_decision", decisionId, runId, FlatJson.write(payload)});
        }
        multiInsert("INSERT INTO review_case (decision_id, payment_id) VALUES ", "(?,?)", " ON CONFLICT DO NOTHING", reviews);
        multiInsert("INSERT INTO audit_event (actor, event_type, entity_type, entity_id, run_id, payload) VALUES ", "(?,?,?,?,?,?::jsonb)", "", audit);
        for (Decision d : all) {
            metrics.counter("recon.decisions", "outcome", d.outcome().name()).increment();
        }
    }

    /** Multi-row INSERT ... VALUES in chunks: one round trip per CHUNK rows. Values are Long/Integer/String or null. */
    private void multiInsert(String prefix, String rowSql, String suffix, List<Object[]> rows) {
        for (int from = 0; from < rows.size(); from += CHUNK) {
            List<Object[]> part = rows.subList(from, Math.min(rows.size(), from + CHUNK));
            String sql = prefix + String.join(",", Collections.nCopies(part.size(), rowSql)) + suffix;
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(sql);
                int i = 1;
                for (Object[] row : part) {
                    for (Object v : row) {
                        if (v == null) ps.setNull(i++, java.sql.Types.NULL); else ps.setObject(i++, v);
                    }
                }
                return ps;
            });
        }
    }

    /**
     * rows: allocationId, amountMinor, outstandingAfterMinor, invoiceId, ord. Returns the number of ledger rows written.
     * ORDER BY ord is essential: the ledger id order must equal the order in which the balances were computed, because the
     * invariant "last ledger entry of an invoice = its outstanding amount" reads the highest id. (A first version without it
     * let the join reorder rows and the invariant check caught it.)
     */
    private Integer ledgerInsert(List<Object[]> part) {
        String sql = "INSERT INTO ledger_entry (allocation_id, client_id, invoice_id, entry_type, amount_minor, currency, outstanding_after_minor) "
                + "SELECT v.aid, i.client_id, i.id, 'PAYMENT_APPLIED', v.amt, i.currency, v.after FROM (VALUES "
                + String.join(",", Collections.nCopies(part.size(), "(?::bigint,?::bigint,?::bigint,?::bigint,?::bigint)"))
                + ") AS v(aid, amt, after, inv, ord) JOIN invoice i ON i.id = v.inv ORDER BY v.ord";
        return jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql);
            int i = 1;
            for (Object[] row : part) {
                ps.setLong(i++, (Long) row[0]);
                ps.setLong(i++, (Long) row[1]);
                ps.setLong(i++, (Long) row[2]);
                ps.setLong(i++, (Long) row[3]);
                ps.setLong(i++, (Long) row[4]);
            }
            return ps;
        });
    }

    /** group: REVIEW_REQUIRED decisions when outcome != null, otherwise every other non-posting decision (UNMATCHED). */
    private void setNonPostingStatus(List<Decision> nonPosting, Outcome outcome, String status) {
        List<Long> ids = new ArrayList<>();
        for (Decision d : nonPosting) {
            boolean review = d.outcome() == Outcome.REVIEW_REQUIRED;
            if (outcome != null ? review : !review) ids.add(d.paymentId());
        }
        if (ids.isEmpty()) return;
        List<Long> updated = jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement("UPDATE bank_transaction SET status = ?, version = version + 1 "
                    + "WHERE id = ANY(?) AND status IN ('UNRECONCILED','UNMATCHED') RETURNING id");
            ps.setString(1, status);
            ps.setArray(2, con.createArrayOf("bigint", ids.toArray()));
            return ps;
        }, IDS);
        if (updated.size() != ids.size()) throw new BulkFallback("payment not in a reconcilable state");
    }

    private Map<Long, Long> insertDecisions(long runId, List<Decision> all, String by) {
        Map<Long, Long> out = new HashMap<>();
        for (int from = 0; from < all.size(); from += CHUNK) {
            List<Decision> part = all.subList(from, Math.min(all.size(), from + CHUNK));
            String sql = "INSERT INTO match_decision (run_id, payment_id, outcome, score, band, primary_invoice_id, reason_codes, "
                    + "credit_remaining_minor, runner_up_score, decided_by) VALUES "
                    + String.join(",", Collections.nCopies(part.size(), "(?,?,?,?,?,?,string_to_array(?, ','),?,?,?)"))
                    + " ON CONFLICT (run_id, payment_id) DO NOTHING RETURNING id, payment_id";
            List<long[]> rows = jdbc.query(con -> {
                PreparedStatement ps = con.prepareStatement(sql);
                int i = 1;
                for (Decision d : part) {
                    ps.setLong(i++, runId);
                    ps.setLong(i++, d.paymentId());
                    ps.setString(i++, d.outcome().name());
                    ps.setInt(i++, d.score());
                    ps.setString(i++, d.band().name());
                    PostingService.setLong(ps, i++, d.primaryInvoiceId());
                    ps.setString(i++, String.join(",", d.reasonCodes()));
                    ps.setLong(i++, d.creditRemaining().minorUnits());
                    ps.setInt(i++, d.runnerUpScore());
                    ps.setString(i++, by);
                }
                return ps;
            }, PAIRS);
            for (long[] r : rows) out.put(r[1], r[0]);
        }
        return out;
    }

    private Map<String, Long> insertAllocations(List<Object[]> rows) {
        Map<String, Long> out = new HashMap<>();
        for (int from = 0; from < rows.size(); from += CHUNK) {
            List<Object[]> part = rows.subList(from, Math.min(rows.size(), from + CHUNK));
            String sql = "INSERT INTO allocation (decision_id, payment_id, invoice_id, payment_currency, invoice_currency, "
                    + "payment_amount_minor, invoice_amount_minor, fx_rate_id, idempotency_key) VALUES "
                    + String.join(",", Collections.nCopies(part.size(), "(?,?,?,?,?,?,?,?,?)"))
                    + " ON CONFLICT (idempotency_key) DO NOTHING RETURNING id, idempotency_key";
            jdbc.query(con -> {
                PreparedStatement ps = con.prepareStatement(sql);
                int i = 1;
                for (Object[] row : part) {
                    Allocation a = (Allocation) row[1];
                    ps.setLong(i++, (Long) row[0]);
                    ps.setLong(i++, a.paymentId());
                    ps.setLong(i++, a.invoiceId());
                    ps.setString(i++, a.paymentAmount().currency().getCurrencyCode());
                    ps.setString(i++, a.invoiceAmount().currency().getCurrencyCode());
                    ps.setLong(i++, a.paymentAmount().minorUnits());
                    ps.setLong(i++, a.invoiceAmount().minorUnits());
                    PostingService.setLong(ps, i++, a.fxRateId());
                    ps.setString(i++, (String) row[2]);
                }
                return ps;
            }, (ResultSetExtractor<Void>) rs -> {
                while (rs.next()) out.put(rs.getString(2), rs.getLong(1));
                return null;
            });
        }
        return out;
    }

    /** UPDATE ... FROM (VALUES (id, amount), ...) executed in chunks; returns the (id, second column) pairs of the RETURNING clause. */
    private List<long[]> valuesUpdate(String prefix, String suffix, List<long[]> rows) {
        List<long[]> out = new ArrayList<>();
        for (int from = 0; from < rows.size(); from += CHUNK) {
            List<long[]> part = rows.subList(from, Math.min(rows.size(), from + CHUNK));
            String sql = prefix + String.join(",", Collections.nCopies(part.size(), "(?::bigint,?::bigint)")) + suffix;
            out.addAll(jdbc.query(con -> {
                PreparedStatement ps = con.prepareStatement(sql);
                int i = 1;
                for (long[] r : part) {
                    ps.setLong(i++, r[0]);
                    ps.setLong(i++, r[1]);
                }
                return ps;
            }, PAIRS));
        }
        return out;
    }
}
