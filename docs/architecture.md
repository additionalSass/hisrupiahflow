# System and accounting
The wallet and Mock Bank are separate Spring Boot applications using separate PostgreSQL databases and credentials. We can say the wallet is a monolith. The wallet contains access, wallet, payments, bankrail, reconciliation, operations and core packages. The SQL posting routine owns all monetary writes. The rail-contract module shares message types, exact amount conversion, TLS and JWS handling. Keycloak owns passwords. Mailpit captures test email. Nginx serves the built frontend and routes the OAuth redirects and API under one public HTTPS origin. Native development uses a small Node HTTPS edge with equivalent routes.

| Event | Debit | Credit |
|---|---|---|
| Bank-funded top-up | Bank clearing asset | Wallet available liability |
| Internal P2P | Sender available | Recipient available |
| Reserve payout | Owner available | Owner held |
| Bank pays | Owner held | Clearing |
| Bank fails or a held payout is cancelled | Owner held | Owner available |
| P2P refund | Original recipient available | Original sender available |
| Bank returns a paid payout | Clearing | Owner available |

Every event uses positive whole rupiah. Each journal must balance at PostgreSQL commit time. Primary keys prevent the same account appearing twice in a journal. A partial unique index makes capture and release mutually exclusive. Wallet positions and receipts update in the same transaction. The runtime SQL role cannot write ledger lines or positions directly. Cross-wallet commands acquire position locks in ascending UUID order. A bank timeout keeps a submitted payout on hold. A full P2P refund is a new authorized debit requiring available funds. Reconciliation can flag or resolve evidence without issuing money.

## Boundaries

- Browser mutations use server-side JDBC sessions, CSRF and role/ownership enforcement. OIDC Authorization Code uses PKCE S256. An application OTP gates login, payouts, refunds and P2P from Rp2.000.000. A login code cannot approve a payment. Shared Mailpit demonstrates simulated second-factor delivery.
- Wallet and bank service identities use separate local certificates. The bank HTTPS listener and wallet callback listener both require client certificates. Callback signing uses a separate RSA PS256 key and Nimbus JOSE. A delivery nonce and timestamp protect the envelope. Stable event IDs protect business effects. Status inquiry uses the same inbox processor.
- On-us transfers take one PostgreSQL commit. Bank notifications may arrive later, twice or out of order. Database workers lease due work using SKIP LOCKED. Successful and exhausted operations remain inspectable. Fees are zero. The bank opens each synthetic external account with Rp15.000.000. Wallets open at zero.
- Day boundaries use Asia/Jakarta. Core APIs carry integer strings. Partner amounts end in .00. Receive QR payloads start with HRF1:R and select one recipient. A top-up QR binds a specific order and amount. These private QR formats work within the simulator.
- The current implementation uses browser Fetch and small React stateful screens. Vite bundles the UI and lazy-loads the QR decoder. The local PKI and shared test inbox are suitable for an isolated demo.
- The current implementation obviously lacks 'account registration' and 'password reset' features, so it could be improved there later (if needed).