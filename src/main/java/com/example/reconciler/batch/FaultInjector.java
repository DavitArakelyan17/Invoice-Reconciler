package com.example.reconciler.batch;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * TEST SUPPORT for the restart requirement: when reconciler.fault.fail-after-batches = N > 0, the writer throws once, right AFTER
 * the N-th database transaction committed. That is the worst moment for a crash (money posted, Batch metadata not updated), so a
 * restart replays an already-committed unit and idempotency must make it a no-op. Disabled (0) by default.
 */
@Component
public class FaultInjector {

    private final int failAfter;
    private final AtomicInteger committed = new AtomicInteger();
    private volatile boolean fired;

    public FaultInjector(@Value("${reconciler.fault.fail-after-batches:0}") int failAfter) {
        this.failAfter = failAfter;
    }

    public void afterCommit() {
        if (failAfter > 0 && !fired && committed.incrementAndGet() >= failAfter) {
            fired = true;
            throw new IllegalStateException("Injected fault after " + failAfter + " committed batches");
        }
    }

    public void reset() {
        committed.set(0);
        fired = false;
    }
}
