# Phase 3 review guide

## Check a statement in the sandbox

Follow the [startup guide](../README.md) with disposable data. Open an empty customer ledger as the owner.

1. Enter ₹800.50 using **You gave**, with a due date of today. Enter ₹300 via **You got** with UPI as the payment mode. Choose all dates and all payment modes.
2. Check opening ₹0, given ₹800.50, got ₹300 and closing ₹500.50. Download each format. The file contains the same figures in INR to two decimal places. A change of −300.00 reduces the balance. Excel preserves exact amounts as text, including values beyond spreadsheet numeric precision.
3. Open **Accounts → Reports**. **To receive** and the **0–30 days** ageing band should each show ₹500.50 if this is the only account. Open the figures. The balance includes two movements. Ageing shows the remaining ₹500.50 on the original credit. Daily collections show ₹300. Check the CSV, Excel and PDF for the same period.
4. From the ledger, create a statement link with PDF and disputes enabled. Use a private window on the same computer for a localhost link. The link holder can read this account within its dates, including the opening balance. The customer name, contact details, notes, internal references and staff IDs stay private. Only share a link with the intended recipient.
5. Record another receipt in the owner window. Reload the customer page. The original statement still closes at ₹500.50. A later statement needs a fresh link.
6. Dispute one visible entry in the customer window. Open **Disputes** as the owner and record a decision. A decision never changes the balance. Use a separate ledger correction if required.
7. Revoke the link, then reload the customer page and try the original link again. Both must fail. Revocation blocks future requests, including PDF downloads. It cannot retrieve copies already downloaded or immediately erase content already displayed.

## How to interpret reports

Dates are inclusive in Asia/Kolkata. Reports include archived accounts with ledger history. Opening balances, discounts and reversals appear as adjustments in the statement summary. A payment-mode filter shows excluded net movements separately so that the closing balance still reconciles. Sharing requires all payment modes.

| View | Calculation |
| --- | --- |
| Receive and pay | As of the end date, sum positive customer and supplier balances separately. Show advances separately. |
| Ageing | Replay credit allocation at the end date. Separate undated and future dues. Count days 0–30, 31–60, 61–90 and 91 onward without overlap. |
| Top debtors | Rank positive customer balances at period end. |
| Daily and monthly collections | Customer receipts net of reversals dated in the range. |
| Cash flow | Customer receipts less supplier payments across payment modes, with reversals on their effective dates. |
| Payment modes | Separate net receipts and payments by mode. |
| Staff activity | Count movements and show signed balance changes by membership and account type. The short identifier is displayed until the staff directory is available. |

Statement pagination carries the account sequence. Business report pagination, entry details and exports carry the same encrypted PostgreSQL visibility snapshot for up to 30 minutes. Refresh to start a new report. Later and concurrently uncommitted postings stay outside the original snapshot, including backdated entries. Display names are read from the current profile. Reports use integer paise throughout. Only the relative chart width is scaled for display.

## Permissions and private links

- Owners can read reports and export. Other memberships require the VIEW_TOTALS grant to read business reports and EXPORT for files. Exporting a business report requires both. Staff access remains limited to assigned accounts. Changes to assignments invalidate existing report and export access.
- Owners and managers can issue or revoke links and review disputes. The server checks the account, date range, expiry and snapshot before issue. API lifetime is at most 30 days. The interface offers 1, 7 or 14 days. PDF and dispute permissions are independent.
- The secret travels in the URL fragment. The browser removes it and exchanges it through a POST for a 15-minute HttpOnly cookie. Each read requires the matching link ID from that tab. Opening a different link in the same browser replaces the public session. Reopen the original link after expiry while the link itself is valid.
- Redis limits token exchange, statement reads, disputes and file requests. Public responses disable caching and indexing. Run behind HTTPS with a trusted proxy in any networked environment. Keep raw URLs, request bodies and cookies out of logs.

## Storage and operations

Compose explicitly uses the encrypted PostgreSQL sandbox. For a separate deployment with sandbox mode disabled, configure HD_BUCKET, optionally HD_S3_REGION (default ap-south-1) and HD_S3_ENDPOINT (HTTPS only, for compatible storage). Provide credentials via the AWS SDK default provider chain. Restrict the service to reading, writing and deleting objects in its private prefix. Block public access and configure lifecycle cleanup including obsolete object versions. Never commit credentials. Test the chosen bucket and deletion behavior before launch.

The request freezes the selected rows and creates a job and outbox record together. A scheduled worker with ShedLock generates encrypted files. Jobs expire after 30 minutes. Failed generation is retried up to three total attempts. Expired objects are removed by the worker. Downloads go through Spring so that role changes and revoked links remain enforceable. The owner download ticket is a path-scoped cookie valid for 60 seconds. The customer PDF requires the original public session. Each export is limited to 10,000 data rows. Choose a shorter period for larger statements.

V5 adds a posting transaction ID to existing ledger rows. Plan for a table rewrite and lock time on a large installation. Use a tested backup before applying the migration to valuable data. The integration tests exercise PostgreSQL row security, file parsing, idempotency and access changes. Playwright exercises both desktop light and 360 px dark layouts. No payment collection or message delivery is part of this phase.
