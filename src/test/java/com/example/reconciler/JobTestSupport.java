package com.example.reconciler;

import com.example.reconciler.imports.BankImportService;
import com.example.reconciler.repo.MasterDataService;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** Helpers shared by the integration tests: seed N clients that each owe one invoice and have paid it in full by bank transfer. */
public final class JobTestSupport {

    public static final String BANK_HEADER = "statement_account,bank_txn_id,booking_date,value_date,amount,currency,payer_account,payer_name,reference";

    private JobTestSupport() {}

    /** Creates clients "prefix-0000..", one invoice each (100.00 + i cents-free euros) and returns the bank CSV that pays them all. */
    public static String seedPaidInvoices(MasterDataService master, String prefix, int n) {
        StringBuilder csv = new StringBuilder(BANK_HEADER).append('\n');
        for (int i = 0; i < n; i++) {
            String code = String.format("%s-%04d", prefix, i);
            String account = String.format("DE00%s%08d", prefix.toUpperCase().replaceAll("[^A-Z0-9]", ""), i);
            String name = "Testfirma " + prefix + " Nummer " + i + " GmbH";
            master.createClient(code, name, List.of(), List.of(account), "test");
            String invoiceNo = String.format("%s-INV-%05d", prefix.toUpperCase(), 10000 + i);
            String amount = (100 + i) + ".00";
            master.createInvoice(code, invoiceNo, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), amount, "EUR", "test");
            csv.append("ACC1,").append(prefix).append("-T").append(i).append(",2026-10-28,2026-10-28,").append(amount).append(",EUR,")
                    .append(account).append(',').append(name).append(',').append("Payment ").append(invoiceNo).append('\n');
        }
        return csv.toString();
    }

    public static BankImportService.Summary importCsv(BankImportService imports, String csv, String fileName) {
        return imports.importFile(fileName, csv.getBytes(StandardCharsets.UTF_8), "test");
    }

    /** Polls until the run leaves RUNNING; returns its final status. */
    public static String waitForRun(JdbcTemplate jdbc, long runId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 180_000;
        while (System.currentTimeMillis() < deadline) {
            String s = jdbc.queryForObject("SELECT status FROM reconciliation_run WHERE id = ?", String.class, runId);
            if (!"RUNNING".equals(s)) return s;
            Thread.sleep(100);
        }
        throw new AssertionError("Run " + runId + " did not finish in time");
    }

    public static int count(JdbcTemplate jdbc, String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }
}
