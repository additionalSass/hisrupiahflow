# HisRupiahFlow v1.0

HisRupiahFlow is an IDR-only digital wallet and person-to-person transfer simulator Fullstack toy project thought and made by me, **additionalSass**, with obvious oversimplification of so many interesting ideas and assistance of generative AI. I tried my best to learn more about how wallets work BTS 'in a nutshell', especially how money is transferred, recorded, and kept track of in a database. One possible scenario is that Johnny Cetar can start at zero, basically an empty wallet, top up Rp10.000.000 from Mock Bank, pay Sari by account number or QR, and withdraw to his synthetic bank account. Every balance change writes a balanced journal entry in PostgreSQL, allowing an administrator to trace a transaction from the wallet receipt to the separate bank statement. 

Account registration and password reset are not implemented yet, so please use the prepared demo accounts and the password stored in the local **.env** file. This full-stack toy project primarily uses Java Spring Boot, PostgreSQL, TypeScript, and React as part of its technological stack. The wallet backend practically follows a modular monolithic architecture, with a separate Mock Bank service to simulate extremely simplified external IDR banking operations.

This toy project was developed as an amateur exercise using AI-assisted programming (heavy vibe coding and code review). ChatGPT, in particular, was used to generate significant portions of the code, performance benchmark reports, and verification. I chose the main technology stack and thought and prompted how the APIs should handle transfers and top-ups in the project. As the named developer, I take responsibility for any significant attempt in human prompting, human reviewing, human understanding, human demonstration, human-led deployment, human explaining, and human modification of the implementation.

![Website User Interface Preview](./docs/images/pfscreenshot1.jpg)

## Getting started
Follow the Docker Compose instructions down below to run the project locally.

For local demonstration, the expected URLs used are as follow:
- Website: **https://localhost:8443**
- Test email inbox (Mailpit): **http://localhost:8025**

Sign in as **johnny**, **sari**, **budi** or **admin** using the **DEMO_PASSWORD** in the generated **.env** file. Click **Send code** and check the Mailpit interface for your simulated email OTP.

See the setup instructions below for HTTPS certificates and testing with multiple accounts.

[Guided demo](docs/demo.md) · [Verification evidence](docs/verification.md) · [API contract](contracts/openapi.yaml) · [Basic architecture](docs/architecture.md)

## What is implemented

| Feature | Description |
|---|---|
| Digital wallet | A wallet is created after OIDC login and email OTP verification. Whole rupiah - synthetic and unreal - are stored as PostgreSQL BIGINT and passed through the API as decimal strings. Available, held and total balances are shown separately. |
| P2P transfers | Send money using a unique 12-digit wallet number or unreal QR code (camera or image upload). Users confirm the recipient before sending. Both the form and database check the available balance and transfer limits, with database locking. |
| History and receipts | Users can view their own transactions, receipts and ledger entries, choose recent recipients or send again. Admins can view all transactions and both sides of each journal entry. |
| Mock bank operations | Top up using a fixed-amount QR code. Withdrawals hold funds until the bank confirms success or failure. Full P2P refunds need the original recipient's approval. Bank returns are recorded as separate linked credits. |
| Mock bank integration | Mock Bank has its own database. Communication uses mTLS and PS256-signed notifications, with freshness and nonce checks, duplicate event protection, persistent jobs, limited retries and authenticated status checks. Receive and top-up QR codes have different purposes. |
| Reconciliation | Compares bank and wallet records, reconstructs ledger balances and supports reviewing findings. Runs daily at 00:15 WIB for the previous day or manually from Operations. CSV and manifest exports are available. Uploading a statement cannot credit a wallet. |
| Login and basic security | Keycloak, OIDC with PKCE, JDBC-backed sessions, CSRF protection and email OTP through Mailpit. Simulated P2P transfers of Rp2.000.000 or more, all withdrawals and refunds require fresh OTP approval. |

## Demo limits

| Setting | Amount |
|---|---:|
| Top-up | Rp1–Rp10.000.000 |
| Single outgoing payment | Rp1–Rp5.000.000 |
| Combined daily outgoing limit (WIB) | Rp10.000.000 |
| Starting balance per mock bank account | Rp15.000.000 |
| Transaction fees | Rp0 |

