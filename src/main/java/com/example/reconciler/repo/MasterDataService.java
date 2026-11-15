package com.example.reconciler.repo;

import com.example.reconciler.common.Money;
import com.example.reconciler.ledger.AuditService;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Clients and invoices: create one by one or import invoices from CSV (client_code,invoice_no,issue_date,due_date,amount,currency). */
@Service
public class MasterDataService {

    public static final String INVOICE_HEADER = "client_code,invoice_no,issue_date,due_date,amount,currency";

    public record InvoiceImportSummary(int total, int created, int duplicates, int rejected, List<String> rejectReasons) {}

    private final JdbcTemplate jdbc;
    private final AuditService audit;

    public MasterDataService(JdbcTemplate jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional
    public long createClient(String code, String legalName, List<String> aliases, List<String> bankAccounts, String actor) {
        if (code == null || code.isBlank() || legalName == null || legalName.isBlank()) {
            throw new IllegalArgumentException("code and legalName are required");
        }
        long id = jdbc.queryForObject("INSERT INTO client (code, legal_name) VALUES (?,?) RETURNING id", Long.class, code, legalName);
        for (String a : aliases == null ? List.<String>of() : aliases) {
            jdbc.update("INSERT INTO client_alias (client_id, alias) VALUES (?,?) ON CONFLICT DO NOTHING", id, a);
        }
        for (String acc : bankAccounts == null ? List.<String>of() : bankAccounts) {
            jdbc.update("INSERT INTO client_bank_account (client_id, account) VALUES (?,?)", id, acc);
        }
        audit.record(actor, "CLIENT_CREATED", "client", id, null, Map.of("code", code));
        return id;
    }

    @Transactional
    public long createInvoice(String clientCode, String invoiceNo, LocalDate issue, LocalDate due, String amount, String currency, String actor) {
        Money m = Money.of(amount, currency);
        if (!m.isPositive()) throw new IllegalArgumentException("Invoice amount must be positive");
        List<Long> client = jdbc.queryForList("SELECT id FROM client WHERE code = ?", Long.class, clientCode);
        if (client.isEmpty()) throw new NoSuchElementException("Unknown client code " + clientCode);
        long id = jdbc.queryForObject("INSERT INTO invoice (client_id, invoice_no, issue_date, due_date, currency, original_minor, outstanding_minor) "
                        + "VALUES (?,?,?,?,?,?,?) RETURNING id", Long.class,
                client.get(0), invoiceNo, java.sql.Date.valueOf(issue), java.sql.Date.valueOf(due), m.currency().getCurrencyCode(),
                m.minorUnits(), m.minorUnits());
        audit.record(actor, "INVOICE_CREATED", "invoice", id, null, Map.of("invoiceNo", invoiceNo));
        return id;
    }

    @Transactional
    public InvoiceImportSummary importInvoices(String csv, String actor) {
        String[] lines = csv.replace("\r\n", "\n").split("\n", -1);
        if (lines.length == 0 || !lines[0].trim().equalsIgnoreCase(INVOICE_HEADER)) {
            throw new IllegalArgumentException("Unexpected header. Expected: " + INVOICE_HEADER);
        }
        Map<String, Long> clients = new HashMap<>();
        jdbc.query("SELECT code, id FROM client", rs -> { clients.put(rs.getString(1), rs.getLong(2)); });
        int total = 0, created = 0, duplicates = 0, rejected = 0;
        List<String> reasons = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            total++;
            String[] f = lines[i].split(",", -1);
            try {
                if (f.length != 6) throw new IllegalArgumentException("Expected 6 columns");
                Long clientId = clients.get(f[0].trim());
                if (clientId == null) throw new IllegalArgumentException("Unknown client " + f[0].trim());
                Money m = Money.of(f[4].trim(), f[5].trim());
                if (!m.isPositive()) throw new IllegalArgumentException("Amount must be positive");
                LocalDate issue = LocalDate.parse(f[2].trim()), due = LocalDate.parse(f[3].trim());
                if (due.isBefore(issue)) throw new IllegalArgumentException("due_date before issue_date");
                if (f[1].trim().isEmpty() || f[1].trim().length() > 64) throw new IllegalArgumentException("invoice_no missing or longer than 64");
                int n = jdbc.update("INSERT INTO invoice (client_id, invoice_no, issue_date, due_date, currency, original_minor, outstanding_minor) "
                                + "VALUES (?,?,?,?,?,?,?) ON CONFLICT (client_id, invoice_no) DO NOTHING",
                        clientId, f[1].trim(), java.sql.Date.valueOf(issue), java.sql.Date.valueOf(due),
                        m.currency().getCurrencyCode(), m.minorUnits(), m.minorUnits());
                if (n == 0) duplicates++; else created++;
            } catch (RuntimeException e) {
                rejected++;
                if (reasons.size() < 50) reasons.add("line " + (i + 1) + ": " + e.getMessage());
            }
        }
        audit.record(actor, "INVOICE_IMPORT", "invoice", null, null, Map.of("created", Integer.toString(created), "rejected", Integer.toString(rejected)));
        return new InvoiceImportSummary(total, created, duplicates, rejected, reasons);
    }
}
