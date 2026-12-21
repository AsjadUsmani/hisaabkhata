import { useState } from "react";
import { ArrowLeft, Delete } from "lucide-react";
import { api, ApiError, check, command, explain, type Models } from "@/lib/api";
import { Field, Button, Alert, useTask } from "@/components/ui";
import { indiaDay, magnitude, paise, rupees } from "@/lib/money";
import {
  type Entry,
  type Path,
  type Account,
  labels,
  modes,
  options,
  useCommand,
} from "./shared";

type Kind = Models["PostingKind"];
export type Action =
  | { type: Kind; original?: Entry; against?: Entry }
  | { type: "REVERSAL"; original: Entry };
export function EntryForm({
  path,
  account,
  action,
  close,
  saved,
}: {
  path: Path;
  account: Account;
  action: Action;
  close: () => void;
  saved: (posting: Models["Posting"]) => void;
}) {
  const { type, original } = action;
  const reverse = type === "REVERSAL",
    receipt = type === "YOU_GOT" || type === "YOU_PAID";
  const [direction, setDirection] = useState<"DUE" | "ADVANCE">(
    original?.deltaPaise.startsWith("-") ? "ADVANCE" : "DUE",
  );
  const credit =
    type === "YOU_GAVE" ||
    type === "BOUGHT_ON_CREDIT" ||
    (type === "OPENING" && direction === "DUE");
  const [raw, setAmount] = useState(() => {
    if (!original) return "";
    const n = BigInt(magnitude(original.deltaPaise));
    return (
      String(n / 100n) +
      (n % 100n ? "." + String(n % 100n).padStart(2, "0") : "")
    );
  });
  const value = paise(raw),
    task = useTask(),
    key = useCommand();
  const [day, date] = useState(indiaDay()),
    [due, setDue] = useState(original?.dueDate ?? "");
  const [mode, setMode] = useState<Models["Mode"]>(
    original?.paymentMode ?? "CASH",
  );
  const [note, setNote] = useState(original?.note ?? ""),
    [reference, setReference] = useState(original?.reference ?? "");
  const [reason, setReason] = useState("");
  const [confirmed, setConfirmed] = useState(false);
  const warning =
    task.problem instanceof ApiError && task.problem.code === "LIMIT_WARNING";
  function submit() {
    if (!value || value === "0") return;
    if (warning) setConfirmed(true);
    task.run(async () => {
      const params = { path: { ...path, entryId: original?.id ?? "" } };
      if (action.type === "REVERSAL") {
        const body = { reason: reason.trim(), entryDate: day };
        saved(
          await check(
            api.POST(
              "/businesses/{businessId}/accounts/{accountId}/entries/{entryId}/reversals",
              { params: { ...params, ...command(key(body)) }, body },
            ),
          ),
        );
        return;
      }
      const body: Models["EntryInput"] = {
        type: action.type,
        amountPaise: value,
        entryDate: day,
        paymentMode: receipt ? mode : undefined,
        dueDate: credit && due ? due : undefined,
        note: note.trim() || undefined,
        reference: reference.trim() || undefined,
        openingDirection: type === "OPENING" ? direction : undefined,
        acknowledgeLimitWarning: warning || confirmed,
        ...(action.against
          ? {
              allocationMode: "MANUAL",
              allocations: [
                { dueEntryId: action.against.id, amountPaise: value },
              ],
            }
          : {}),
      };
      if (original) {
        const correction = { reason: reason.trim(), replacement: body };
        saved(
          await check(
            api.POST(
              "/businesses/{businessId}/accounts/{accountId}/entries/{entryId}/corrections",
              {
                params: { ...params, ...command(key(correction)) },
                body: correction,
              },
            ),
          ),
        );
      } else
        saved(
          await check(
            api.POST("/businesses/{businessId}/accounts/{accountId}/entries", {
              params: { path, ...command(key(body)) },
              body,
            }),
          ),
        );
    });
  }
  return (
    <form
      className="editor stack"
      onChange={() => {
        setConfirmed(false);
        task.clear();
      }}
      onSubmit={(e) => {
        e.preventDefault();
        submit();
      }}
    >
      <div className="spread">
        <Button disabled={task.busy} variant="ghost" onClick={close}>
          <ArrowLeft size={18} />
          Cancel
        </Button>
        <strong>{account.displayName}</strong>
      </div>
      <h2>
        {reverse ? "Reverse entry" : original ? "Correct entry" : labels[type]}
      </h2>
      {original && (
        <p>
          {labels[original.type]} · {rupees(magnitude(original.deltaPaise))} ·{" "}
          {original.entryDate}. The original will stay in the history.
        </p>
      )}
      {!reverse && (
        <>
          {action.against && (
            <p>
              Apply the full amount to the credit dated{" "}
              {action.against.entryDate}.
            </p>
          )}
          <label className="currency">
            <span>₹</span>
            <input
              aria-label="Amount in rupees"
              inputMode="decimal"
              placeholder="0"
              value={raw}
              required
              maxLength={20}
              autoFocus
              onChange={(e) => setAmount(e.target.value)}
            />
          </label>
          {raw && value === undefined && (
            <Alert>Enter rupees with up to two decimal places.</Alert>
          )}
          <div className="keypad">
            {[
              "1",
              "2",
              "3",
              "4",
              "5",
              "6",
              "7",
              "8",
              "9",
              ".",
              "0",
              "erase",
            ].map((n) => (
              <button
                type="button"
                key={n}
                aria-label={n === "erase" ? "Erase last digit" : n}
                onClick={() => {
                  setConfirmed(false);
                  task.clear();
                  if (n === "erase") setAmount(raw.slice(0, -1));
                  else if (/^\d{0,17}(\.\d{0,2})?$/.test(raw + n))
                    setAmount(n === "." && !raw ? "0." : raw + n);
                }}
              >
                {n === "erase" ? <Delete size={23} /> : n}
              </button>
            ))}
          </div>
          {type === "OPENING" && (
            <label className="field">
              Opening direction
              <select
                value={direction}
                onChange={(e) =>
                  setDirection(e.target.value === "DUE" ? "DUE" : "ADVANCE")
                }
              >
                <option value="DUE">Due</option>
                <option value="ADVANCE">Advance</option>
              </select>
            </label>
          )}
          {receipt && (
            <label className="field">
              Payment mode
              <select
                value={mode}
                onChange={(e) => setMode(e.target.value as Models["Mode"])}
              >
                {options(modes)}
              </select>
            </label>
          )}
        </>
      )}
      <Field
        label="Entry date"
        type="date"
        max={indiaDay()}
        min={original?.entryDate}
        required
        value={day}
        onChange={(e) => date(e.target.value)}
      />
      {original && (
        <Field
          label="Reason"
          required
          maxLength={500}
          value={reason}
          onChange={(e) => setReason(e.target.value)}
        />
      )}
      {!reverse && (
        <details open={!!original}>
          <summary>
            {credit ? "Due date, note and reference" : "Note and reference"}
          </summary>
          <div className="stack">
            {credit && (
              <Field
                label="Due date"
                type="date"
                min={day}
                value={due}
                onChange={(e) => setDue(e.target.value)}
              />
            )}
            <Field
              label="Note"
              maxLength={2000}
              value={note}
              onChange={(e) => setNote(e.target.value)}
            />
            <Field
              label="Reference"
              maxLength={150}
              value={reference}
              onChange={(e) => setReference(e.target.value)}
            />
          </div>
        </details>
      )}
      {task.problem != null && <Alert>{explain(task.problem)}</Alert>}
      <div className="saveBar">
        <Button
          className="w-full"
          variant={reverse ? "danger" : "primary"}
          type="submit"
          busy={task.busy}
          disabled={!value || value === "0" || (!!original && !reason.trim())}
        >
          {warning
            ? "Save above limit"
            : reverse
              ? "Confirm reversal"
              : original
                ? "Save correction"
                : "Save entry"}
          {value && value !== "0" ? " · " + rupees(value) : ""}
        </Button>
      </div>
    </form>
  );
}
