import createClient from "openapi-fetch";
import type { paths, components } from "./schema";
export type Models = components["schemas"];
export const api = createClient<paths>({
  baseUrl: "/api/v1",
  credentials: "same-origin",
  cache: "no-store",
});
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(code);
  }
}
export const command = (key = crypto.randomUUID()) => ({
  header: { "Idempotency-Key": key },
});
const messages: Record<string, string> = {
  PREVIEW_STALE:
    "This preview expired or was already used. Check the log, then preview again.",
  REMINDER_BLOCKED:
    "Check the outstanding balance, WhatsApp permission and daily cap.",
  QUIET_HOURS: "Open WhatsApp between 9 am and 8 pm IST.",
  CONTACT_REQUIRED:
    "Add this destination to the active customer profile before recording consent.",
  RETRY_UNSAFE:
    "Check the message history. This attempt cannot be retried safely.",
  NARROW_AUDIENCE:
    "Choose a tag or customer to keep this batch within 1,000 accounts.",
  CHANNEL_UNAVAILABLE:
    "This method is unavailable. Check the channel settings.",
  UNSAFE_TEMPLATE:
    "Use respectful language and only the provided variables. Extra links are blocked.",
  DEVICE_LIMIT: "Remove an older push subscription before adding a new one.",
  REQUEST_CLOSED:
    "This request is closed. Refresh the payment to see its status.",
  DUE_CHANGED:
    "The balance has changed. Request an updated statement from the business.",
  MANAGED_RECEIPT:
    "This receipt is linked to a payment request. Review it in Payments.",
  SANDBOX_DISABLED: "The test gateway is off. Ask the owner to check Payments.",
  UPI_REQUIRED: "Add a UPI ID in Business settings first.",
  REFERENCE_USED:
    "This reference already belongs to a deposit. Check the original receipt.",
  REFUND_LIMIT:
    "The refund exceeds the remaining amount. Refresh to check pending refunds.",
  MATCHING_RECEIPT:
    "A similar UPI receipt exists. Review the ledger before confirming.",
  FILE_UNAVAILABLE:
    "This file is unavailable. Check your permissions and retry.",
  EXPORT_WAITING:
    "The file is still being prepared. Retry to check the same request.",
  NARROW_EXPORT: "Choose a shorter period to export up to 10,000 rows.",
  STALE_STATEMENT:
    "The ledger has changed. Reopen the account and review the statement before sharing.",
  SNAPSHOT_EXPIRED:
    "This report expired. Refresh the report to see current figures.",
  INVALID_SNAPSHOT: "Refresh this view and try again.",
  DISPUTE_CLOSED:
    "The dispute has changed. Refresh to see the latest decision.",
  INVALID_RANGE: "Check the start and end of the range.",
  DUPLICATE: "This record already exists. Choose a different name.",
  ARCHIVED: "Restore this account before adding entries.",
  STATUS_CHANGED:
    "This profile changed on another device. Reload to review it.",
  DUPLICATE_PHONE: "That mobile number is already in this business.",
  INVALID_AMOUNT: "Enter a positive amount with up to two decimal places.",
  INVALID_ENTRY: "Check the amount, dates and payment details.",
  LIMIT_BLOCKED: "This entry would exceed the credit limit.",
  LIMIT_WARNING:
    "This entry will put the account above its credit limit. Confirm to continue.",
  BALANCE_OVERFLOW: "This amount would exceed the supported balance.",
  ALLOCATION_CONFLICT:
    "This payment no longer fits the open amount on that entry. Review the ledger and try again.",
  ALREADY_REVERSED: "That entry was already reversed. Refresh the ledger.",
  IDEMPOTENCY_KEY_REUSED:
    "This request was already used for another entry. Review the ledger before retrying.",
  REAUTHENTICATE: "Sign out and sign in again to register a passkey.",
  PASSKEY_INVALID: "The passkey could not be verified.",
  INVALID_CREDENTIALS: "The email or password didn’t match. Try again.",
  ACCOUNT_REQUIRED: "No account for this number. Create one first.",
  CODE_INVALID_OR_EXPIRED:
    "This code is invalid or expired. Request a new code.",
  DELIVERY_NOT_CONFIGURED: "A delivery provider has not been configured.",
  RATE_LIMITED: "Too many attempts. Please wait one minute.",
  SET_PIN_FIRST: "Set a PIN on this device first.",
  PIN_ALREADY_SET: "This device already has a PIN.",
  INVALID_PIN: "Incorrect PIN. Please try again.",
  STALE_VERSION: "The profile changed on another device. Reload to see it.",
  FORBIDDEN: "You don’t have access to this action.",
  INVALID_INPUT: "Check the fields and try again.",
  TEMPORARILY_UNAVAILABLE: "The server is unavailable. Retry in a moment.",
};
export function explain(error: unknown) {
  if (error instanceof ApiError)
    return messages[error.code] ?? "The request failed. Please try again.";
  return "Can’t reach the server. Check your connection and retry.";
}
export async function check<T>(
  promise: Promise<{ data?: T; error?: unknown; response: Response }>,
): Promise<T> {
  const r = await promise;
  if (!r.response.ok) {
    const err = r.error as { code?: string } | undefined;
    throw new ApiError(r.response.status, err?.code ?? "FAILED");
  }
  return r.data as T;
}
let csrf: Promise<Models["CsrfToken"]> | undefined;
export function bootstrap() {
  csrf ??= check(api.GET("/auth/csrf")).catch((e) => {
    csrf = undefined;
    throw e;
  });
  return csrf;
}
let rotating: Promise<unknown> | undefined;
function refresh() {
  rotating ??= check(api.POST("/auth/refresh", { params: command() })).finally(
    () => {
      rotating = undefined;
    },
  );
  return rotating;
}
api.use({
  async onRequest({ request }) {
    if (request.method !== "GET")
      request.headers.set("X-CSRF-Token", (await bootstrap()).token);
    return request;
  },
  async onResponse({ response, request, schemaPath }) {
    if (response.status === 423) window.dispatchEvent(new Event("hd:locked"));
    if (response.status === 403) csrf = undefined;
    if (
      response.status === 401 &&
      !schemaPath.startsWith("/auth/") &&
      !schemaPath.startsWith("/public/")
    ) {
      try {
        await refresh();
      } catch {
        window.dispatchEvent(new Event("hd:signed-out"));
        return response;
      }
      if (request.method === "GET")
        return fetch(request.url, {
          cache: "no-store",
          credentials: "same-origin",
        });
      // A financial command must be retried explicitly with the original command ID.
    }
    return response;
  },
});
