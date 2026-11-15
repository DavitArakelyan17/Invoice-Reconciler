package com.example.reconciler.bench;

import com.example.reconciler.engine.model.ClientView;
import com.example.reconciler.engine.model.InvoiceView;
import com.example.reconciler.engine.model.PaymentView;
import com.example.reconciler.imports.BankCsvParser;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** Loads a synthetic {@link Dataset} straight into an EMPTY database with explicit ids (benchmark and demo data). */
public final class DatasetLoader {

    private final JdbcTemplate jdbc;

    public DatasetLoader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void load(Dataset ds) {
        long batch = jdbc.queryForObject("INSERT INTO bank_import_batch (source_file_name, file_sha256) VALUES ('benchmark', md5(random()::text) || md5(random()::text)) RETURNING id", Long.class);
        jdbc.batchUpdate("INSERT INTO client (id, code, legal_name) VALUES (?,?,?)", ds.clients().stream().map(c -> new Object[] {c.id(), "B" + c.id(), c.name()}).toList());
        List<Object[] > aliases = new ArrayList<>(), accounts = new ArrayList<>();
        for (ClientView c : ds.clients()) {
            for (String a : c.aliases()) aliases.add(new Object[] {c.id(), a});
            for (String acc : c.bankAccounts()) accounts.add(new Object[] {c.id(), acc});
        }
        jdbc.batchUpdate("INSERT INTO client_alias (client_id, alias) VALUES (?,?) ON CONFLICT DO NOTHING", aliases);
        jdbc.batchUpdate("INSERT INTO client_bank_account (client_id, account) VALUES (?,?) ON CONFLICT DO NOTHING", accounts);
        List<Object[]> inv = new ArrayList<>();
        for (InvoiceView i : ds.invoices()) {
            inv.add(new Object[] {i.id(), i.clientId(), i.invoiceNo(), Date.valueOf(i.issueDate()), Date.valueOf(i.dueDate()),
                    i.original().currency().getCurrencyCode(), i.original().minorUnits(), i.outstanding().minorUnits(),
                    i.outstanding().minorUnits() == i.original().minorUnits() ? "OPEN" : "PARTIALLY_PAID"});
        }
        jdbc.batchUpdate("INSERT INTO invoice (id, client_id, invoice_no, issue_date, due_date, currency, original_minor, outstanding_minor, status) VALUES (?,?,?,?,?,?,?,?,?)", inv);
        List<Object[]> pay = new ArrayList<>();
        for (PaymentView p : ds.payments()) {
            String hash = BankCsvParser.sha256Hex(("bench|" + p.id()).getBytes(StandardCharsets.UTF_8));
            pay.add(new Object[] {p.id(), batch, "BENCH", "B" + p.id(), p.bankAccount(), p.payerName(), p.reference(), Date.valueOf(p.valueDate()), Date.valueOf(p.valueDate()),
                    p.amount().currency().getCurrencyCode(), p.amount().minorUnits(), Math.max(0L, p.amount().minorUnits()), hash});
        }
        jdbc.batchUpdate("INSERT INTO bank_transaction (id, batch_id, statement_account, bank_txn_id, payer_account, payer_name, reference_text, booking_date, value_date, "
                + "currency, amount_minor, unallocated_minor, content_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", pay);
    }

    /** Explicit ids do not advance the sequences; fix them so rows created later (API, imports) do not collide. */
    public void alignSequences() {
        for (String table : new String[] {"client", "invoice", "bank_transaction"}) {
            jdbc.query("SELECT setval(pg_get_serial_sequence('" + table + "', 'id'), (SELECT COALESCE(max(id), 1) FROM " + table + "))", rs -> {});
        }
    }
}
