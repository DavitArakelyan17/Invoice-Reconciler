# End-to-end benchmark, final measured runs (Spring Batch + PostgreSQL 17 in Docker)

Machine: Windows 10, Docker Desktop (7.8 GB), 4 logical CPUs, Java 21.0.11, max heap 4 GB. Timing excludes data loading.
Dataset: synthetic, seed 42, 10,295 clients, 31,741 invoices, 20,000 payments. Both runs: status COMPLETED, invariants clean, 85 pages posted in bulk, 0 fallbacks.

| run | wall-clock | step 1 (resolve) | step 2 (reconcile+post) | throughput |
|---|---|---|---|---|
| baseline: per-decision posting, sequential (2026-11-11) | 141.4 s | 19.4 s | 120.7 s | 141 payments/s |
| set-based page posting + 4 parallel pages (2026-11-12) | 28.5 s | 12.5 s | 14.9 s | 701 payments/s |
| + multi-row inserts, ordered ledger insert (2026-11-13, run 1) | 28.4 s | 13.1 s | 14.0 s | 705 payments/s |
| same, run 2 | 29.3 s | 12.9 s | 15.3 s | 683 payments/s |

An intermediate run of 44.3 s is NOT a result: it ended FAILED because the invariant check found a ledger-ordering bug (fixed, regression test PagePosterIT).

Where the time goes (run 2, summed over threads): engine decisions 2.4 s, loading work units 0.7 s, step-1 client resolution 2.3 s, step-1 database write 8.6 s, step-2 database posting 44.4 s (about 11 s per thread on 4 threads).
Reading: the matching engine is not the bottleneck (about 1.3 s for 10,000 clients in memory); the run is bound by database writes on a laptop where PostgreSQL (in a Docker VM) and the JVM share 4 CPUs.

Verdict against the brief's "10,000 accounts in 10 s": NOT met on this machine (about 28-29 s, about 3x over). Run-to-run spread is small (about 3 %). Not claimed anywhere as met.
