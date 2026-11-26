# Performance and query behavior

The source includes two workloads. The HTTP profile measures the public endpoint through the browser session and CSRF boundary. The database-volume profile measures the command and history services using the application’s eight-connection Hikari pool and a fresh PostgreSQL database containing 10.000 funded wallets and 1.000.000 journal lines.

The service benchmark seeds 500.000 balanced two-line funding journals in batches, with PostgreSQL constraint triggers enabled. It uses a privileged fixture connection for setup, then the restricted **wallet_app** role for measured requests. Each P2P confirmation claims its command key, locks both wallets, checks funds and allowance, posts both sides, and updates the receipt in one commit. An independently timed history request reads a 50-item keyset page. At completion, the benchmark reconstructs available balances from the journal and checks each wallet position.

## Measured result, 25 November 2026

The Linux execution host exposed 9 logical CPUs on an Intel Xeon Platinum 8573C and 9.73 GiB of memory. PostgreSQL 18.7 served 10.000 wallets and initially 1.000.000 journal lines. After 120 seconds of warm-up, the five-minute measured interval completed **6.000 confirmed P2P transfers and 1.500 history reads**, with zero errors and zero reconstructed-position mismatches. A run on the originally proposed 4-vCPU, 8-GiB host remains unverified.

| Timed service operation | p50 | p95 | p99 |
|---|---:|---:|---:|
| P2P confirm with idempotency and commit | 4.700 ms | 7.452 ms | 13.782 ms |
| Personal transaction history | 2.763 ms | 4.936 ms | 8.946 ms |

The final corpus contained 508.400 journals and 1.016.800 journal lines. A subsequent plan for a representative 50-row participating-wallet history query used both **payment_owner** and **payment_recipient**. After database restart it took 5.497 ms of execution time, with 163 shared-buffer hits and 169 shared-buffer reads. Data distribution, cache warmth and hardware affect these results. [Machine-readable results](benchmark.json)

## Repeat the service benchmark

Use a fresh, dedicated PostgreSQL database with a name ending in **_bench_test**. Reserve several GiB for indexes, journal data and PostgreSQL WAL. Use the same major version and local settings when comparing runs. Supply credentials for an administrator capable of migrations and for the runtime role. On a fresh standalone cluster, create the **wallet_app** login and set its password before running if password authentication is required.

~~~sh
export HRF_BENCHMARK=true
export HRF_TEST_JDBC_URL=jdbc:postgresql://localhost:5432/hrf_bench_test
export HRF_TEST_DB_USER=postgres
# Supply HRF_TEST_DB_PASSWORD and HRF_BENCH_APP_PASSWORD through your local environment.
./mvnw -pl backend/wallet-app -am -Dtest=WalletBenchmarkTest -Dsurefire.failIfNoSpecifiedTests=false test
~~~

Default timing is two minutes of warm-up followed by five minutes at 20 P2P confirmations/s and five history reads/s. **HRF_BENCH_WARM_SECONDS** and **HRF_BENCH_SECONDS** can shorten a local experiment. The benchmark writes **backend/wallet-app/target/benchmark.json**. Report percentiles, errors and invariant checks together. TLS, OIDC, browser rendering and the external bank are outside this service measurement. The independent HTTP run includes TLS, Spring Security and CSRF.

## Database design behind the measurement

- Payment history indexes cover owner or recipient plus the descending creation timestamp and UUID. The cursor carries the same two fields. Receipt lookups and journal references use primary or unique indexes.
- Durable workers claim due records with SKIP LOCKED. A bank request happens outside the ledger transaction. Wallet row locks are acquired in ascending UUID order on every monetary path.
- Inbox event IDs, provider movement references, hold resolution and posted refunds have database uniqueness guards. Journal lines are indexed by account and journal. Rebuilding the clearing asset from immutable lines avoids updating one global row for every external payment.
- The pool is bounded at eight connections for the wallet. Query plans, contention, worker backlog and pool wait are better guides for tuning than increasing the pool without a measurement.

The implementation uses indexed owner and recipient access paths for transfer history. To inspect a new distribution, run **EXPLAIN (ANALYZE, BUFFERS)** on a representative read query using a known wallet UUID. Execute on the isolated benchmark database. Store the row estimate, actual rows, buffer reads and plan with the hardware and fixture size used.
