package com.example.reconciler.batch;

import static com.example.reconciler.engine.model.RuleCodes.CLIENT_UNRESOLVED;

import com.example.reconciler.engine.client.ClientResolver;
import com.example.reconciler.engine.model.Band;
import com.example.reconciler.engine.model.Decision;
import com.example.reconciler.engine.model.Outcome;
import com.example.reconciler.engine.model.PaymentView;
import com.example.reconciler.ledger.PagePoster;
import com.example.reconciler.repo.ReferenceDataRepository;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import org.springframework.batch.infrastructure.item.Chunk;
import com.example.reconciler.common.RunStats;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * STEP 1 - resolveClientsStep. Reader pages unresolved payments (keyset by id), processor asks the ClientResolver, writer stores
 * the client on the payment or records the "no client" decision. Restart-safe: processed payments leave the reader's query
 * (client_id set, or a decision for this run exists).
 */
public final class ResolveClients {
    private ResolveClients() {}

    public record Resolved(PaymentView payment, ClientResolver.Resolution resolution) {}

    @Component
    public static class Reader implements ItemReader<PaymentView> {
        private static final int PAGE = 1000;
        private final ReferenceDataRepository data;
        private final RunContext run;
        private final Queue<PaymentView> buffer = new ArrayDeque<>();
        private long seenToken = -1;
        private long afterId;

        private final RunStats stats;

        public Reader(ReferenceDataRepository data, RunContext run, RunStats stats) {
            this.data = data;
            this.run = run;
            this.stats = stats;
        }

        @Override
        public synchronized PaymentView read() {
            if (seenToken != run.token()) {
                seenToken = run.token();
                afterId = 0;
                buffer.clear();
            }
            if (buffer.isEmpty()) {
                long t0 = System.nanoTime();
                List<PaymentView> page = data.unresolvedPayments(run.runId(), afterId, PAGE);
                stats.resolveReadNanos.add(System.nanoTime() - t0);
                if (page.isEmpty()) return null;
                afterId = page.get(page.size() - 1).id();
                buffer.addAll(page);
            }
            return buffer.poll();
        }
    }

    @Component
    public static class Processor implements ItemProcessor<PaymentView, Resolved> {
        private final RunContext run;

        private final RunStats stats;

        public Processor(RunContext run, RunStats stats) {
            this.run = run;
            this.stats = stats;
        }

        @Override
        public Resolved process(PaymentView p) {
            long t0 = System.nanoTime();
            Resolved r = new Resolved(p, run.resolver().resolve(p));
            stats.resolveNanos.add(System.nanoTime() - t0);
            return r;
        }
    }

    @Component
    public static class Writer implements ItemWriter<Resolved> {
        private final JdbcTemplate jdbc;
        private final PagePoster posting;
        private final RunContext run;

        private final PlatformTransactionManager tm;

        private final RunStats stats;

        public Writer(JdbcTemplate jdbc, PagePoster posting, RunContext run, PlatformTransactionManager tm, RunStats stats) {
            this.stats = stats;
            this.jdbc = jdbc;
            this.posting = posting;
            this.run = run;
            this.tm = tm;
        }

        @Override
        public void write(Chunk<? extends Resolved> chunk) {
            // explicit transaction: correctness must not depend on how the step's own transaction manager is configured
            long t0 = System.nanoTime();
            new TransactionTemplate(tm).executeWithoutResult(status -> writeInTransaction(chunk));
            stats.resolveWriteNanos.add(System.nanoTime() - t0);
        }

        private void writeInTransaction(Chunk<? extends Resolved> chunk) {
            List<Object[]> updates = new ArrayList<>();
            List<Decision> unresolved = new ArrayList<>();
            for (Resolved r : chunk.getItems()) {
                if (r.resolution().resolved()) {
                    updates.add(new Object[] {r.resolution().clientId(), r.resolution().method().name(), r.payment().id()});
                } else {
                    Outcome o = CLIENT_UNRESOLVED.equals(r.resolution().reasonCode()) ? Outcome.UNMATCHED : Outcome.REVIEW_REQUIRED;
                    Decision d = new Decision(r.payment().id(), o, 0, Band.LOW, null, List.of(r.resolution().reasonCode()), List.of(),
                            List.of(), r.payment().unallocated(), 0);
                    unresolved.add(d);
                }
            }
            posting.postPage(run.runId(), "run-" + run.runId(), unresolved, "ENGINE");
            if (!updates.isEmpty()) {
                // one set-based statement per chunk instead of one UPDATE per payment
                Object[] clientIds = new Object[updates.size()], methods = new Object[updates.size()], paymentIds = new Object[updates.size()];
                for (int i = 0; i < updates.size(); i++) {
                    clientIds[i] = updates.get(i)[0];
                    methods[i] = updates.get(i)[1];
                    paymentIds[i] = updates.get(i)[2];
                }
                jdbc.update(con -> {
                    java.sql.PreparedStatement ps = con.prepareStatement(
                            "UPDATE bank_transaction b SET client_id = v.cid, client_resolution = v.method "
                                    + "FROM unnest(?::bigint[], ?::text[], ?::bigint[]) AS v(cid, method, id) WHERE b.id = v.id AND b.client_id IS NULL");
                    ps.setArray(1, con.createArrayOf("bigint", clientIds));
                    ps.setArray(2, con.createArrayOf("text", methods));
                    ps.setArray(3, con.createArrayOf("bigint", paymentIds));
                    return ps;
                });
            }
        }
    }
}
