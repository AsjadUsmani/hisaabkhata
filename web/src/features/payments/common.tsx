"use client";
import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Check, Copy, Printer } from "lucide-react";
import { api, check, command, explain, type Models } from "@/lib/api";
import { paise, rupees } from "@/lib/money";
import { Button, Field, Alert, Loading, useTask } from "@/components/ui";
import { Retry, useCommand, type Path } from "../khata/shared";

export type View = Models["RequestView"];
export const states: Record<View["state"], string> = {
  OPEN: "Awaiting payment",
  PARTIAL: "Part paid",
  PAID: "Paid",
  OVERPAID: "Overpaid",
  EXPIRED: "Expired",
  CANCELLED: "Cancelled",
  REFUNDED: "Refunded",
  PARTLY_REFUNDED: "Part refunded",
};
export const eventNames: Record<string, string> = {
  FAILED: "Payment failed",
  CREDITED: "Test payment recorded",
  REVIEW: "Needs review",
  REFUNDED: "Refund confirmed",
  REFUND_FAILED: "Refund failed",
  DUPLICATE: "Duplicate ignored",
};
export const open = (v: View) => v.state === "OPEN" || v.state === "PARTIAL";
export const decimal = (raw: string) => {
  const n = BigInt(raw);
  return n <= 0n
    ? ""
    : String(n / 100n) +
        (n % 100n ? "." + String(n % 100n).padStart(2, "0") : "");
};
export const moment = (date: string) =>
  new Date(date).toLocaleString("en-IN", {
    dateStyle: "medium",
    timeStyle: "short",
    timeZone: "Asia/Kolkata",
  }) + " IST";

export function Code({
  code,
  counter = false,
}: {
  code: Models["UpiCode"];
  counter?: boolean;
}) {
  const uri = new URL(code.uri);
  return (
    <div className="qrPanel">
      <div className="printCode">
        <strong>{uri.searchParams.get("pn")}</strong>
        <img
          width={256}
          height={256}
          src={code.image}
          alt="Scan this UPI QR with a payment app"
        />
        <strong>{uri.searchParams.get("pa")}</strong>
        {uri.searchParams.has("am") && <div>₹{uri.searchParams.get("am")}</div>}
      </div>
      <p>
        UPI can transfer real money. Verify the payee in your payment app. The
        owner checks the bank deposit manually.
      </p>
      {counter ? (
        <Button variant="outline" onClick={() => window.print()}>
          <Printer size={18} />
          Print counter QR
        </Button>
      ) : (
        <a className="btn primary" href={code.uri}>
          Open UPI app
        </a>
      )}
    </div>
  );
}
export function Summary({
  data: v,
  publicView = false,
}: {
  data: View;
  publicView?: boolean;
}) {
  const [copied, set] = useState<"yes" | "manual">();
  return (
    <div className="paySummary">
      <div className="spread">
        <strong>
          {v.mode === "UPI" ? "UPI · manual check" : "Sandbox · test only"}
        </strong>
        <span className="payStatus" role="status">
          {states[v.state]}
        </span>
      </div>
      <div className="spread">
        <span>Requested</span>
        <strong className="money">{rupees(v.amountPaise)}</strong>
      </div>
      <div className="spread">
        <span>{v.mode === "SANDBOX" ? "Test receipts" : "Received"}</span>
        <strong className="got">{rupees(v.receivedPaise)}</strong>
      </div>
      {v.refundedPaise !== "0" && (
        <div className="spread">
          <span>Refunded</span>
          <strong>{rupees(v.refundedPaise)}</strong>
        </div>
      )}
      {open(v) && (
        <div className="spread">
          <span>Remaining</span>
          <strong className="due">{rupees(v.remainingPaise)}</strong>
        </div>
      )}
      <small>
        Ref {v.id.slice(0, 8)} · {open(v) ? "Expires" : "Expiry"}{" "}
        {moment(v.expiresAt)}
      </small>
      {v.lastEvent && (
        <p role="status">
          Latest event · {eventNames[v.lastEvent] ?? v.lastEvent}
        </p>
      )}
      {v.qr && <Code code={v.qr} />}
      {v.checkoutUrl && (
        <div className="stack">
          <p>
            Use test data only. The sandbox updates this test ledger without
            transferring money.
          </p>
          <div className="row">
            <a
              className="btn primary"
              href={v.checkoutUrl}
              target="_blank"
              rel="noopener noreferrer"
            >
              Open test checkout
            </a>
            {!publicView && (
              <Button
                variant="outline"
                onClick={async () => {
                  try {
                    await navigator.clipboard.writeText(v.checkoutUrl!);
                    set("yes");
                  } catch {
                    set("manual");
                  }
                }}
              >
                {copied === "yes" ? <Check size={16} /> : <Copy size={16} />}
                {copied === "yes" ? "Link copied" : "Copy test link"}
              </Button>
            )}
          </div>
          {copied === "manual" && (
            <label className="field">
              Copy this test link
              <input
                readOnly
                value={v.checkoutUrl}
                onFocus={(e) => e.target.select()}
              />
            </label>
          )}
        </div>
      )}
    </div>
  );
}

