package com.example.reconciler.api;

import com.example.reconciler.common.FlatJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Read models for the REST API. Dates/timestamps are cast to text in SQL; money columns (*_minor) also get a decimal-string twin. */
@Repository
public class QueryRepository {

    private final JdbcTemplate jdbc;

    public QueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static int limit(Integer requested) {
        return requested == null ? 100 : Math.max(1, Math.min(1000, requested));
    }

    public List<Map<String, Object>> clients(Integer limit) {
        return rows("SELECT c.id, c.code, c.legal_name, (SELECT count(*) FROM invoice i WHERE i.client_id = c.id) AS invoices FROM client c ORDER BY c.id LIMIT ?", limit(limit));
    }

    public List<Map<String, Object>> invoices(Long clientId, String status, Integer limit) {
        return rows("SELECT id, client_id, invoice_no, issue_date::text, due_date::text, currency, original_minor, outstanding_minor, status FROM invoice "
                + "WHERE (?::bigint IS NULL OR client_id = ?) AND (?::text IS NULL OR status = ?) ORDER BY id LIMIT ?",
                clientId, clientId, status, status, limit(limit));
    }

    public Map<String, Object> importBatch(long id) {
        return one(rows("SELECT id, source_file_name, imported_at::text, total_rows, accepted_rows, rejected_rows, duplicate_rows FROM bank_import_batch WHERE id = ?", id), "Import batch " + id);
    }

    public List<Map<String, Object>> importRejects(long batchId) {
        return rows("SELECT line_no, parse_status, reject_reason, raw_line FROM bank_transaction_staging WHERE batch_id = ? AND parse_status <> 'ACCEPTED' ORDER BY line_no LIMIT 1000", batchId);
    }

    public Map<String, Object> run(long id) {
        return one(rows("SELECT id, scope_key, rule_config_id, status, requested_by, started_at::text, finished_at::text, payments_total, auto_count, review_count, "
                + "unmatched_count, invariants_ok, message, EXTRACT(EPOCH FROM (COALESCE(finished_at, now()) - started_at)) AS duration_seconds "
                + "FROM reconciliation_run WHERE id = ?", id), "Run " + id);
    }

    public List<Map<String, Object>> runs(Integer limit) {
        return rows("SELECT id, scope_key, status, requested_by, started_at::text, finished_at::text, payments_total, auto_count, review_count, unmatched_count, "
                + "invariants_ok, EXTRACT(EPOCH FROM (COALESCE(finished_at, now()) - started_at)) AS duration_seconds FROM reconciliation_run ORDER BY id DESC LIMIT ?", limit(limit));
    }

    public Map<String, Object> summary() {
        return rows("SELECT (SELECT count(*) FROM client) AS clients, "
                + "(SELECT count(*) FROM invoice WHERE status IN ('OPEN','PARTIALLY_PAID')) AS open_invoices, "
                + "(SELECT count(*) FROM invoice WHERE status = 'PAID') AS paid_invoices, "
                + "(SELECT count(*) FROM bank_transaction) AS payments, "
                + "(SELECT count(*) FROM bank_transaction WHERE status = 'MATCHED') AS matched_payments, "
                + "(SELECT count(*) FROM bank_transaction WHERE status = 'UNRECONCILED') AS unreconciled_payments, "
                + "(SELECT count(*) FROM review_case WHERE status = 'OPEN') AS open_review_cases, "
                + "(SELECT count(*) FROM allocation) AS allocations, "
                + "(SELECT COALESCE(max(id), 0) FROM reconciliation_run) AS latest_run_id").get(0);
    }

    public List<Map<String, Object>> runOutcomeCounts(long runId) {
        return rows("SELECT outcome, count(*) AS n FROM match_decision WHERE run_id = ? GROUP BY outcome ORDER BY outcome", runId);
    }

    public List<Map<String, Object>> decisions(Long runId, String outcome, Integer limit) {
        List<Map<String, Object>> out = rows("SELECT id, run_id, payment_id, outcome, score, band, primary_invoice_id, array_to_string(reason_codes, ',') AS reason_codes, "
                + "credit_remaining_minor, runner_up_score, decided_by, created_at::text, "
                + "(SELECT currency FROM bank_transaction p WHERE p.id = d.payment_id) AS currency FROM match_decision d "
                + "WHERE (?::bigint IS NULL OR run_id = ?) AND (?::text IS NULL OR outcome = ?) ORDER BY id LIMIT ?",
                runId, runId, outcome, outcome, limit(limit));
        out.forEach(QueryRepository::splitReasons);
        return out;
    }

    public Map<String, Object> decision(long id) {
        Map<String, Object> d = one(decisions0(id), "Decision " + id);
        splitReasons(d);
        d.put("evidence", rows("SELECT invoice_id, rule_code, points, detail::text AS detail FROM match_evidence WHERE decision_id = ? ORDER BY invoice_id, id", id)
                .stream().peek(r -> r.put("detail", FlatJson.parse((String) r.get("detail")))).toList());
        d.put("allocations", rows("SELECT id, invoice_id, payment_currency, invoice_currency, payment_amount_minor, invoice_amount_minor, fx_rate_id FROM allocation WHERE decision_id = ? ORDER BY id", id));
        return d;
    }

