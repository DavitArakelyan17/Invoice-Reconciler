package com.example.reconciler.batch;

import static com.example.reconciler.JobTestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.reconciler.AbstractPostgresIT;
import com.example.reconciler.imports.BankImportService;
import com.example.reconciler.ledger.InvariantChecker;
import com.example.reconciler.repo.MasterDataService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** End to end: CSV import -> Spring Batch run -> posted allocations, ledger, invariants. */
class ReconciliationJobIT extends AbstractPostgresIT {

    @Autowired JdbcTemplate jdbc;
    @Autowired MasterDataService master;
    @Autowired BankImportService imports;
    @Autowired RunService runs;
    @Autowired com.example.reconciler.common.RunStats stats;
    @Autowired InvariantChecker invariants;
    @Autowired com.example.reconciler.repo.RuleConfigRepository ruleConfigs;

    @Test
    void importThenRunPostsEveryCleanPaymentExactlyOnce() throws Exception {
        String csv = seedPaidInvoices(master, "E2E", 60);
        BankImportService.Summary imp = importCsv(imports, csv, "e2e.csv");
        assertThat(imp.accepted()).isEqualTo(60);

        // importing the identical file again is a no-op
        BankImportService.Summary again = importCsv(imports, csv, "e2e-again.csv");
        assertThat(again.alreadyImported()).isTrue();
        assertThat(count(jdbc, "SELECT count(*) FROM bank_transaction WHERE statement_account = 'ACC1' AND bank_txn_id LIKE 'E2E-T%'")).isEqualTo(60);

        stats.reset();
        long runId = runs.start("test", null);
        assertThat(waitForRun(jdbc, runId)).isEqualTo("COMPLETED");
        assertThat(stats.fallbackPages.sum()).as("fast bulk posting path was used for every page").isZero();

        assertThat(count(jdbc, "SELECT count(*) FROM invoice WHERE invoice_no LIKE 'E2E-INV-%' AND status = 'PAID' AND outstanding_minor = 0")).isEqualTo(60);
        assertThat(count(jdbc, "SELECT count(*) FROM allocation a JOIN invoice i ON i.id = a.invoice_id WHERE i.invoice_no LIKE 'E2E-INV-%'")).isEqualTo(60);
        assertThat(count(jdbc, "SELECT count(*) FROM ledger_entry l JOIN invoice i ON i.id = l.invoice_id WHERE i.invoice_no LIKE 'E2E-INV-%'")).isEqualTo(60);
        assertThat(jdbc.queryForObject("SELECT invariants_ok FROM reconciliation_run WHERE id = ?", Boolean.class, runId)).isTrue();
        assertThat(invariants.violations()).isEmpty();

        // a second run finds nothing left to do and must not post anything new
        int before = count(jdbc, "SELECT count(*) FROM allocation");
        long second = runs.start("test", null);
        assertThat(waitForRun(jdbc, second)).isEqualTo("COMPLETED");
        assertThat(count(jdbc, "SELECT count(*) FROM allocation")).isEqualTo(before);
    }

    @Test
    void secondConcurrentRunIsRejected() {
        // register a RUNNING row by hand (a real run could finish before the second call), then try to start another
        jdbc.update("INSERT INTO reconciliation_run (rule_config_id, requested_by, scope_key) VALUES (?, 't', 'GLOBAL')", ruleConfigs.latestOrCreateDefault());
        try {
            assertThatThrownBy(() -> runs.start("test", null)).isInstanceOf(RunService.RunAlreadyActiveException.class);
        } finally {
            jdbc.update("UPDATE reconciliation_run SET status = 'FAILED', finished_at = now(), message = 'test cleanup' WHERE scope_key = 'GLOBAL' AND status = 'RUNNING'");
        }
    }
}
