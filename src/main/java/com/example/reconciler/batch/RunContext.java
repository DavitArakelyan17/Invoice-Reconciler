package com.example.reconciler.batch;

import com.example.reconciler.engine.RuleConfig;
import com.example.reconciler.engine.client.ClientResolver;
import com.example.reconciler.repo.ReferenceDataRepository;
import com.example.reconciler.repo.RuleConfigRepository;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Per-execution state shared by the readers/processors/writers of the reconciliation job. Safe as a singleton because the
 * database allows ONE active run at a time (partial unique index) and RunService executes runs on a single thread.
 * Every execution gets a new token; components reset their cursor when the token changes.
 */
@Component
public class RunContext {

    private final AtomicLong runId = new AtomicLong();
    private final AtomicLong token = new AtomicLong();
    private volatile RuleConfig config;
    private volatile ClientResolver resolver;

    private final JdbcTemplate jdbc;
    private final RuleConfigRepository ruleConfigs;
    private final ReferenceDataRepository data;

    public RunContext(JdbcTemplate jdbc, RuleConfigRepository ruleConfigs, ReferenceDataRepository data) {
        this.jdbc = jdbc;
        this.ruleConfigs = ruleConfigs;
        this.data = data;
    }

    /** Called by RunService right before the job is started (also when a failed run is resumed). */
    public synchronized void begin(long newRunId) {
        runId.set(newRunId);
        token.incrementAndGet();
        config = null;
        resolver = null;
    }

    public long runId() {
        return runId.get();
    }

    public long token() {
        return token.get();
    }

    public synchronized RuleConfig config() {
        if (config == null) {
            Long cfgId = jdbc.queryForObject("SELECT rule_config_id FROM reconciliation_run WHERE id = ?", Long.class, runId.get());
            config = ruleConfigs.load(cfgId);
        }
        return config;
    }

    /** Built once per execution from the master data as it is when step 1 starts. */
    public synchronized ClientResolver resolver() {
        if (resolver == null) {
            resolver = new ClientResolver(data.loadAllClients(), data.loadAllOpenInvoices());
        }
        return resolver;
    }
}