type Props = ({ path: Path } | { linkId: string }) & {
  due: string;
  onCreate: (v: View) => void;
};
export function RequestForm(props: Props) {
  const shared = "linkId" in props,
    header = { "X-Statement": shared ? props.linkId : "" };
  const opts = useQuery({
    queryKey: [
      "payments",
      "options",
      shared ? props.linkId : props.path.businessId,
    ],
    queryFn: () =>
      shared
        ? check(api.GET("/public/payment-options", { params: { header } }))
        : check(
            api.GET("/businesses/{businessId}/payment-options", {
              params: { path: { businessId: props.path.businessId } },
            }),
          ),
    retry: false,
    staleTime: 0,
  });
  const [amount, change] = useState(decimal(props.due)),
    [mode, setMode] = useState<View["mode"]>(),
    [minutes, duration] = useState(30);
  const key = useCommand(),
    task = useTask();
  if (opts.isError) return <Retry error={opts.error} onClick={opts.refetch} />;
  if (!opts.data) return <Loading />;
  const { upi, sandbox } = opts.data;
  if (!upi && !sandbox)
    return (
      <p>
        {shared
          ? "This business has no payment method enabled. Contact the business to pay."
          : "Ask the owner to add a UPI ID in Business settings or enable the local test gateway under Payments."}
      </p>
    );
  const chosen = mode ?? (upi ? "UPI" : "SANDBOX");
  const raw = paise(amount);
  function create() {
    if (!raw) return;
    const body = { mode: chosen, amountPaise: raw, minutes };
    const id = command(key(body));
    void task.run(async () => {
      const result = shared
        ? await check(
            api.POST("/public/payment-requests", {
              params: { header: { ...header, ...id.header } },
              body,
            }),
          )
        : await check(
            api.POST(
              "/businesses/{businessId}/accounts/{accountId}/payment-requests",
              { params: { path: props.path, ...id }, body },
            ),
          );
      props.onCreate(result);
    });
  }
  return (
    <form
      className="stack"
      onSubmit={(e) => {
        e.preventDefault();
        create();
      }}
    >
      <Field
        label="Request amount in rupees"
        inputMode="decimal"
        required
        value={amount}
        onChange={(e) => change(e.target.value)}
      />
      <label className="field">
        Collection method
        <select
          value={chosen}
          onChange={(e) => setMode(e.target.value as View["mode"])}
        >
          {upi && <option value="UPI">UPI QR · owner confirms</option>}
          {sandbox && <option value="SANDBOX">Sandbox · test checkout</option>}
        </select>
      </label>
      {!shared && (
        <label className="field">
          Request lifetime
          <select value={minutes} onChange={(e) => duration(+e.target.value)}>
            <option value="15">15 minutes</option>
            <option value="30">30 minutes</option>
            <option value="1440">1 day</option>
            <option value="10080">7 days</option>
          </select>
        </label>
      )}
      <p>
        {chosen === "UPI"
          ? "This QR uses a real UPI address. Only a verified deposit counts as received."
          : "Test only. No funds will move. An approved test payment changes the sandbox balance."}
      </p>
      <Button
        type="submit"
        busy={task.busy}
        disabled={!raw || (shared && BigInt(raw) > BigInt(props.due))}
      >
        {chosen === "UPI" ? "Generate UPI QR" : "Create test link"}
      </Button>
      {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
    </form>
  );
}

export function PublicPay({ linkId, due }: { linkId: string; due: string }) {
  const [selection, select] = useState<View>();
  const current = useQuery({
    queryKey: ["payments", linkId, selection?.id],
    enabled: !!selection,
    initialData: selection,
    queryFn: () =>
      check(
        api.GET("/public/payment-requests/{requestId}", {
          params: {
            path: { requestId: selection!.id },
            header: { "X-Statement": linkId },
          },
        }),
      ),
    refetchInterval: (q) => (q.state.data && open(q.state.data) ? 5000 : false),
  });
  return (
    <details className="inset">
      <summary>Pay this statement</summary>
      {current.isError ? (
        <Retry error={current.error} onClick={current.refetch} />
      ) : current.data ? (
        <>
          <Summary data={current.data} publicView />
          <Button
            variant="ghost"
            busy={current.isFetching}
            onClick={() => current.refetch()}
          >
            Refresh payment
          </Button>
          {["EXPIRED", "CANCELLED"].includes(current.data.state) && (
            <Button variant="outline" onClick={() => select(undefined)}>
              New request
            </Button>
          )}
        </>
      ) : (
        <RequestForm linkId={linkId} due={due} onCreate={select} />
      )}
    </details>
  );
}
