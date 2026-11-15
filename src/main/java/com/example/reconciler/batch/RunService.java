package com.example.reconciler.batch;

import com.example.reconciler.ledger.AuditService;
import com.example.reconciler.ledger.InvariantChecker;
import com.example.reconciler.repo.RuleConfigRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Run lifecycle: register (one active run per scope, enforced by the database), execute the Batch job on a worker thread,
 * finalise (counts + invariant check), resume after failure, and clean up runs a crashed JVM left in RUNNING.
 */
@Service
public class RunService {

    private static final Logger log = LoggerFactory.getLogger(RunService.class);

    public static class RunAlreadyActiveException extends RuntimeException {
        public RunAlreadyActiveException() {
            super("A reconciliation run is already active");
        }
    }

    public static class RunStateException extends RuntimeException {
        public RunStateException(String m) {
            super(m);
        }
    }

    private final JdbcTemplate jdbc;
    private final JobOperator jobOperator;
    private final JobRepository jobRepository;
    private final Job job;
    private final RunContext context;
    private final ExecutorService executor;
    private final RuleConfigRepository ruleConfigs;
    private final InvariantChecker invariants;
    private final AuditService audit;
    private final MeterRegistry metrics;

    public RunService(JdbcTemplate jdbc, JobOperator jobOperator, JobRepository jobRepository, Job reconciliationJob, RunContext context, ExecutorService reconciliationExecutor,
                      RuleConfigRepository ruleConfigs, InvariantChecker invariants, AuditService audit, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.jobOperator = jobOperator;
        this.jobRepository = jobRepository;
        this.job = reconciliationJob;
        this.context = context;
        this.executor = reconciliationExecutor;
        this.ruleConfigs = ruleConfigs;
        this.invariants = invariants;
        this.audit = audit;
        this.metrics = metrics;
    }

    /** Registers the run (fails with RunAlreadyActiveException if one is active) and starts it asynchronously. */
    public long start(String requestedBy, Long ruleConfigId) {
        long cfg = ruleConfigId != null ? ruleConfigId : ruleConfigs.latestOrCreateDefault();
        long runId;
        try {
            runId = jdbc.queryForObject("INSERT INTO reconciliation_run (rule_config_id, requested_by) VALUES (?,?) RETURNING id", Long.class, cfg, requestedBy);
        } catch (DuplicateKeyException e) {
            throw new RunAlreadyActiveException();
        }
        audit.record(requestedBy, "RUN_STARTED", "reconciliation_run", runId, runId, Map.of("ruleConfig", Long.toString(cfg)));
        executor.submit(() -> execute(runId));
        return runId;
    }

    /** Restart a FAILED run: same run id = same Batch job instance, so Batch restarts it; our writes are idempotent. */
    public void resume(long runId, String requestedBy) {
        int n;
        try {
            n = jdbc.update("UPDATE reconciliation_run SET status = 'RUNNING', finished_at = NULL, message = NULL WHERE id = ? AND status = 'FAILED'", runId);
        } catch (DuplicateKeyException e) {
            throw new RunAlreadyActiveException();
        }
        if (n == 0) throw new RunStateException("Run " + runId + " is not in FAILED state");
        audit.record(requestedBy, "RUN_RESUMED", "reconciliation_run", runId, runId, Map.of());
        executor.submit(() -> execute(runId));
    }

    /** Executes synchronously on the calling thread (used by tests and by the worker thread). Never throws. */
    public void execute(long runId) {
        long started = System.nanoTime();
        String status = "FAILED";
        String message = null;
        try {
            context.begin(runId);
            JobParameters params = new JobParametersBuilder().addLong("runId", runId).toJobParameters();
            // same runId = same Batch job instance: if an earlier execution FAILED, restart exactly that one (Batch skips finished steps)
            var last = jobRepository.getLastJobExecution(job.getName(), params);
            var execution = last != null && last.getStatus().isUnsuccessful() ? jobOperator.restart(last) : jobOperator.start(job, params);
            status = "COMPLETED".equals(String.valueOf(execution.getStatus())) ? "COMPLETED" : "FAILED";
            if (!"COMPLETED".equals(status)) message = "Batch status " + execution.getStatus();
        } catch (Exception e) {
            log.error("Run {} failed", runId, e);
            message = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        finalizeRun(runId, status, message, System.nanoTime() - started);
    }

    private void finalizeRun(long runId, String status, String message, long nanos) {
        try {
            List<String> violations = invariants.violations();
            Integer total = jdbc.queryForObject("SELECT count(*) FROM match_decision WHERE run_id = ?", Integer.class, runId);
            Integer auto = jdbc.queryForObject("SELECT count(*) FROM match_decision WHERE run_id = ? AND outcome IN ('AUTO_MATCH','PARTIAL_MATCH','OVERPAYMENT')", Integer.class, runId);
            Integer review = jdbc.queryForObject("SELECT count(*) FROM match_decision WHERE run_id = ? AND outcome = 'REVIEW_REQUIRED'", Integer.class, runId);
            Integer unmatched = jdbc.queryForObject("SELECT count(*) FROM match_decision WHERE run_id = ? AND outcome = 'UNMATCHED'", Integer.class, runId);
            String msg = message;
            if (!violations.isEmpty()) {
                msg = (msg == null ? "" : msg + "; ") + "INVARIANT VIOLATIONS: " + violations.subList(0, Math.min(10, violations.size()));
            }
            jdbc.update("UPDATE reconciliation_run SET status = ?, finished_at = now(), payments_total = ?, auto_count = ?, review_count = ?, "
                    + "unmatched_count = ?, invariants_ok = ?, message = ? WHERE id = ?",
                    violations.isEmpty() ? status : "FAILED", total, auto, review, unmatched, violations.isEmpty(), msg, runId);
            audit.record("system", "RUN_FINISHED", "reconciliation_run", runId, runId,
                    Map.of("status", status, "decisions", String.valueOf(total), "invariantsOk", String.valueOf(violations.isEmpty())));
            metrics.timer("recon.run.duration").record(java.time.Duration.ofNanos(nanos));
        } catch (RuntimeException e) {
            log.error("Could not finalise run {}", runId, e);
            jdbc.update("UPDATE reconciliation_run SET status = 'FAILED', finished_at = now(), message = ? WHERE id = ?", "finalisation failed: " + e.getMessage(), runId);
        }
    }

    /** A JVM that died mid-run leaves status RUNNING, which would block every new run forever. Single-instance assumption. */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedRuns() {
        int n = jdbc.update("UPDATE reconciliation_run SET status = 'FAILED', finished_at = now(), message = 'interrupted by application restart; resume it' WHERE status = 'RUNNING'");
        if (n > 0) log.warn("{} run(s) were left RUNNING by a previous process and were marked FAILED (resume them via the API)", n);
    }
}
