package com.example.reconciler.engine.allocation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Finds sets of 2..maxSize invoices whose outstanding amounts add up EXACTLY to a payment (bounded subset-sum, in minor units).
 * Exponential in the worst case, so it is bounded twice: at most POOL_LIMIT invoices are considered and subsets have at most
 * maxSize members: at most sum_{k<=maxSize} C(POOL_LIMIT,k) combinations (pruned by the running sum). Stops after two solutions,
 * because "more than one" already means "ambiguous -> review".
 */
public final class MultiInvoiceAllocator {

    public static final int POOL_LIMIT = 25;

    public record Item(long invoiceId, long remainingMinor) {}

    private final int maxSize;

    public MultiInvoiceAllocator(int maxSize) {
        this.maxSize = maxSize;
    }

    /** Up to two distinct subsets (lists of invoice ids, ascending) summing to target. */
    public List<List<Long>> findSubsets(long targetMinor, List<Item> items) {
        List<Item> pool = new ArrayList<>();
        for (Item i : items) {
            if (i.remainingMinor() > 0 && i.remainingMinor() < targetMinor) { // a single invoice is the normal case, not multi
                pool.add(i);
            }
        }
        pool.sort(Comparator.comparingLong(Item::remainingMinor).reversed().thenComparingLong(Item::invoiceId));
        if (pool.size() > POOL_LIMIT) {
            pool = pool.subList(0, POOL_LIMIT);
        }
        List<List<Long>> solutions = new ArrayList<>();
        search(pool, 0, targetMinor, new ArrayList<>(), solutions);
        return solutions;
    }

    private void search(List<Item> pool, int start, long remaining, List<Long> chosen, List<List<Long>> out) {
        if (out.size() >= 2) {
            return;
        }
        if (remaining == 0) {
            if (chosen.size() >= 2) {
                List<Long> sorted = new ArrayList<>(chosen);
                sorted.sort(Long::compare);
                out.add(sorted);
            }
            return;
        }
        if (chosen.size() >= maxSize) {
            return;
        }
        for (int i = start; i < pool.size(); i++) {
            Item it = pool.get(i);
            if (it.remainingMinor() > remaining) {
                continue; // pool sorted descending: smaller items may still fit
            }
            chosen.add(it.invoiceId());
            search(pool, i + 1, remaining - it.remainingMinor(), chosen, out);
            chosen.remove(chosen.size() - 1);
            if (out.size() >= 2) {
                return;
            }
        }
    }
}
