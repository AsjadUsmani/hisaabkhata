# Phase 2 review guide

This change builds on `feat/01-foundation`. Review the foundation first. The setup and test commands are in the [README](../README.md). The current operations are in [OpenAPI](../contracts/api.yaml).

## Directory and privacy

Use **More filters and saved views** to narrow by tag, absolute balance in rupees, last activity dates and archive status. Enter an optional name before applying to save a private view. Search terms are excluded. Non-sensitive filters stay in the URL. The last activity date is the account creation date or the most recent posting in India.

Open **Edit profile** and select **Archive account**. Enter a reason. The contact and associated accounts move to a read-only list. Their balances are excluded from active-list totals and remain visible in the archived list. To reopen one, enable **Show archived accounts only**, open the profile and select **Restore account**. Keep profile edits and status changes separate.

## Money and history

Use a positive integer string for an amount in paise. The server derives its sign from the action and account type. Customer credit and supplier purchases increase their respective dues. Receipts and payments decrease them. A negative account balance is an advance. The service checks the signed 64-bit range and the browser uses BigInt.

The server checks membership, checks staff assignment, locks the account and reserves the user’s command key. It writes entries, allocation changes, the balance, the oldest unpaid due date, audit, outbox and encrypted command response in one PostgreSQL transaction. The runtime role has no update or delete privileges on financial history. Retrying an identical command returns its initial result, subject to fresh authorisation. Reusing its key for a different operation returns a conflict.

A correction appends the opposite movement and a replacement together. The original remains readable. For a bounced cheque, reverse the existing receipt and record the reason. An unrecorded failed payment needs no entry.

FIFO resolves the oldest effective credit date first, breaking ties by account sequence. Receipts can be directed to a specific credit from its entry menu. The API supports multiple manual lines. Extra money carries forward to future credits. A reversal that would invalidate an explicit allocation requires review. Reverse the affected payment before correcting its linked credit. The projection is rebuilt from the account history on each write. Large individual accounts need performance testing before launch.

## Verification fixture

These amounts are test inputs only. `FoundationTest` posts them through the authenticated API.

| December 2026 | Action | Expected balance |
|---|---|---|
| 10 | Open ₹500 due | ₹500 due |
| 11 | Give ₹800 | ₹1,300 due |
| 14 | Receive ₹900, retry with the same UUID | ₹400 due |
| 15 | Discount ₹50 | ₹350 due |
| 16 | Receive ₹400 by cheque | ₹50 advance |
| 17 | Reverse bounced cheque | ₹350 due |
| 18 | Correct the ₹800 bill to ₹750 | ₹300 due |

For 14–18 December, the opening ₹1,300 plus ₹750 given, less ₹1,300 received and ₹450 of net adjustments must close at ₹300. There are eight immutable rows. Filtered payments show the net effect of excluded movements separately. Pagination preserves the statement sequence captured on its first page. The Indian financial year begins on 1 April.

## Optional directory performance check

From the server directory run `./mvnw -Dtest=DirectoryScaleIT test` or, in PowerShell, `.\mvnw.cmd "-Dtest=DirectoryScaleIT" test`. Use Docker and a disposable test database. Keep HD_TEST_EXTERNAL unset for Testcontainers. This separate test seeds 10,000 synthetic profiles with encrypted contacts, tags and search fragments, plus 1,000,000 ledger rows with padded details. The fixture is for search only. It cannot be opened as a valid ledger.

The test calls the authenticated account endpoint over loopback. It warms up three times per query and measures 20 serial requests each for the initial page, a misspelling, phone digits, a note, a common name and a common tag. Each 95th percentile must stay below 300 ms. This excludes browser rendering, typing delay and external network latency.

## Limitations

Use disposable data. Name and tags are searchable display data. Contact details, notes and references are encrypted. Keyed search fragments still reveal repetition and need privacy review. The owner’s device can see unmasked data while signed in. Never use real identities in the local delivery sandbox.

The current web flow requires connectivity. After an uncertain network result, retry in the same editor or verify the history before starting a new entry. There is no durable offline queue in this phase. The live account list may change during pagination. Production search latency and the ten-second counter target have not been established on a physical phone.

The remaining work includes bill photos, duplicate merging, full group and custom mode management, staff invitations, exports, external statements, provider integrations, automation, offline sync, localisation and launch checks. A manually recorded receipt does not confirm any bank transfer.
