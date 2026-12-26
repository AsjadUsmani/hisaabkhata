# Hisaabdhara

A mobile-first digital khata for Indian small businesses. Project author — **Asjad Usmani** · <asjadusmani4@gmail.com>.

This branch is a development build. Use test data only. Account registration, local OTP and email verification, recovery, business creation, profile changes, device management and PIN or passkey locking run against Spring Boot and PostgreSQL. Verification codes are written to a private local directory. Nothing is sent to a real mobile number or email address.

The khata supports customer and supplier accounts, search, integer paise, credit limits, FIFO and manual allocation, date filters and immutable history. UPI receipts require the owner to check the bank deposit. A separate local gateway simulator accepts test payments through signed callbacks. See [ledger rules and checks](docs/khata.md).

## Start locally with Docker Desktop

Install Git and Docker Desktop with Linux containers and Compose. From a new directory, run the following in **Windows PowerShell**.

```powershell
git clone --branch feat/05-reminders https://github.com/AsjadUsmani/hisaabkhata.git
Set-Location hisaabkhata
powershell -NoProfile -ExecutionPolicy Bypass -File .\infra\setup.ps1
docker compose config --quiet
docker compose up --build
```

On **Linux or macOS**, run the following instead.

```sh
git clone --branch feat/05-reminders https://github.com/AsjadUsmani/hisaabkhata.git
cd hisaabkhata
sh infra/setup.sh
docker compose config --quiet
docker compose up --build
```

Run setup just once. It generates local secrets in `.env` and creates `.sandbox`. Keep both private. The server runs as UID 1000 by default. On Linux if your UID differs, give the server user write access to this one directory or override the server user in your local Compose override file. Do not make the inbox world-readable.

