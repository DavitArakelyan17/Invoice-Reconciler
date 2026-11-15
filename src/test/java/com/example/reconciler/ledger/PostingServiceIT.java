package com.example.reconciler.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.reconciler.AbstractPostgresIT;
import com.example.reconciler.common.Money;
import com.example.reconciler.engine.model.*;
import com.example.reconciler.repo.MasterDataService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** The money-safety guarantees, proven against a real PostgreSQL: no double spend under concurrency, idempotent replay. */
class PostingServiceIT extends AbstractPostgresIT {

    @Autowired JdbcTemplate jdbc;
    @Autowired PostingService posting;
    @Autowired MasterDataService master;
    @Autowired InvariantChecker invariants;
    @Autowired com.example.reconciler.repo.RuleConfigRepository ruleConfigs;

    private long batch() {
        return jdbc.queryForObject("INSERT INTO bank_import_batch (source_file_name, file_sha256) VALUES ('t', md5(random()::text) || md5(random()::text)) RETURNING id", Long.class);
    }

    private long payment(long batchId, long clientId, String txn, long minor) {
        return jdbc.queryForObject("INSERT INTO bank_transaction (batch_id, statement_account, bank_txn_id, booking_date, value_date, currency, amount_minor, "
                + "unallocated_minor, content_hash, client_id, client_resolution) VALUES (?, 'POSTIT', ?, DATE '2026-10-28', DATE '2026-10-28', 'EUR', ?, ?, md5(?) || md5(?), ?, 'ACCOUNT') RETURNING id",
                Long.class, batchId, txn, minor, minor, txn, txn + "x", clientId);
    }

    private Decision full(long paymentId, long invoiceId, long minor) {
        Money m = Money.ofMinor(minor, java.util.Currency.getInstance("EUR"));
        return new Decision(paymentId, Outcome.AUTO_MATCH, 90, Band.HIGH, invoiceId, List.of(), List.of(),
                List.of(new Allocation(paymentId, invoiceId, m, m, null)), Money.ofMinor(0, java.util.Currency.getInstance("EUR")), 0);
    }

    @Test
    void thirtyTwoConcurrentPaymentsNeverOverspendOneInvoice() throws Exception {
        long clientId = master.createClient("POSTIT-RACE", "Race Client GmbH", List.of(), List.of(), "test");
        long invoiceId = master.createInvoice("POSTIT-RACE", "POSTIT-RACE-1", LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), "100.00", "EUR", "test");
        long batch = batch();
        List<Long> payments = new ArrayList<>();
        for (int i = 0; i < 32; i++) payments.add(payment(batch, clientId, "race-" + i, 1000)); // 10.00 each, 320.00 in total

        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<PostingService.Result>> futures = new ArrayList<>();
        for (int i = 0; i < payments.size(); i++) {
            long pid = payments.get(i);
            String scope = "race-" + i;
            futures.add(pool.submit(() -> {
                go.await();
                return posting.post(null, scope, full(pid, invoiceId, 1000), "tester");
            }));
        }
        go.countDown();
        for (Future<PostingService.Result> f : futures) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(jdbc.queryForObject("SELECT outstanding_minor FROM invoice WHERE id = ?", Long.class, invoiceId)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM invoice WHERE id = ?", String.class, invoiceId)).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT sum(invoice_amount_minor) FROM allocation WHERE invoice_id = ?", Long.class, invoiceId)).isEqualTo(10_000L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM allocation WHERE invoice_id = ?", Integer.class, invoiceId)).isEqualTo(10);
        // the 22 payments that lost the race were downgraded to human review, not lost and not posted
        assertThat(jdbc.queryForObject("SELECT count(*) FROM match_decision WHERE payment_id = ANY(?) AND outcome = 'REVIEW_REQUIRED'",
                Integer.class, (Object) payments.toArray(new Long[0]))).isEqualTo(22);
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void replayingTheSameDecisionInTheSameRunChangesNothing() {
        long clientId = master.createClient("POSTIT-IDEM", "Idem Client GmbH", List.of(), List.of(), "test");
        long invoiceId = master.createInvoice("POSTIT-IDEM", "POSTIT-IDEM-1", LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), "50.00", "EUR", "test");
        long pid = payment(batch(), clientId, "idem-1", 5000);
        long runId = jdbc.queryForObject("INSERT INTO reconciliation_run (rule_config_id, requested_by, scope_key) VALUES (?, 't', 'it-idem') RETURNING id", Long.class, ruleConfigs.latestOrCreateDefault());

        PostingService.Result first = posting.post(runId, "run-" + runId, full(pid, invoiceId, 5000), "ENGINE");
        PostingService.Result second = posting.post(runId, "run-" + runId, full(pid, invoiceId, 5000), "ENGINE");

        assertThat(first.duplicate()).isFalse();
        assertThat(second.duplicate()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM allocation WHERE invoice_id = ?", Integer.class, invoiceId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE invoice_id = ?", Integer.class, invoiceId)).isEqualTo(1);
        assertThat(invariants.violations()).isEmpty();
    }
}