    private List<Map<String, Object>> decisions0(long id) {
        return rows("SELECT id, run_id, payment_id, outcome, score, band, primary_invoice_id, array_to_string(reason_codes, ',') AS reason_codes, "
                + "credit_remaining_minor, runner_up_score, decided_by, created_at::text, "
                + "(SELECT currency FROM bank_transaction p WHERE p.id = d.payment_id) AS currency FROM match_decision d WHERE id = ?", id);
    }

    public List<Map<String, Object>> reviewCases(String status, Integer limit) {
        List<Map<String, Object>> out = rows("SELECT c.id, c.status, c.created_at::text, c.resolved_at::text, c.payment_id, p.payer_name, p.reference_text, p.currency, "
                + "p.amount_minor, p.unallocated_minor, d.id AS decision_id, d.score, d.primary_invoice_id, array_to_string(d.reason_codes, ',') AS reason_codes "
                + "FROM review_case c JOIN match_decision d ON d.id = c.decision_id JOIN bank_transaction p ON p.id = c.payment_id "
                + "WHERE (?::text IS NULL OR c.status = ?) ORDER BY c.id LIMIT ?", status, status, limit(limit));
        out.forEach(QueryRepository::splitReasons);
        return out;
    }

    public Map<String, Object> balance(long clientId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clientId", clientId);
        out.put("balances", rows("SELECT currency, outstanding_minor, credit_minor FROM v_client_balance WHERE client_id = ? ORDER BY currency", clientId));
        out.put("openInvoices", rows("SELECT id, invoice_no, due_date::text, currency, original_minor, outstanding_minor, status FROM invoice "
                + "WHERE client_id = ? AND status IN ('OPEN','PARTIALLY_PAID') ORDER BY id LIMIT 1000", clientId));
        return out;
    }

    public List<Map<String, Object>> invoiceLedger(long invoiceId) {
        return rows("SELECT id, allocation_id, entry_type, amount_minor, currency, outstanding_after_minor, created_at::text FROM ledger_entry WHERE invoice_id = ? ORDER BY id", invoiceId);
    }

    public List<Map<String, Object>> audit(String entityType, Long entityId, Long runId, Integer limit) {
        return rows("SELECT id, ts::text, actor, event_type, entity_type, entity_id, run_id, payload::text AS payload FROM audit_event "
                + "WHERE (?::text IS NULL OR entity_type = ?) AND (?::bigint IS NULL OR entity_id = ?) AND (?::bigint IS NULL OR run_id = ?) "
                + "ORDER BY id DESC LIMIT ?", entityType, entityType, entityId, entityId, runId, runId, limit(limit))
                .stream().peek(r -> r.put("payload", FlatJson.parse((String) r.get("payload")))).toList();
    }

    public List<Map<String, Object>> ruleConfigs() {
        return rows("SELECT id, created_at::text, created_by, description, auto_threshold, review_threshold, margin, candidate_cap, due_grace_days, name_fuzzy_min::float8 AS name_fuzzy_min, "
                + "multi_invoice_enabled, multi_invoice_max, fx_enabled, fx_tolerance_bps FROM rule_config_version ORDER BY id");
    }

    // ------------------------------------------------------------------ helpers

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> raw : jdbc.queryForList(sql, args)) {
            Map<String, Object> row = new LinkedHashMap<>(raw);
            for (Map.Entry<String, Object> e : raw.entrySet()) {
                if (e.getKey().endsWith("_minor") && e.getValue() instanceof Number n) {
                    String ccy = currencyOf(raw, e.getKey());
                    if (ccy != null) {
                        row.put(e.getKey().substring(0, e.getKey().length() - "_minor".length()), formatMinor(n.longValue(), ccy));
                    }
                }
            }
            out.add(row);
        }
        return out;
    }

    private static String currencyOf(Map<String, Object> row, String key) {
        for (String k : new String[] {"currency", key.startsWith("payment") ? "payment_currency" : key.startsWith("invoice") ? "invoice_currency" : "currency"}) {
            Object v = row.get(k);
            if (v != null) return v.toString().trim();
        }
        return null;
    }

    static String formatMinor(long minor, String currency) {
        return com.example.reconciler.common.Money.ofMinor(minor, java.util.Currency.getInstance(currency)).amount().toPlainString();
    }

    private static Map<String, Object> one(List<Map<String, Object>> rows, String what) {
        if (rows.isEmpty()) throw new java.util.NoSuchElementException(what + " not found");
        return rows.get(0);
    }

    private static void splitReasons(Map<String, Object> row) {
        Object v = row.get("reason_codes");
        row.put("reason_codes", v == null || v.toString().isEmpty() ? List.of() : List.of(v.toString().split(",")));
    }
}