1. Wait for [API health](http://localhost:8080/actuator/health) to report `UP`. Open [Hisaabdhara](http://localhost:3000) using **localhost**. The configured origin must match exactly.
2. Choose **Create account**. Enter a test email and a unique password of at least 12 characters. Alternatively choose Mobile and use a test number.
3. The form shows the challenge filename. Read the matching `.sandbox/<challenge-id>.txt` in your checkout. Paste its contents within five minutes. Use the same procedure for password recovery. Tokens expire and are single-use. Remove old files after testing.
4. Choose **Add business**. Provide a name and type. The UPI ID is optional. Use the business list to open profiles and switch between them. Security lets you set a six-digit device PIN, lock the session, review devices or sign out everywhere. On supported browsers you can register a passkey in Security and use it for sign-in and unlock. Use localhost consistently, since passkeys are tied to the site.

5. Select **Add account**, choose Customer or Supplier and enter a name and mobile number. **More details** includes credit terms and tags. Select **You gave** to record credit and **You got** for a receipt. A supplier account shows **Bought on credit** and **You paid**.
6. Open an entry to correct it or reverse it with a reason. To settle a specific bill, open its credit and choose **Apply payment here**. To settle the oldest credit first, use **You got**. Use the filter above the history to check opening and closing balances. Open **More filters and saved views** in Accounts to save a view or see archived contacts.

7. From **Accounts**, choose **Reports**. Select a report and period, then open a non-empty figure to see its entries. Return to all results and choose PDF, Excel or CSV. The same formats are available in an individual ledger.
8. In a ledger, choose **Share statement**, select its lifetime and permissions, then **Create link**. Copy it into a private window on this device. Choose **I disagree with this entry** to submit a test dispute. Back in the owner window, revoke the link, then open **Accounts → Disputes**. See [Phase 3 checks and security](docs/reports.md) for expected results.

9. Open **Accounts → Payments** as the owner and choose **Enable test gateway**. In a customer ledger with a balance due, select **Request payment**, choose the sandbox and open the test link. Submit a test payment, then choose **Refresh payment** in the owner window. See [payment checks and limitations](docs/payments.md) for manual UPI confirmation, corrections, refunds and missing callbacks. **Use a test business only.** Simulations post real entries to that local ledger. A UPI QR can initiate an actual bank transfer. Do not pay it during testing.

10. Open **Customer reminders** in a customer ledger with credit due. Record test permission, preview recipients and queue a sandbox message. **Accounts → Reminders** includes rules, message history, opt-outs, estimated usage and owner alerts. [Phase 5 setup and tests](docs/reminders.md) explain the free options, sending hours and optional provider configuration. No external messaging credentials are required for local development.

Already running an earlier phase locally? Keep your existing .env and volume, fetch the new branch with `git fetch origin`, switch with `git switch feat/05-reminders` and run `docker compose up --build`. Flyway applies the new migration on startup. Use a fresh clone if your checkout contains local edits.

Run `docker compose logs -f server` to monitor startup. Use `docker compose down` to stop, and `docker compose up` to restart with the same data. **Destructive reset** — `docker compose down --volumes` permanently deletes the local database. Use only on a disposable development instance. Changing passwords in an existing .env does not change PostgreSQL roles in a previously created volume.

## Run the Spring server from Eclipse or the command line

For PDF generation on headless Linux install fontconfig and a system font. Use Temurin JDK 25, the included Maven Wrapper (3.10.3), Node 26.15.1 and pnpm 12.30.1. These instructions assume the root setup script has already run. Stop the full stack first to free ports 8080 and 3000. Start only its infrastructure with `docker compose up -d --wait db redis`.

**PowerShell** from the repository root

```powershell
Get-Content .env | ForEach-Object {
  $name, $value = $_ -split '=', 2
  [Environment]::SetEnvironmentVariable($name, $value, 'Process')
}
$env:DB_URL='jdbc:postgresql://127.0.0.1:55432/khata'
$env:REDIS_PORT='56379'
$env:HD_INBOX=(Resolve-Path .sandbox).Path
$env:HD_SANDBOX='true'
$env:HD_ORIGIN='http://localhost:3000'
Set-Location server
.\mvnw.cmd spring-boot:run
```

**POSIX shell** from the repository root

```sh
set -a
. ./.env
set +a
export DB_URL=jdbc:postgresql://127.0.0.1:55432/khata REDIS_PORT=56379
export HD_INBOX="$PWD/.sandbox" HD_SANDBOX=true HD_ORIGIN=http://localhost:3000
cd server
./mvnw spring-boot:run
```

In Eclipse, use your personal workspace, **File → Import → Maven → Existing Maven Projects**, select the `server` directory and choose JDK 25. Set the variables above in the Java launch configuration, including all three generated values from .env. Run `com.asjadusmani.hisaabdhara.Hisaabdhara`. Never save shared launch files containing local secrets.

**Frontend** in a second terminal at the root

```sh
npm install --global pnpm@12.30.1
pnpm --dir web install --frozen-lockfile
pnpm --dir web dev
```

Open [the local component gallery](http://localhost:3000/components) in development. The frontend proxies `/api/v1` to the Spring server. An incorrect origin causes 403 errors. If Java fails to start, check `java -version`, database credentials and whether the database was initialised with `infra/bootstrap.sh`. Do not use a superuser for application queries.

## Settings

| Variable | Meaning |
|---|---|
| DB_OWNER_PASSWORD / DB_APP_PASSWORD | Separate migration and runtime database credentials |
| HD_SECRET | Durable 32-byte base64 secret used for protected data and lookup keys. Losing it breaks access to existing records |
| DB_URL / DB_OWNER | JDBC address and migration role, default postgres |
| REDIS_HOST / REDIS_PORT | Redis for challenges and throttling |
| HD_ORIGIN / HD_API | Allowed browser origin and build-time Next.js API proxy target |
| HD_SANDBOX / HD_INBOX | Local verification inbox and test gateway availability. Owners enable the simulator per business. Unconfigured live verification fails closed |
| HD_BUCKET / HD_S3_REGION / HD_S3_ENDPOINT | Private export bucket, region and optional HTTPS endpoint outside the sandbox. See [storage setup](docs/reports.md#storage-and-operations) |

## Checks

- From `server`, run `./mvnw test` or `.\mvnw.cmd test`. Testcontainers requires Docker. It starts isolated PostgreSQL 19.0 and Redis 8.12.2. The integration suite can also use `HD_TEST_EXTERNAL=true` with the same environment variables pointed at a **fresh disposable database and Redis** with the restricted `hd_app` role pre-created. Tests write synthetic users.
- At the root, run `pnpm --dir web test`, `pnpm --dir web check` and `pnpm --dir web build`.
- With the local stack running, run `pnpm --dir web exec playwright install chromium` then `pnpm --dir web e2e`. The browser tests read the local sandbox files. Never target a production server.
- Install and regenerate the API types with `pnpm --dir contracts install --frozen-lockfile` and `pnpm --dir contracts generate`. The isolated generator uses TypeScript 5.9.3 for its compiler API. The app uses TypeScript 7.1.2. Keep the generated file under source control.

For the optional million-row search check see [directory performance](docs/khata.md#optional-directory-performance-check).

## Extension rules

Add each feature under its domain package in `server/src/main/java/com/asjadusmani/hisaabdhara` and its UI under `web/src/features`. Reuse the shared HTTP client, theme tokens, form controls and request state. A transactional service must establish a verified business scope before reading tenant data. Use compound tenant keys, forced row security, server role checks, command deduplication and audit events for financial writes. Keep schema changes in new Flyway migrations. Update the released OpenAPI slice and both positive and negative tests.

## Current boundaries

Use synthetic data through the launch review. Encrypted exports and the payment gateway simulator can run locally. The manual UPI flow cannot verify bank deposits. The local reminder inbox is encrypted. Live email and browser push are optional and off by default. External authentication, live payment gateways, automated SMS and WhatsApp delivery, production backups and launch review remain outstanding. PostgreSQL 19 is newer than the versions verified by the Boot-managed Flyway release. Local migration tests are required on each schema change. See the PR for current test results and outstanding scope.
