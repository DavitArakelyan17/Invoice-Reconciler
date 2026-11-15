# Engine benchmark (generated, in-memory, no database)

Environment: Linux 6.18.44-fc-v310, Java 21.0.12.1, 2 logical CPUs, max heap 1494 MB.
Method: 1 warm-up + 5 timed runs per cell; seed 42; config defaults (autoThreshold 75).

## 1. Blocked engine, single thread vs parallel work units

| clients | invoices | payments | serial median (ms) | serial min-max (ms) | payments/s (serial) | parallel median (ms) | speed-up |
|---|---|---|---|---|---|---|---|
| 1000 | 3171 | 2000 | 110 | 95-165 | 18198 | 99 | 1.11x |
| 5000 | 15586 | 10000 | 473 | 456-648 | 21134 | 373 | 1.27x |
| 10000 | 31741 | 20000 | 1274 | 1243-1301 | 15696 | 1153 | 1.11x |

## 2. Naive O(P x I) baseline vs blocking (same rules, same hardware, single thread)

| clients | payments x invoices | pairs scored (naive) | naive median (ms) | blocked median (ms) | naive / blocked |
|---|---|---|---|---|---|
| 250 | 500 x 784 | 126656 | 977 | 15 | 66x |
| 500 | 1000 x 1554 | 512485 | 3700 | 28 | 130x |
| 1000 | 2000 x 3171 | 2087648 | 15581 | 69 | 225x |
| 2000 | 4000 x 6378 | 8907963 | 65872 | 134 | 492x |

(Naive pairs counted after the same-currency hard constraint; 3 timed runs per cell because the naive run is slow.)
