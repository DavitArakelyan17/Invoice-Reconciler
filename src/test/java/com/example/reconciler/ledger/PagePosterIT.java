package com.example.reconciler.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.reconciler.AbstractPostgresIT;
import com.example.reconciler.common.Money;
import com.example.reconciler.common.RunStats;
import com.example.reconciler.engine.model.*;
import com.example.reconciler.repo.MasterDataService;
import com.example.reconciler.repo.RuleConfigRepository;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Regression test for a bug the benchmark's invariant check found: several payments settling ONE invoice inside the same page must
 * produce ledger entries whose id order equals the order of the running balances (300 -> 200 -> 100 -> 0).
 */
class PagePosterIT extends AbstractPostgresIT {

    private static final Currency EUR = Currency.getInstance("EUR");

    @Autowired JdbcTemplate jdbc;
    @Autowired PagePoster pagePoster;
    @Autowired PlatformTransactionManager tm;
    @Autowired RunStats stats;
    @Autowired MasterDataService master;
    @Autowired RuleConfigRepository ruleConfigs;
    @Autowired InvariantChecker invariants;

    @Test
    void threePaymentsOnOneInvoiceKeepTheLedgerInBalanceOrder() {
        long clientId = master.createClient("PAGEPOST-1", "Page Poster GmbH", List.of(), List.of(), "test");
        long invoiceId = master.createInvoice("PAGEPOST-1", "PAGEPOST-INV-1", LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), "300.00", "EUR", "test");
        long batch = jdbc.queryForObject("INSERT INTO bank_import_batch (source_file_name, file_sha256) VALUES ('pp', md5(random()::text) || md5(random()::text)) RETURNING id", Long.class);
        long runId = jdbc.queryForObject("INSERT INTO reconciliation_run (rule_config_id, requested_by, scope_key) VALUES (?, 't', 'it-pagepost') RETURNING id", Long.class, ruleConfigs.latestOrCreateDefault());

        List<Decision> decisions = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            long pid = jdbc.queryForObject("INSERT INTO bank_transaction (batch_id, statement_account, bank_txn_id, booking_date, value_date, currency, amount_minor, "
                    + "unallocated_minor, content_hash, client_id, client_resolution) VALUES (?, 'PAGEPOST', ?, DATE '2026-10-28', DATE '2026-10-28', 'EUR', 10000, 10000, "
                    + "md5(?) || md5(?), ?, 'ACCOUNT') RETURNING id", Long.class, batch, "pp-" + i, "pp" + i, "x" + i, clientId);
            Money hundred = Money.ofMinor(10000, EUR);
            decisions.add(new Decision(pid, Outcome.PARTIAL_MATCH, 80, Band.HIGH, invoiceId, List.of(), List.of(),
                    List.of(new Allocation(pid, invoiceId, hundred, hundred, null)), Money.ofMinor(0, EUR), 0));
        }

        stats.reset();
        new TransactionTemplate(tm).executeWithoutResult(s -> pagePoster.postPage(runId, "run-" + runId, decisions, "ENGINE"));

        assertThat(stats.fallbackPages.sum()).as("fast path used").isZero();
        assertThat(jdbc.queryForList("SELECT outstanding_after_minor FROM ledger_entry WHERE invoice_id = ? ORDER BY id", Long.class, invoiceId))
                .containsExactly(20000L, 10000L, 0L);
        assertThat(jdbc.queryForObject("SELECT outstanding_minor FROM invoice WHERE id = ?", Long.class, invoiceId)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM invoice WHERE id = ?", String.class, invoiceId)).isEqualTo("PAID");
        assertThat(invariants.violations()).isEmpty();
    }
}
