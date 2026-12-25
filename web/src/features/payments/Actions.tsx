import { useState } from "react";
import { api, check, command, explain, type Models, ApiError } from "@/lib/api";
import { Button, Field, Alert, useTask } from "@/components/ui";
import { paise, rupees } from "@/lib/money";
import { useCommand } from "../khata/shared";
import { decimal, moment, type View } from "./common";

type Props = { businessId: string; reload: () => void };
export function ConfirmDeposit({
  businessId,
  data,
  reload,
}: Props & { data: View }) {
  const [amount, change] = useState(decimal(data.remainingPaise)),
    [reference, enter] = useState(""),
    [checked, verify] = useState(false),
    [choices, matches] = useState<Models["MatchingEntry"][]>([]),
    [recorded, set] = useState(false);
  const task = useTask(),
    key = useCommand(),
    raw = paise(amount);
  function submit(existingEntryId?: string, separateDeposit = false) {
    if (!raw || !checked) return;
    const path = { businessId, requestId: data.id },
      body = {
        reference: reference.trim(),
        amountPaise: raw,
        checkedBank: true,
        existingEntryId,
        separateDeposit,
      };
    void task.run(async () => {
      try {
        await check(
          api.POST(
            "/businesses/{businessId}/payment-requests/{requestId}/confirmations",
            { params: { path, ...command(key(body)) }, body },
          ),
        );
        set(true);
        reload();
      } catch (error) {
        if (error instanceof ApiError && error.code === "MATCHING_RECEIPT") {
          const result = await check(
            api.POST(
              "/businesses/{businessId}/payment-requests/{requestId}/matches",
              { params: { path, ...command() }, body },
            ),
          );
          if (result.length) {
            matches(result);
            return;
          }
        }
        throw error;
      }
    });
  }
  if (recorded) return <p role="status">Deposit recorded.</p>;
  const exact = choices.filter(
    (item) => item.reference?.toUpperCase() === reference.trim().toUpperCase(),
  );
  return (
    <form
      className="stack inset"
      onSubmit={(e) => {
        e.preventDefault();
        submit();
      }}
    >
      <h3>Confirm a bank deposit</h3>
      <p>
        Check the credited amount and reference in your bank or UPI app. Never
        rely on a customer screenshot.
      </p>
      <Field
        label="Amount received in rupees"
        inputMode="decimal"
        required
        value={amount}
        onChange={(e) => {
          change(e.target.value);
          matches([]);
          verify(false);
        }}
      />
      <Field
        label="Bank transaction reference"
        required
        pattern={"[a-zA-Z0-9\\-]{6,64}"}
        minLength={6}
        maxLength={64}
        value={reference}
        onChange={(e) => {
          enter(e.target.value);
          matches([]);
          verify(false);
        }}
      />
      <label className="permission">
        <input
          type="checkbox"
          checked={checked}
          onChange={(e) => verify(e.target.checked)}
        />{" "}
        I checked this deposit in my bank account
      </label>
      {choices.length ? (
        <div className="stack">
          <p>
            A matching UPI entry already exists. Link it to avoid recording the
            payment twice.
          </p>
          {(exact.length ? exact : choices).map((c) => (
            <Button
              key={c.entryId}
              busy={task.busy}
              disabled={!checked}
              onClick={() => submit(c.entryId)}
            >
              Link {c.date} · {c.entryId.slice(0, 8)}
            </Button>
          ))}
          {!exact.length && (
            <Button
              variant="outline"
              disabled={!checked}
              busy={task.busy}
              onClick={() => submit(undefined, true)}
            >
              Record as a separate deposit
            </Button>
          )}
        </div>
      ) : (
        <Button type="submit" busy={task.busy} disabled={!raw || !checked}>
          Confirm deposit
        </Button>
      )}
      {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
    </form>
  );
}
export function Receipt({
  businessId,
  data: r,
  owner,
  reload,
}: Props & { data: Models["PaymentReceipt"]; owner: boolean }) {
  const remaining =
    BigInt(r.amountPaise) - BigInt(r.refundedPaise) - BigInt(r.pendingPaise);
  const [amount, change] = useState(""),
    [reason, write] = useState(""),
    [pending, confirm] = useState(false);
  const key = useCommand(),
    task = useTask(),
    raw = paise(amount);
  return (
    <article className="review">
      <div className="spread">
        <strong>{rupees(r.amountPaise)}</strong>
        <small>{moment(r.createdAt)}</small>
      </div>
      <small>
        {r.reference} · Entry {r.entryId.slice(0, 8)}
      </small>
      {r.refundedPaise !== "0" && <p>Refunded {rupees(r.refundedPaise)}</p>}
      {r.pendingPaise !== "0" && (
        <p role="status">Pending refund {rupees(r.pendingPaise)}</p>
      )}
      {r.reversed ? (
        <p role="status">
          Deposit reversed. This receipt no longer counts towards the balance.
        </p>
      ) : owner && r.mode === "UPI" ? (
        <details>
          <summary>Reverse deposit</summary>
          <form
            className="stack"
            onSubmit={(e) => {
              e.preventDefault();
              const body = { reason: reason.trim() };
              if (!body.reason) return;
              void task.run(async () => {
                await check(
                  api.POST(
                    "/businesses/{businessId}/payments/{paymentId}/reversals",
                    {
                      params: {
                        path: { businessId, paymentId: r.id },
                        ...command(key(body)),
                      },
                      body,
                    },
                  ),
                );
                reload();
              });
            }}
          >
            <p>
              This adds a reversal for {rupees(r.amountPaise)} to the ledger and
              closes the request. No money will be sent to the customer.
            </p>
            <Field
              label="Reason for reversal"
              required
              maxLength={300}
              value={reason}
              onChange={(e) => write(e.target.value)}
            />
            <Button type="submit" busy={task.busy} disabled={!reason.trim()}>
              Confirm reversal
            </Button>
            {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
          </form>
        </details>
      ) : pending ? (
        <p role="status">Refund requested. Refresh to check confirmation.</p>
      ) : (
        owner &&
        r.mode === "SANDBOX" &&
        remaining > 0n && (
          <details>
            <summary>Refund test payment</summary>
            <form
              className="stack"
              onSubmit={(e) => {
                e.preventDefault();
                if (!raw) return;
                const body = { amountPaise: raw, reason: reason.trim() };
                void task.run(async () => {
                  await check(
                    api.POST(
                      "/businesses/{businessId}/payments/{paymentId}/refunds",
                      {
                        params: {
                          path: { businessId, paymentId: r.id },
                          ...command(key(body)),
                        },
                        body,
                      },
                    ),
                  );
                  confirm(true);
                  reload();
                });
              }}
            >
              <p>
                Up to {rupees(remaining)} can be refunded. The ledger changes
                after a verified test callback.
              </p>
              <Field
                label="Refund in rupees"
                required
                inputMode="decimal"
                value={amount}
                onChange={(e) => change(e.target.value)}
              />
              <Field
                label="Refund reason"
                required
                maxLength={300}
                value={reason}
                onChange={(e) => write(e.target.value)}
              />
              <Button
                type="submit"
                busy={task.busy}
                disabled={!raw || BigInt(raw) > remaining || !reason.trim()}
              >
                Request test refund
              </Button>
              {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
            </form>
          </details>
        )
      )}
    </article>
  );
}
