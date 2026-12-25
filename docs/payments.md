# Phase 4 · Payments

Run the [local stack](../README.md#start-locally-with-docker-desktop) with a disposable business and synthetic customers. The app never takes custody of funds.

| Collection method | What can move money | What changes the ledger |
|---|---|---|
| UPI QR · owner confirms | An external UPI app can initiate a real transfer. Do not pay a test QR. | The owner checks the deposit in the bank, enters the amount and transaction reference and confirms it. A customer screenshot, scanning the code or opening an app cannot post a receipt. |
| Sandbox · test checkout | No funds move. This simulator runs inside Spring Boot. | The server verifies a signed local test event and records a labelled receipt. It changes the business's actual development ledger, including reports. |

## Try a collection

1. Set a test UPI ID such as `example@bank` in the business profile. In **Accounts → Payments**, choose **Enable test gateway**. This requires the owner role and `HD_SANDBOX=true` as configured in local Compose.
2. In a new customer ledger choose **You gave** and enter ₹800.50. Choose **Request payment → Generate UPI QR**. Check the payee and amount on screen. Leave the payment app closed. The full balance is still due.
3. Only in this synthetic ledger, simulate the owner's bank check. Enter ₹300 and a unique reference such as `UTR123456789`, tick the confirmation and choose **Confirm deposit**. Expect ₹500.50 due. If you previously entered the same deposit under **You got**, link the matching entry so it counts once. An active reference cannot be reused in that business.
4. Return to the customer and request the remaining ₹500.50 with **Sandbox · test checkout**. Open the test link and choose **Submit test payment**. Wait for the worker and choose **Refresh payment** in the owner window. Expect **Paid** and a settled ledger. A queued attempt alone cannot clear a balance.
5. To collect from a statement, create a new share with **Allow payment requests** checked. Open the link in a private window and choose **Pay this statement**. Only positive customer dues qualify. The requested amount cannot exceed the smaller of the statement balance and current due at creation. The shared statement remains a snapshot. Refresh payment status separately. Payment permission is off by default, including on older links.
6. To print an amount-free code, open **Accounts → Payments → Counter QR**. The business UPI ID is required. Revoking a statement or cancelling a request cannot disable an already saved UPI image in another app. Check deposits with the bank.

## Failure and correction checks

- Try **Failed transfer** in a fresh checkout. Check the event history and confirm there is no receipt. Try **Transfer with missing callback**, then run **Reconcile now** in Payments. Wait for completion and refresh balances. A second run must not duplicate the receipt.
- Underpay and check that the remaining amount falls by exactly the payment. Pay more than the outstanding ledger balance on an open test request and check that the excess appears as **Advance**.
- Expand **Refund test payment** on a sandbox receipt. Enter a reason and an amount within the unused balance. Pending refunds reserve their amount. A verified refund appends a reversal and, for a partial refund, a replacement for the retained amount. No rows are erased.
- To correct a mistaken UPI confirmation, choose **Reverse deposit** on its receipt. Enter a reason. This closes the old request, reverses the linked ledger entry and frees its reference for correction. It cannot return bank funds. Start a fresh request if needed.
- Owners and managers can create requests and inspect the payment history. Gateway setup, reconciliation, manual confirmations, reversals and refund requests require an owner. Staff cannot access these endpoints. The customer link excludes account IDs, names, bank references and other receipts.
- See [PaymentsTest](../server/src/test/java/com/asjadusmani/hisaabdhara/PaymentsTest.java) and [browser tests](../web/e2e/payments.spec.ts). Run the [full checks](../README.md#checks) before changing payment code.

## Processing and recovery

Spring owns all financial decisions. [OpenAPI](../contracts/api.yaml) defines the transport. Integer paise travel as decimal strings. Requests expire after 30 minutes by default, with a maximum of seven days and a further bound from any statement link. Checkout tokens travel in URL fragments. Keep them private. Reopen the original link if the checkout is reloaded.

The local adapter stores its own encrypted transfer history separately from received events. It signs the timestamp followed by the unmodified request bytes using HMAC-SHA256 and Base64. The sandbox callback at `POST /api/v1/webhooks/payments/sandbox/{endpointId}` requires a per-business signature, a millisecond timestamp within five minutes and a body of at most 16 KiB. It verifies the endpoint, TEST environment, request, currency, amount and event identity before applying a receipt. The callback uses signature authentication. Browser writes require CSRF protection.

A transaction locks the affected rows and stores the event, posting and audit record together. Event IDs and transaction references independently prevent double credits. Conflicting, late or otherwise ineligible successes can be marked **Review**. Investigate these against provider history before adjusting a ledger. The review flag does not automatically clear money.

The outbox worker retries failed delivery up to five times and retains transfer history for recovery. A ShedLock job starts reconciliation at 02:15 Asia/Kolkata daily. It checks missing events in batches of 100 and reports discrepancies. Operators can trigger the same job manually. Monitor failed runs and review counts. Never log checkout tokens, raw payloads or signing secrets.

## Provider decision and remaining work

Cashfree is the initial candidate for a future hosted adapter. Both options require merchant onboarding and settlement checks. Rates below are published baselines viewed for this phase, excluding introductory promotions. Confirm the business category, UPI eligibility, taxes, refunds, settlement schedule and link-specific charges directly with the provider before activation.

| Provider | Published comparison | Onboarding |
|---|---|---|
| [Cashfree](https://www.cashfree.com/payment-gateway-charges/) | 1.95% standard platform charge plus applicable taxes | [Business identity and bank verification](https://www.cashfree.com/blog/documents-required-for-payment-gateway-in-india/) |
| [Razorpay](https://razorpay.com/pricing/) | 2% standard domestic platform fee plus GST. Check the additional 0.2% no-code tools rate for payment links. | [Account activation and KYC](https://razorpay.com/docs/payments/set-up) |

The current `PaymentGateway` implementation is a **local simulator**. It uses its own event schema and signing keys. No Cashfree or Razorpay account, hosted sandbox, live webhook, settlement or bank refund has been connected or tested. A hosted adapter still needs provider-specific API calls, credentials, event mapping, reconciliation and contract tests. Keep it disabled until those checks pass.

Implementation references include the [UPI payment URI](https://developers.google.com/pay/india/api/android/in-app-payments), [ZXing QR encoder](https://github.com/zxing/zxing/blob/master/core/src/main/java/com/google/zxing/qrcode/QRCodeWriter.java), Cashfree [signature verification](https://www.cashfree.com/docs/payments/online/webhooks/signature-verification), [payment link events](https://www.cashfree.com/docs/api-reference/payments/latest/payment-links/webhooks) and [refund events](https://www.cashfree.com/docs/api-reference/payments/latest/refunds/webhooks).
