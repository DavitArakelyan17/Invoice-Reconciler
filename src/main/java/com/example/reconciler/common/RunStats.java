package com.example.reconciler.common;

import java.util.concurrent.atomic.LongAdder;
import org.springframework.stereotype.Component;

/** Cheap counters that show WHERE a run spends its time (summed over threads) and how often the fast posting path fell back. */
@Component
public class RunStats {

    public final LongAdder loadNanos = new LongAdder();
    public final LongAdder decideNanos = new LongAdder();
    public final LongAdder postNanos = new LongAdder();
    public final LongAdder resolveReadNanos = new LongAdder();
    public final LongAdder resolveNanos = new LongAdder();
    public final LongAdder resolveWriteNanos = new LongAdder();
    public final LongAdder bulkPages = new LongAdder();
    public final LongAdder fallbackPages = new LongAdder();

    public void reset() {
        loadNanos.reset();
        decideNanos.reset();
        postNanos.reset();
        resolveReadNanos.reset();
        resolveNanos.reset();
        resolveWriteNanos.reset();
        bulkPages.reset();
        fallbackPages.reset();
    }

    public String summary() {
        return String.format(java.util.Locale.ROOT,
                "step 1: read payments %.1f s, resolve clients %.1f s, write %.1f s; step 2: load work units %.1f s, engine decisions %.1f s, database posting %.1f s (all summed over threads); pages posted in bulk %d, pages that fell back to per-decision posting %d",
                resolveReadNanos.sum() / 1e9, resolveNanos.sum() / 1e9, resolveWriteNanos.sum() / 1e9, loadNanos.sum() / 1e9, decideNanos.sum() / 1e9, postNanos.sum() / 1e9, bulkPages.sum(), fallbackPages.sum());
    }
}
