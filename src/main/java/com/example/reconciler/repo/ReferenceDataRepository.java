package com.example.reconciler.repo;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.model.ClientView;
import com.example.reconciler.engine.model.InvoiceView;
import com.example.reconciler.engine.model.PaymentView;
import com.example.reconciler.engine.model.WorkUnit;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Bulk, set-based reads for the batch job: a handful of queries per page of clients, never one query per payment. */
@Repository
public class ReferenceDataRepository {

    private static final String PAYMENT_COLUMNS =
            "p.id, p.client_id, p.payer_account, p.payer_name, p.reference_text, p.value_date, p.currency, p.amount_minor, p.unallocated_minor";

    private final NamedParameterJdbcTemplate jdbc;

    public ReferenceDataRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final RowMapper<PaymentView> PAYMENT = (rs, n) -> mapPayment(rs);
    private static final RowMapper<InvoiceView> INVOICE = (rs, n) -> {
        Currency c = Currency.getInstance(rs.getString("currency").trim());
        return new InvoiceView(rs.getLong("id"), rs.getLong("client_id"), rs.getString("invoice_no"),
                rs.getDate("issue_date").toLocalDate(), rs.getDate("due_date").toLocalDate(),
                Money.ofMinor(rs.getLong("original_minor"), c), Money.ofMinor(rs.getLong("outstanding_minor"), c));
    };

    private static PaymentView mapPayment(ResultSet rs) throws SQLException {
        Currency c = Currency.getInstance(rs.getString("currency").trim());
        long clientId = rs.getLong("client_id");
        Long client = rs.wasNull() ? null : clientId;
        return new PaymentView(rs.getLong("id"), client, rs.getString("payer_account"), rs.getString("payer_name"),
                rs.getString("reference_text"), rs.getDate("value_date").toLocalDate(),
                Money.ofMinor(rs.getLong("amount_minor"), c), Money.ofMinor(rs.getLong("unallocated_minor"), c));
    }

    // ------------------------------------------------------------------ step 1: client resolution

    public List<ClientView> loadAllClients() {
        Map<Long, ClientView> byId = new LinkedHashMap<>();
        Map<Long, List<String>> aliases = new HashMap<>();
        Map<Long, Set<String>> accounts = new HashMap<>();
        jdbc.query("SELECT client_id, alias FROM client_alias", rs -> {
            aliases.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
        });
        jdbc.query("SELECT client_id, account FROM client_bank_account", rs -> {
            accounts.computeIfAbsent(rs.getLong(1), k -> new HashSet<>()).add(rs.getString(2));
        });
        jdbc.query("SELECT id, legal_name FROM client ORDER BY id", rs -> {
            long id = rs.getLong(1);
            byId.put(id, new ClientView(id, rs.getString(2), aliases.getOrDefault(id, List.of()), accounts.getOrDefault(id, Set.of())));
        });
        return new ArrayList<>(byId.values());
    }

    public List<InvoiceView> loadAllOpenInvoices() {
        return jdbc.getJdbcOperations().query(
                "SELECT id, client_id, invoice_no, issue_date, due_date, currency, original_minor, outstanding_minor "
                        + "FROM invoice WHERE status IN ('OPEN','PARTIALLY_PAID')", INVOICE);
    }

    /** Payments without a client yet, not yet decided in this run, ordered by id for keyset paging (restart-safe). */
    public List<PaymentView> unresolvedPayments(long runId, long afterId, int limit) {
        return jdbc.query("SELECT " + PAYMENT_COLUMNS + " FROM bank_transaction p WHERE p.id > :after AND p.client_id IS NULL "
                        + "AND p.status IN ('UNRECONCILED','UNMATCHED') AND p.amount_minor <> 0 "
                        + "AND NOT EXISTS (SELECT 1 FROM match_decision d WHERE d.run_id = :run AND d.payment_id = p.id) "
                        + "ORDER BY p.id LIMIT :lim",
                new MapSqlParameterSource("after", afterId).addValue("run", runId).addValue("lim", limit), PAYMENT);
    }

    // ------------------------------------------------------------------ step 2: per-client work units

    public List<Long> clientIdsWithWork(long runId, long afterClientId, int limit) {
        return jdbc.queryForList("SELECT DISTINCT p.client_id FROM bank_transaction p WHERE p.client_id > :after "
                        + "AND p.status IN ('UNRECONCILED','UNMATCHED') "
                        + "AND NOT EXISTS (SELECT 1 FROM match_decision d WHERE d.run_id = :run AND d.payment_id = p.id) "
                        + "ORDER BY p.client_id LIMIT :lim",
                new MapSqlParameterSource("after", afterClientId).addValue("run", runId).addValue("lim", limit), Long.class);
    }

    public List<WorkUnit> loadWorkUnits(long runId, List<Long> clientIds) {
        if (clientIds.isEmpty()) return List.of();
        MapSqlParameterSource ids = new MapSqlParameterSource("ids", clientIds).addValue("run", runId);
        Map<Long, List<String>> aliases = new HashMap<>();
        Map<Long, Set<String>> accounts = new HashMap<>();
        Map<Long, List<InvoiceView>> invoices = new HashMap<>();
        Map<Long, List<PaymentView>> payments = new HashMap<>();
        jdbc.query("SELECT client_id, alias FROM client_alias WHERE client_id IN (:ids)", ids,
                rs -> { aliases.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2)); });
        jdbc.query("SELECT client_id, account FROM client_bank_account WHERE client_id IN (:ids)", ids,
                rs -> { accounts.computeIfAbsent(rs.getLong(1), k -> new HashSet<>()).add(rs.getString(2)); });
        for (InvoiceView i : jdbc.query("SELECT id, client_id, invoice_no, issue_date, due_date, currency, original_minor, outstanding_minor "
                + "FROM invoice WHERE client_id IN (:ids) AND status IN ('OPEN','PARTIALLY_PAID') ORDER BY id", ids, INVOICE)) {
            invoices.computeIfAbsent(i.clientId(), k -> new ArrayList<>()).add(i);
        }
        for (PaymentView p : jdbc.query("SELECT " + PAYMENT_COLUMNS + " FROM bank_transaction p WHERE p.client_id IN (:ids) "
                + "AND p.status IN ('UNRECONCILED','UNMATCHED') "
                + "AND NOT EXISTS (SELECT 1 FROM match_decision d WHERE d.run_id = :run AND d.payment_id = p.id) ORDER BY p.id", ids, PAYMENT)) {
            payments.computeIfAbsent(p.clientId(), k -> new ArrayList<>()).add(p);
        }
        List<WorkUnit> out = new ArrayList<>();
        Map<Long, String> names = new HashMap<>();
        jdbc.query("SELECT id, legal_name FROM client WHERE id IN (:ids)", ids, rs -> { names.put(rs.getLong(1), rs.getString(2)); });
        for (long id : clientIds) {
            if (!payments.containsKey(id)) continue;
            ClientView c = new ClientView(id, names.getOrDefault(id, ""), aliases.getOrDefault(id, List.of()), accounts.getOrDefault(id, Set.of()));
            out.add(new WorkUnit(c, invoices.getOrDefault(id, List.of()), payments.get(id)));
        }
        return out;
    }
}
