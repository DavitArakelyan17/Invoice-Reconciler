package com.example.reconciler.batch;

import static com.example.reconciler.engine.model.RuleCodes.ENGINE_ERROR;

import com.example.reconciler.engine.FxRateProvider;
import com.example.reconciler.engine.ReconciliationEngine;
import com.example.reconciler.engine.RuleConfig;
import com.example.reconciler.engine.model.Band;
import com.example.reconciler.engine.model.Decision;
import com.example.reconciler.engine.model.Outcome;
import com.example.reconciler.engine.model.PaymentView;
import com.example.reconciler.engine.model.WorkUnit;
import com.example.reconciler.common.RunStats;
import com.example.reconciler.ledger.PagePoster;
import com.example.reconciler.repo.ReferenceDataRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * STEP 2 - reconcileClientsStep. ITEM = a page of client ids (default 200). Processor: load the pages' work units with a few bulk
 * queries and run the pure engine (optionally in parallel; the engine is stateless). Writer: post all decisions of the page in ONE
 * database transaction, retrying transient failures. The Batch chunk size is 1 item = 1 page = 1 transaction.
 */
public final class ReconcileClients {
    private ReconcileClients() {}

    public record Batch(List<Decision> decisions) {}

    @Component
    public static class Reader implements ItemReader<List<Long>> {
        private final ReferenceDataRepository data;
        private final RunContext run;
        private final int pageSize;
        private long seenToken = -1;
        private long afterClientId;

        public Reader(ReferenceDataRepository data, RunContext run, @Value("${reconciler.batch.client-page-size:200}") int pageSize) {
            this.data = data;
            this.run = run;
            this.pageSize = pageSize;
        }

        @Override
        public synchronized List<Long> read() {
            if (seenToken != run.token()) {
                seenToken = run.token();
                afterClientId = 0;
            }
            List<Long> ids = data.clientIdsWithWork(run.runId(), afterClientId, pageSize);
            if (ids.isEmpty()) return null;
            afterClientId = ids.get(ids.size() - 1);
            return ids;
        }
    }

    @Component
    public static class Processor implements ItemProcessor<List<Long>, Batch> {
        private static final Logger log = LoggerFactory.getLogger(Processor.class);
        private final ReferenceDataRepository data;
        private final RunContext run;
        private final FxRateProvider fx;
        private final boolean parallel;
        private final RunStats stats;
        private final ReconciliationEngine engine = ReconciliationEngine.standard();

        public Processor(ReferenceDataRepository data, RunContext run, FxRateProvider fx, RunStats stats,
                         @Value("${reconciler.batch.parallel-decisions:false}") boolean parallel) {
            this.stats = stats;
            this.data = data;
            this.run = run;
            this.fx = fx;
            this.parallel = parallel;
        }

        @Override
        public Batch process(List<Long> clientIds) {
            RuleConfig cfg = run.config();
            long t0 = System.nanoTime();
            List<WorkUnit> units = data.loadWorkUnits(run.runId(), clientIds);
            long t1 = System.nanoTime();
            stats.loadNanos.add(t1 - t0);
            var stream = parallel ? units.parallelStream() : units.stream();
            List<List<Decision>> perUnit = stream.map(u -> decideSafely(u, cfg)).toList();
            List<Decision> all = new ArrayList<>();
            perUnit.forEach(all::addAll);
            stats.decideNanos.add(System.nanoTime() - t1);
            return new Batch(all);
        }

        /** An engine bug for one client must not fail the whole run: that client's payments go to a human, with the reason recorded. */
        private List<Decision> decideSafely(WorkUnit unit, RuleConfig cfg) {
            try {
                return engine.decide(unit, cfg, fx);
            } catch (RuntimeException e) {
                log.error("Engine error for client {} - sending its payments to review", unit.client().id(), e);
                List<Decision> out = new ArrayList<>();
                for (PaymentView p : unit.payments()) {
                    out.add(new Decision(p.id(), Outcome.REVIEW_REQUIRED, 0, Band.LOW, null, List.of(ENGINE_ERROR), List.of(), List.of(),
                            p.unallocated(), 0));
                }
                return out;
            }
        }
    }

    /**
     * Posts the pages of one chunk in parallel (one database transaction per page, on its own connection). Pages contain disjoint
     * clients, hence disjoint invoices and payments, so they do not contend for rows. Chunk size = posting threads (job config).
     * With posting-threads = 1 this degrades to strictly sequential pages (used by the restart test).
     */
    @Component
    public static class Writer implements ItemWriter<Batch> {
        private static final int MAX_ATTEMPTS = 3;
        private final PagePoster pages;
        private final RunContext run;
        private final PlatformTransactionManager tm;
        private final FaultInjector faults;
        private final RunStats stats;
        private final ExecutorService pool;

        public Writer(PagePoster pages, RunContext run, PlatformTransactionManager tm, FaultInjector faults, RunStats stats,
                      @Value("${reconciler.batch.posting-threads:4}") int threads) {
            this.pages = pages;
            this.run = run;
            this.tm = tm;
            this.faults = faults;
            this.stats = stats;
            this.pool = Executors.newFixedThreadPool(Math.max(1, threads), r -> {
                Thread t = new Thread(r, "posting-worker");
                t.setDaemon(true);
                return t;
            });
        }

        @PreDestroy
        void shutdown() {
            pool.shutdown();
        }

        @Override
        public void write(Chunk<? extends Batch> chunk) {
            long runId = run.runId();
            List<Batch> items = new ArrayList<>(chunk.getItems());
            List<Future<?>> futures = new ArrayList<>();
            for (Batch batch : items) {
                futures.add(pool.submit(() -> postWithRetry(runId, batch)));
            }
            RuntimeException failure = null;
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (ExecutionException e) {
                    if (failure == null) {
                        failure = e.getCause() instanceof RuntimeException re ? re : new IllegalStateException(e.getCause());
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while posting", e);
                }
            }
            if (failure != null) throw failure;
            for (int i = 0; i < items.size(); i++) {
                faults.afterCommit();
            }
        }

        private void postWithRetry(long runId, Batch batch) {
            TransactionTemplate tx = new TransactionTemplate(tm);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW); // own commit, independent of the chunk tx
            for (int attempt = 1; ; attempt++) {
                long t0 = System.nanoTime();
                try {
                    tx.executeWithoutResult(status -> pages.postPage(runId, "run-" + runId, batch.decisions(), "ENGINE"));
                    stats.postNanos.add(System.nanoTime() - t0);
                    return;
                } catch (TransientDataAccessException e) {
                    if (attempt >= MAX_ATTEMPTS) throw e;
                    try {
                        Thread.sleep(50L * attempt * attempt); // short exponential backoff
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            }
        }
    }
}
