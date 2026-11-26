# Release verification

**25 November 2026, Asia/Jakarta.** The release was exercised as a native Linux stack with Java 21, Spring Boot 4.1.3, PostgreSQL 18.7, Keycloak 26.4.7, Mailpit 1.26.0, Node 24, the production Vite bundle and Chromium. PostgreSQL ran on TCP. The bank and wallet had independent credentials and databases. The browser went through the HTTPS edge, OIDC redirects and email OTP. The runtime role performed monetary writes through the migration-owned posting functions.

## Executed checks

| Check | Evidence |
|---|---|
| Maven build and default correctness suite | All three Maven modules built. Thirteen Java tests passed: ten PostgreSQL integration and concurrency tests, two money/signature tests, and one architecture test. The large benchmark has its own opt-in run. |
| PostgreSQL migrations and privileges | An empty database migrated successfully. Empty and unbalanced journals failed at commit. The runtime database role could not directly update monetary positions. A rollback after the posting call left both wallets and the journal unchanged. |
| Concurrency | Two simultaneous Rp800.000 spends against Rp1.000.000 yielded one success and one decline. Simultaneous opposite-direction transfers completed. Concurrent identical command keys returned one posting. A changed payload with a reused key was rejected. The suite checked the daily cap, exact MFA threshold, and release of a reservation against its original Jakarta day. |
| Provider and security | Verified PS256 signatures and freshness, duplicate delivery, old pending after settlement, and amount-conflict quarantine. A live TLS probe accepted the wallet certificate at Mock Bank, rejected missing and incorrect peers, and rejected an invalid signature at the wallet callback. |
| Frontend | Strict TypeScript and the Vite production build completed. All three JavaScript money tests passed, including rendering a whole rupiah amount above JavaScript Number’s exact integer range. |
| Browser | Both Playwright journeys passed in a clean stack. They covered OIDC login, mailbox OTP, Rp10.000.000 top-up, manual and image-scanned P2P, high-value approval, over-balance rejection, failed and delayed payouts, full refund, bank return, access isolation, reconciliation and logout. A generated Y4M video device exercised the live-camera decoder. After the load run, two consecutive pages of 100 personal journals had no overlap. Budi could not use Johnny’s journal cursor. The session cookie had both Secure and HttpOnly flags. |
| Independent settlement | Before the optional bank return, Johnny held Rp6.500.000 and Sari held Rp2.000.000. Clearing was Rp8.500.000. The clean batch had zero findings. Importing a separately hashed payout that differed by Rp1 generated a mismatch without changing wallet balances. |
| Restore | All three databases were dumped and restored to another initialized PostgreSQL 18 cluster. After the bank return and the short HTTP load run, restored wallet liabilities totaled Rp10.000.000, held funds were zero, there were zero unbalanced journals, and the identity database retained the four demo users. |
| Packaging and contracts | The 60-operation OpenAPI 3.1 document passed schema validation. Docker Compose parsed the six-service configuration with generated settings and pinned image digests. A fresh extraction built both executable JARs, installed the locked npm dependencies, passed the money tests and produced the Vite bundle. The Maven Wrapper downloaded and verified its pinned Maven 3.9.11 distribution. |

## HTTP benchmark

k6 sent authenticated HTTPS requests through the edge and Spring’s session and CSRF filters. Two funded demo wallets sent Rp1 payments to each other. The 30-second profile targeted 20 confirmations and five history requests per second. **601 payments posted, 151 history reads succeeded, and zero iterations were dropped.** The run recorded **15.49 ms p95 for confirmation** and **18.12 ms p95 for history**. These are local measurements on the two active accounts. On the million-line corpus the separate service benchmark completed 6.000 confirmations and 1.500 history reads in five measured minutes with zero position mismatches. [Service benchmark, percentiles and query plan](performance.md)

To repeat the HTTP profile after funding both accounts, install k6 and install Chromium with Playwright as described in the README. The session preparation script completes the real login flow for both accounts. The output contains short-lived private session cookies and CSRF tokens.

~~~sh
node tests/performance/sessions.mjs
SESSIONS_FILE="$PWD/.runtime/load-sessions.json" DURATION=30s k6 run tests/performance/confirm.js
~~~

Run **python3 tools/check-partner.py** against a running native stack to repeat the certificate and webhook rejection checks. The Compose bank and callback ports are private. To run the correctness suite against your native PostgreSQL database, follow the database and test instructions in the README.

## Environment coverage

| Target | Verification status |
|---|---|
| Linux, native services | Executed with real PostgreSQL, Keycloak, Mailpit, two JVMs, the native HTTPS edge and Chromium. Both database restore and browser flows exercised. |
| Linux VM using Docker Compose | Compose configuration validated. Launching the containers and the Nginx edge requires a Docker daemon. The verification environment denied daemon-socket access. |
| Windows with Docker Desktop | Setup is documented. Requires a Windows/Docker Desktop run to verify. |
| Windows without Docker | Setup and native launcher paths are documented. Requires a Windows run to verify JDK, PostgreSQL, Keycloak, mail and process behavior together. |
| AWS EC2, GCP Compute Engine and Azure VM | Single-VM setup and private access instructions are supplied. No provider infrastructure was provisioned during verification. |
| GitHub Actions, physical phone camera | Workflow supplied and its core native build/test commands exercised locally. The hosted workflow and a physical camera remain unverified. The camera test used Chromium’s virtual video device. |
