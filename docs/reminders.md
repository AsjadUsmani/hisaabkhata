# Phase 5 · Reminders and owner alerts

The default Compose stack needs no messaging account or paid API key. Run the [startup steps](../README.md#start-locally-with-docker-desktop) and use a disposable test business. A sandbox message stays in the encrypted local message log. Its statement link works on this installation. A UPI QR can initiate a real transfer. Never pay a test QR.

## Try it at the counter

1. Add a business, a customer with an email under **More details** and an outstanding credit. Set the credit's due date to try an automatic rule. In **Accounts → Payments**, enable the test gateway for a checkout without transferring funds.
2. Choose **Customer reminders → Permission** in that ledger. Record the selected channel, language and how the customer agreed. Use synthetic consent evidence for tests only. A profile phone number or an old permission for a different destination cannot authorise contact.
3. Choose **Send**. Select channels in order and optionally attach a PDF to email. Choose **Preview recipients**. Verify the amount, channels, cost, excluded count, sample text and schedule. The preview lasts ten minutes. Confirm the sandbox batch.
4. Open **Message log**. During 09:00–20:00 IST the worker normally processes a local copy in a few seconds. Outside these hours, the request waits until the next 09:00. A test copy has the label **Sandbox · saved locally**. Use **View local copy** to inspect it. There is no external delivery claim.
5. Open the test statement in a private browser window. Choose **Pay this statement** and use the sandbox checkout. Verify the balance in the owner ledger. The statement is a frozen snapshot. A newly issued statement reflects the payment. **Stop reminders** on the customer page withdraws permission on all three channels. The owner can also record an individual opt-out.
6. For a bulk run open **Accounts → Reminders → Send**. Choose a minimum balance and optionally a tag. One preview supports up to 1,000 outstanding customers. Split larger audiences by tag. The selected customer, balance, contact, channel, template revision and price are checked again. Changes can cause recipients to be skipped or cancelled.
7. In **Rules**, save a paused rule, enable it and resume business automation as the owner. The scheduler checks every 15 minutes during the sending window. Choose 1–30 days before the oldest outstanding due, the due date, 3/7/15 days late, weekly on Monday or monthly on the first. Weekly and monthly rules still exclude settled and advance accounts. Use **Pause automation** to stop scheduled reminders. Manual requests remain subject to consent, hours and the daily cap of 1–3.
8. Under **Owner alerts**, choose which payment, due, limit, dispute, failure and summary events to keep. Turning off an event mutes it across channels. New entries appear in the inbox. External notifications are opt-in. The push notification contains no balance or customer identity.

## Delivery choices

| Channel | Local behaviour | External requirements |
|---|---|---|
| Email | Plain text and escaped HTML with a seven-day statement and payment link. Optional PDF up to 5 MiB. | Resend adapter, disabled by default. Requires a verified sender, HTTPS, signing secret and explicit activation. |
| SMS | Local preview only. Set a paise estimate under **Channels**. | An Indian provider, registered entity, sender header, DLT-approved content and appropriate consent. No SMS gateway is connected. |
| WhatsApp | Local utility preview with a UPI QR when a UPI ID exists. Manual click-to-chat requires consent and a deliberate owner or manager action. | Automated Cloud API delivery needs Meta onboarding, a business number, approved utility templates, media hosting and provider credentials. No browser bots or automatic paid sends. |
| Browser push | Disabled unless configured. Owner inbox works without keys. | Browser permission and VAPID keys. Uses empty Web Push signals with a generic notification. |
| Owner email and WhatsApp | The inbox shows the content and labels local previews. | Email can use the verified login email and enabled Resend adapter. WhatsApp is preview-only. |

A WhatsApp handoff opens a third-party site and includes the customer's number, amount and statement link. Use only with permission. The sender reviews the draft and presses Send. The app records **Opened**, never a delivery receipt. A prepared handoff reserves a daily slot even if the window is closed. Localhost links cannot be opened on another device. Do not share test links with real customers.

Templates support English, Hindi and Marathi with `{name}`, `{amount}`, `{business}` and `{link}`. Each variable appears once. A fixed opt-out note is appended. Revisions on SMS and WhatsApp suspend that custom template until reviewed for sandbox use. Local review cannot grant provider approval. Check wording manually, since automated word checks cannot guarantee tone in every language.

## Optional email deployment

[Resend pricing](https://resend.com/pricing) listed 100 emails per day and 3,000 per month on the free tier at implementation. Recheck the current plan before activation. Use a dedicated free account without automatic paid upgrades. The app limits reservations across businesses sharing one database to 90 per UTC day and 2,700 per UTC month. Requests from other installations or tools are outside that count. The usage view shows estimates using historical rates. Recorded spend is zero for the current sandbox and free-only modes. It is not a provider billing reconciliation.

Keep the default local sandbox for development. For a separately provisioned deployment, configure these server-side variables via a secret manager. Do not enter API credentials into the frontend or commit them.

- `HD_ORIGIN` must be the site's public HTTPS origin and `HD_SANDBOX=false`. Live account verification and deployment hardening remain prerequisites for production.
- Set `HD_RESEND_ENABLED=true`, `HD_RESEND_TOKEN`, `HD_RESEND_FROM` and `HD_RESEND_SIGNING`. Verify SPF, DKIM and DMARC for the sending domain and disable link rewriting and tracking for private statements.
- Register `POST /api/v1/webhooks/messages/resend/events` for email sent, delivered, failed, bounced and complained events. Preserve raw bytes and the three Svix headers. The endpoint validates the signature and five-minute window, rejects repeat event IDs and keeps late events from downgrading a delivery. Email opens are not evidence of reading.
- The owner must additionally select **Live · Resend** under **Channels → Email**. Review the live recipient count before confirming. No external message was used to test this build.

## Optional browser push

With JDK 25 run `java infra/PushKeys.java` from the repository root. It writes a new ignored `.env.push` file and refuses to overwrite an existing one. Keep it private. Add `HD_PUSH_SUBJECT=mailto:your-address` with a real operator address to that file. Run `docker compose --env-file .env --env-file .env.push up --build`. On localhost or HTTPS, choose **Owner alerts → Choose owner alerts → Enable push here**, grant browser permission, select events and save. The server allows selected Chrome, Firefox and Safari push hosts and stores encrypted endpoint URLs. The browser must support the Push API and service workers. Remove the device before using a shared computer.

## Safety and verification

- Business-scoped row security, role checks and idempotent writes protect the commands. A per-account lock serialises daily caps. Automation deduplicates by rule, account and local date. Pausing rules does not affect manual reminders.
- The first eligible channel in the chosen order wins. An unavailable or unconsented channel can be skipped before queueing. If conditions change after confirmation, review a new preview. No blind fallback follows uncertain delivery.
- The worker uses the transactional outbox and ShedLock. It rechecks eligibility immediately before dispatch. An interrupted external submission becomes **Unknown** and blocks automatic retries. Review it in the provider dashboard. A definite failure may be retried up to three total attempts with fresh eligibility checks. A complaint or bounce suppresses future email. A withdrawal cancels pending work.
- Run the [project checks](../README.md#checks). The server tests exercise quiet-hour boundaries, signatures, tenant permissions, stale previews, opt-out, duplicate handoffs, cost estimates, caps, rule pauses, simulated delivery and attached PDFs. Playwright covers the phone and desktop journeys. Live provider accounts, real push delivery and paid messaging require separate acceptance checks.

### Official integration references

- [Resend send endpoint](https://resend.com/docs/api-reference/emails/send-email), [attachments](https://resend.com/docs/dashboard/emails/attachments), [webhook verification](https://resend.com/docs/webhooks/verify-webhooks-requests) and [Svix signature format](https://docs.svix.com/receiving/verifying-payloads/how-manual)
- [WhatsApp click-to-chat](https://faq.whatsapp.com/5913398998672934/), [Meta utility templates](https://developers.facebook.com/documentation/business-messaging/whatsapp/templates/utility-templates/utility-templates), [Meta pricing](https://developers.facebook.com/documentation/business-messaging/whatsapp/pricing) and [TRAI sender guidance](https://trai.gov.in/advice-to-senders)
- [Browser subscription](https://developer.mozilla.org/en-US/docs/Web/API/PushManager/subscribe), [service worker notifications](https://developer.mozilla.org/en-US/docs/Web/API/ServiceWorkerRegistration/showNotification), [Web Push](https://www.rfc-editor.org/rfc/rfc8030.html) and [VAPID](https://www.rfc-editor.org/rfc/rfc8292.html)
