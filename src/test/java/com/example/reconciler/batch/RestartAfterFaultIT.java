package com.example.reconciler.batch;

import static com.example.reconciler.JobTestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.reconciler.AbstractPostgresIT;
import com.example.reconciler.imports.BankImportService;
import com.example.reconciler.ledger.InvariantChecker;
import com.example.reconciler.repo.MasterDataService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * Restartability proof. A fault is injected right AFTER the 2nd page committed (money already posted, Batch bookkeeping not).
 * Resuming the run must finish the remaining pages and end in exactly the state an uninterrupted run would have: every invoice
 * paid once, no duplicate allocations or ledger entries.
 */
@TestPropertySource(properties = {"reconciler.fault.fail-after-batches=2", "reconciler.batch.client-page-size=10", "reconciler.batch.posting-threads=1"})
class RestartAfterFaultIT extends AbstractPostgresIT {

    @Autowired JdbcTemplate jdbc;
    @Autowired MasterDataService master;
    @Autowired BankImportService imports;
    @Autowired RunService runs;
    @Autowired InvariantChecker invariants;

    @Test
    void resumeAfterInjectedCrashCompletesWithoutDuplicates() throws Exception {
        importCsv(imports, seedPaidInvoices(master, "FLT", 60), "fault.csv");

        long runId = runs.start("test", null);
        assertThat(waitForRun(jdbc, runId)).isEqualTo("FAILED");
        int paidAfterCrash = count(jdbc, "SELECT count(*) FROM invoice WHERE invoice_no LIKE 'FLT-INV-%' AND status = 'PAID'");
        assertThat(paidAfterCrash).isBetween(1, 59); // partial progress was committed, not everything

        runs.resume(runId, "test");
        assertThat(waitForRun(jdbc, runId)).isEqualTo("COMPLETED");

        assertThat(count(jdbc, "SELECT count(*) FROM invoice WHERE invoice_no LIKE 'FLT-INV-%' AND status = 'PAID'")).isEqualTo(60);
        assertThat(count(jdbc, "SELECT count(*) FROM allocation a JOIN invoice i ON i.id = a.invoice_id WHERE i.invoice_no LIKE 'FLT-INV-%'")).isEqualTo(60);
        assertThat(count(jdbc, "SELECT count(*) FROM match_decision d JOIN bank_transaction p ON p.id = d.payment_id WHERE d.run_id = ? AND p.bank_txn_id LIKE 'FLT-T%'", runId)).isEqualTo(60);
        assertThat(invariants.violations()).isEmpty();
    }
}