This is an amateur learning project, not a real financial service. All users, bank accounts and money are obviously not real. The simulated email test application includes all emails and has no login or logout. The QR codes are specific to this toy project, not official QRIS codes, and do not work with real Indonesian banking or e-wallet apps. There is currently no way to register and there is currently no way to reset password for this project, but they could be developed later.

## Local Windows with Docker

1. Extract the ZIP. Run commands from the directory containing this README and **compose.yaml**. Install Docker Desktop with its Linux/WSL 2 backend, Python 3, JDK 21 and OpenSSL. The bootstrap calls **keytool** and **openssl** from your PATH. OpenSSL from a Git for Windows installation can be used from Git Bash or added to PATH. [Docker Desktop for Windows](https://docs.docker.com/desktop/setup/install/windows-install/)
2. In PowerShell run the following commands. Set Docker Desktop to use Linux containers and allow time for the first dependency download and realm import.

~~~powershell
py -3 tools/bootstrap.py
docker compose config --quiet
docker compose up --build -d
docker compose ps
docker compose logs --tail=80 wallet bank keycloak
~~~

3. Open **https://localhost:8443**. For the demo browser, trust the generated public CA certificate in **.runtime/authority/ca.crt**. A personal test browser profile is convenient. Keep the neighboring private key private. On Windows, importing the public certificate into the current user’s trusted root store also enables trusted camera access on this machine. Remove the demo CA when finished if you imported it.
4. Sign in with **johnny**, **sari**, **budi** or **admin**. Read the generated **DEMO_PASSWORD** from the local **.env** file. Click **Send code** and retrieve the matching email at **http://localhost:8025**. Use a separate browser profile or private window per identity. Mailpit is an operator-visible test inbox.

~~~powershell
docker compose logs -f wallet bank
docker compose stop
docker compose start
docker compose down
~~~

A normal **docker compose down** preserves the named database volume. Bootstrap can be rerun for the same origin and preserves its secrets. Keep **.env** and **.runtime** together with any database you intend to reuse. A fresh extracted directory with its own Compose project name and a different free port gives you a second isolated demo. The database initialization scripts run on the first start of an empty volume.

## Local Windows without Docker

Install a full JDK 21, Node.js 24, Python 3, PostgreSQL 18 server and client tools, OpenSSL, the Keycloak 26.4.7 ZIP distribution, and the Mailpit v1.26.0 Windows binary. Start the PostgreSQL service first. Use a fresh local PostgreSQL instance where the bootstrap administrator can create roles and databases.

~~~powershell
py -3 tools/bootstrap.py
py -3 -m venv .venv
.\.venv\Scripts\python -m pip install -r infra\db\requirements.txt
$env:PGHOST = "127.0.0.1"
$env:PGPORT = "5432"
$env:PGUSER = "postgres"
$env:PGPASSWORD = Read-Host "Local PostgreSQL bootstrap password"
.\.venv\Scripts\python infra\db\native-init.py
Remove-Item Env:PGPASSWORD
.\mvnw.cmd -B -DskipTests package
Push-Location web
npm ci
npm test
npm run build
Pop-Location
$env:KC_HOME = "C:\tools\keycloak-26.4.7"
$env:MAILPIT_BIN = "C:\tools\mailpit\mailpit.exe"
.\.venv\Scripts\python tools\native.py
~~~

Set **JAVA_HOME** to the JDK directory if Java on PATH is a runtime-only installation. The native launcher stages the built JARs for each launch, starts Keycloak, Mailpit, both Java applications and the local HTTPS edge, and writes logs into **.runtime/logs**. Stop it with Ctrl+C. The application and email URLs are the same as in the Docker setup. To refresh native code, rebuild the affected JAR or frontend and restart the launcher. Native integration tests can use a dedicated PostgreSQL test database as described below.

## Linux VM or workstation

For Compose, install Docker Engine with its Compose plugin, Python 3, JDK 21 and OpenSSL. On Ubuntu, use Docker’s current distribution-specific installation instructions. Run these commands as a user already authorized to use Docker. [Install Docker Engine on Ubuntu](https://docs.docker.com/engine/install/ubuntu/)

~~~sh
python3 tools/bootstrap.py
docker compose config --quiet
docker compose up -d --build
bash tools/wait-ready.sh
docker compose logs --tail=80 wallet bank keycloak
~~~

For native Linux use the same dependency versions as the native Windows path. Set **KC_HOME** and **MAILPIT_BIN** to the extracted Linux distributions. The following assumes a running PostgreSQL service and suitable administrator credentials in the PostgreSQL client environment or password file.

~~~sh
python3 tools/bootstrap.py
python3 -m venv .venv
.venv/bin/python -m pip install -r infra/db/requirements.txt
export PGHOST=127.0.0.1 PGPORT=5432 PGUSER=postgres
.venv/bin/python infra/db/native-init.py
./mvnw -B -DskipTests package
(cd web && npm ci && npm run build)
export KC_HOME=/opt/keycloak-26.4.7
export MAILPIT_BIN=/usr/local/bin/mailpit
.venv/bin/python tools/native.py
~~~

## AWS, GCP and Azure

The deployment unit for all three is assumed to be one Linux VM with the Compose stack and persistent local PostgreSQL storage. A 4-vCPU x86-64 VM with at least 8 GiB RAM and 30 GiB of disk is a starting configuration for builds and demos.

| Provider | VM setup and access |
|---|---|
| AWS | Create an Ubuntu EC2 instance with a persistent EBS volume. Select a key pair and restrict SSH in its security group to your administration source, or use an existing approved session tunnel. Copy the project to the instance and follow the Linux Compose steps. Ubuntu images commonly use the **ubuntu** SSH user. [EC2 connection options] |
| GCP | Create an Ubuntu Compute Engine VM with a persistent boot disk. Use OS Login or your configured SSH identity and restrict the VPC firewall to the chosen administration path. Run the Linux Compose steps. A **gcloud compute ssh** tunnel can pass the two local port forwards after **--**. |
| Azure | Create an Ubuntu virtual machine with a managed disk and an SSH public key. Use the admin username selected at creation. Limit SSH in its network security group to your administration source or use your existing Bastion configuration. Run the Linux Compose steps and forward the wallet and mail ports. |

Keep the default origin on the VM. From your workstation an SSH tunnel makes the browser use the same localhost origin registered with Keycloak. Use the public CA certificate for this particular VM in your demo browser.

~~~sh
ssh -N -L 8443:127.0.0.1:8443 -L 8025:127.0.0.1:8025 USER@VM_HOST
~~~

PostgreSQL, Mailpit SMTP, Keycloak’s internal port and partner listeners need no public ingress. The Compose edge and Mailpit web UI bind to loopback by default. For a physical phone on your own test LAN, start a fresh instance with a DNS name reachable by the phone, run **python3 tools/bootstrap.py --host YOUR_TEST_HOST --port 8443**, set **EDGE_BIND=0.0.0.0** for Compose, and trust that instance’s public CA on the phone. Keep the mail inbox on the operator’s machine. The chosen hostname must match the certificate and OIDC redirect URI.

## Database, configuration and recovery

| Database | Owner and role | State |
|---|---|---|
| **hrf_wallet** | **wallet_owner** migrates the schema. **wallet_app** runs requests and workers. | Wallets, positions, journals, payment states, limits, session and OTP records, rail jobs, inbox, evidence and audits. |
| **hrf_bank** | **bank_owner** | Synthetic bank accounts, cash movements, order references and event delivery state. |
| **hrf_identity** | **keycloak_owner** | Keycloak realm, users and identity-provider state. |

**infra/db/init.sql** creates roles and databases. Flyway applies versioned wallet and bank migrations at startup. The application role can execute tightly scoped posting functions. PostgreSQL rejects its attempts to update balances or journal lines directly. The bank exports CSV from its own database. The wallet has no credentials for that database.

Bootstrap creates **.env** with the public origin, database passwords, identity-client secret, OTP pepper, PKI store password and demo login password. It generates separate identities for the edge, wallet and bank, and a separate bank signing key. Native overrides include **PGHOST**, **PGPORT**, **KC_HOME**, **MAILPIT_BIN** and **JAVA_HOME**. Compose sets the internal service names, PKI paths and JDBC URLs in **compose.yaml**. Set **DEMO_CONTROLS=false** on the wallet to disable choosing failure scenarios and manually requesting a bank return.

To back up a native stack, stop application writers and leave PostgreSQL running. With PostgreSQL 18 client tools on PATH, point the usual **PGHOST**, **PGPORT**, **PGUSER** and **PGPASSWORD** or password file at the intended database administrator.

~~~sh
python3 tools/backup.py backup backups/wallet-demo
# On a separate, newly initialized cluster with the same three roles and database owners
python3 tools/backup.py restore backups/wallet-demo
~~~

The backup contains identity and session data. Keep backups private and save the matching **.env** and **.runtime** securely. Restore refuses a destination that already contains user tables. For Compose operators, the database container includes **pg_dump**, **pg_restore** and **psql**. For example, **docker compose exec postgres psql -U postgres -d hrf_wallet** opens a SQL inspection session.

## API and verification commands

The OpenAPI file documents the wallet, admin and partner operations. The browser enters OIDC through **/oauth2/authorization/keycloak**. For a cookie-authenticated client, **GET /api/v1/session** returns the CSRF token. Supply it as **X-CSRF-TOKEN** on mutations and retain the same **Idempotency-Key** whenever retrying an ambiguous monetary request. The session must already have passed its login email OTP.

~~~sh
curl --cacert .runtime/authority/ca.crt https://localhost:8443/actuator/health
# jar.txt is a private cookie jar from your own authenticated demo session.
curl --cacert .runtime/authority/ca.crt -b jar.txt https://localhost:8443/api/v1/me/wallet
curl --cacert .runtime/authority/ca.crt -b jar.txt \
  -H "X-CSRF-TOKEN: $HRF_CSRF" -H "Content-Type: application/json" \
  -H "Idempotency-Key: demo-topup-0001" -d '{"currency":"IDR","amount":"10000000"}' \
  https://localhost:8443/api/v1/top-ups
~~~

**Java tests.** **./mvnw verify** uses a PostgreSQL Testcontainer by default. On Windows use **.\mvnw.cmd verify**. For Docker-free verification, create a fresh, dedicated database named **hrf_test** and set **HRF_TEST_JDBC_URL**, **HRF_TEST_DB_USER** and **HRF_TEST_DB_PASSWORD**. The test administrator needs permission to create the runtime role. The test suite refuses a database name without the **_test** suffix.

~~~sh
export HRF_TEST_JDBC_URL=jdbc:postgresql://localhost:5432/hrf_test
export HRF_TEST_DB_USER=postgres
./mvnw -B verify
(cd web && npm ci && npm test && npm run build)
~~~

**Browser tests.** Start a fresh demo with zero wallet balances, then run the following. The suite logs in four identities, reads OTPs from Mailpit, checks receipt privacy and journal access, exercises both QR modes, and verifies clean and altered statements. It changes the synthetic balances. Use a fresh demo volume or fresh native databases to repeat the full journey. **CHROMIUM_PATH** optionally selects a compatible installed Chromium executable.

~~~sh
cd web
npx playwright install chromium
npm run e2e
~~~

**.github/workflows/ci.yml** defines Java/PostgreSQL tests, the frontend build, Compose image builds and the browser suite. Native mTLS checks, performance profiles and measured results are documented separately. [Verification evidence](docs/verification.md)

## Source map

| Path | Contents |
|---|---|
| **backend/wallet-app/** | Java 21 Spring Boot wallet. Feature packages under **src/main/java/id/hisrupiahflow/**, runtime YAML and Flyway migrations under **src/main/resources/**, database and architecture tests under **src/test/**. |
| **backend/rail-contract/** | Shared partner records, exact money conversion, JWS verification and Java TLS utilities. |
| **simulators/mock-bank/** | Independent Spring Boot provider, PostgreSQL migrations, signed callback dispatcher and statement exporter. |
| **web/** | HTML entry point, React and TypeScript screens, styles, simulated QR scanning, money tests, npm lockfile and Playwright configuration. |
| **contracts/** | OpenAPI YAML for the public and partner APIs. |
| **infra/db/** and **infra/edge/** | Database bootstrap and Compose HTTPS routing. |
| **tools/** | Secret and local CA generation, native launcher, readiness, backup/restore and peer-authentication checks. |
| **tests/e2e/** and **tests/performance/** | Browser demo, virtual-camera input, authenticated session preparation and k6 workload. |
| **docs/** | Accounting architecture, guided demo, verification results and limitations. |
| **compose.yaml**, **Dockerfile**, **web/Dockerfile**, **.github/workflows/ci.yml** | Local deployment, builds and continuous integration. Maven Wrapper and the root POM build the two executable applications and shared library. |

The source map and commands above describe the delivered implementation. Compose and the Dockerfiles pin their external images to multi-platform registry digests.
