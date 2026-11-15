package com.example.reconciler.imports;

import com.example.reconciler.ledger.AuditService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bank file import: raw lines are ALWAYS staged first (with a status and a reason), then valid rows are promoted to
 * bank_transaction in the same database transaction. Duplicate protection, strongest first:
 *   1. same file bytes (SHA-256)      -> whole import is a no-op (UNIQUE file_sha256)
 *   2. same (statement account, bank txn id) -> row marked DUPLICATE (UNIQUE constraint + ON CONFLICT DO NOTHING)
 *   3. same economic content under a different txn id -> row REJECTED as suspected duplicate (operator decides)
 */
@Service
public class BankImportService {

    public record Summary(long batchId, boolean alreadyImported, int totalRows, int accepted, int rejected, int duplicates) {}

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final BankCsvParser parser = new BankCsvParser();

    public BankImportService(JdbcTemplate jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional
    public Summary importFile(String fileName, byte[] content, String actor) {
        String sha = BankCsvParser.sha256Hex(content);
        List<Long> existing = jdbc.queryForList("SELECT id FROM bank_import_batch WHERE file_sha256 = ?", Long.class, sha);
        if (!existing.isEmpty()) {
            return summaryOf(existing.get(0), true);
        }
        List<BankCsvParser.Parsed> parsed = parser.parse(new String(content, StandardCharsets.UTF_8)); // IllegalArgumentException on bad header
        List<Long> newBatch = jdbc.queryForList("INSERT INTO bank_import_batch (source_file_name, file_sha256) VALUES (?,?) "
                + "ON CONFLICT (file_sha256) DO NOTHING RETURNING id", Long.class, fileName, sha);
        if (newBatch.isEmpty()) { // a concurrent upload of the same bytes won the race: report the winner, import nothing
            return summaryOf(jdbc.queryForObject("SELECT id FROM bank_import_batch WHERE file_sha256 = ?", Long.class, sha), true);
        }
        long batchId = newBatch.get(0);

        Map<String, String> knownHashes = existingHashes(parsed);
        Map<Integer, String> status = new HashMap<>();
        Map<Integer, String> reason = new HashMap<>();
        List<Object[]> inserts = new ArrayList<>();
        List<BankCsvParser.Parsed> toInsert = new ArrayList<>();
        for (BankCsvParser.Parsed p : parsed) {
            if (!p.valid()) {
                status.put(p.lineNo(), "REJECTED");
                reason.put(p.lineNo(), p.rejectReason());
                continue;
            }
            BankRow r = p.row();
            String sameContent = knownHashes.get(r.contentHash());
            String keyOfRow = r.statementAccount() + "/" + r.bankTxnId();
            if (sameContent != null && !sameContent.equals(keyOfRow)) {
                status.put(p.lineNo(), "REJECTED");
                reason.put(p.lineNo(), "SUSPECTED_DUPLICATE of " + sameContent + " (same content, different bank txn id)");
                continue;
            }
            inserts.add(new Object[] {batchId, r.statementAccount(), r.bankTxnId(), r.payerAccount(), r.payerName(), r.reference(),
                    java.sql.Date.valueOf(r.bookingDate()), java.sql.Date.valueOf(r.valueDate()), r.amount().currency().getCurrencyCode(),
                    r.amount().minorUnits(), r.amount().isPositive() ? r.amount().minorUnits() : 0L, r.contentHash()});
            toInsert.add(p);
        }
        int[] counts = jdbc.batchUpdate("INSERT INTO bank_transaction (batch_id, statement_account, bank_txn_id, payer_account, payer_name, "
                + "reference_text, booking_date, value_date, currency, amount_minor, unallocated_minor, content_hash) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (statement_account, bank_txn_id) DO NOTHING", inserts);
        for (int i = 0; i < counts.length; i++) {
            BankCsvParser.Parsed p = toInsert.get(i);
            boolean inserted = counts[i] != 0; // 0 = conflict; Statement.SUCCESS_NO_INFO (-2) also means success
            status.put(p.lineNo(), inserted ? "ACCEPTED" : "DUPLICATE");
            if (!inserted) reason.put(p.lineNo(), "Bank transaction id already imported");
        }
        List<Object[]> staging = new ArrayList<>();
        int accepted = 0, rejected = 0, duplicates = 0;
        for (BankCsvParser.Parsed p : parsed) {
            String st = status.get(p.lineNo());
            switch (st) {
                case "ACCEPTED" -> accepted++;
                case "DUPLICATE" -> duplicates++;
                default -> rejected++;
            }
            staging.add(new Object[] {batchId, p.lineNo(), p.rawLine(), st, reason.get(p.lineNo())});
        }
        jdbc.batchUpdate("INSERT INTO bank_transaction_staging (batch_id, line_no, raw_line, parse_status, reject_reason) VALUES (?,?,?,?,?)", staging);
        jdbc.update("UPDATE bank_import_batch SET total_rows = ?, accepted_rows = ?, rejected_rows = ?, duplicate_rows = ? WHERE id = ?",
                parsed.size(), accepted, rejected, duplicates, batchId);
        audit.record(actor, "BANK_IMPORT", "bank_import_batch", batchId, null, Map.of("file", fileName, "accepted", Integer.toString(accepted),
                "rejected", Integer.toString(rejected), "duplicates", Integer.toString(duplicates)));
        return new Summary(batchId, false, parsed.size(), accepted, rejected, duplicates);
    }

    public Summary summaryOf(long batchId, boolean alreadyImported) {
        return jdbc.queryForObject("SELECT total_rows, accepted_rows, rejected_rows, duplicate_rows FROM bank_import_batch WHERE id = ?",
                (rs, n) -> new Summary(batchId, alreadyImported, rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)), batchId);
    }

    /** content_hash -> "statementAccount/bankTxnId" of the already stored transaction, for the hashes present in this file. */
    private Map<String, String> existingHashes(List<BankCsvParser.Parsed> parsed) {
        Map<String, String> out = new HashMap<>();
        Set<String> hashes = new LinkedHashSet<>();
        for (BankCsvParser.Parsed p : parsed) if (p.valid()) hashes.add(p.row().contentHash());
        List<String> all = new ArrayList<>(hashes);
        for (int from = 0; from < all.size(); from += 500) {
            List<String> part = all.subList(from, Math.min(all.size(), from + 500));
            String in = String.join(",", Collections.nCopies(part.size(), "?"));
            jdbc.query("SELECT content_hash, statement_account, bank_txn_id FROM bank_transaction WHERE content_hash IN (" + in + ")",
                    rs -> { out.putIfAbsent(rs.getString(1).trim(), rs.getString(2) + "/" + rs.getString(3)); }, part.toArray());
        }
        return out;
    }
}
