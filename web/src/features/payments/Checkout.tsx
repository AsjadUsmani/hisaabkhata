"use client";
import { useState, useEffect, useRef } from "react";
import { api, check, command, explain, type Models } from "@/lib/api";
import {
  Brand,
  Theme,
  Field,
  Loading,
  Button,
  Alert,
  useTask,
} from "@/components/ui";
import { paise } from "@/lib/money";
import { useCommand, Retry } from "../khata/shared";
import { type View, decimal, open, Summary } from "./common";
export function Checkout() {
  const token = useRef(""),
    started = useRef(false);
  const [data, set] = useState<View>(),
    [amount, change] = useState(""),
    [outcome, choose] = useState<Models["TestAttempt"]["outcome"]>("SUCCESS"),
    [result, accepted] = useState<Models["PaymentPending"]>();
  const key = useCommand(),
    load = useTask(),
    send = useTask();
  function refresh(first = false) {
    void load.run(async () => {
      const v = await check(
        api.POST("/public/checkout", {
          params: command(),
          body: { token: token.current },
        }),
      );
      set(v);
      if (first) change(decimal(v.remainingPaise));
    });
  }
  useEffect(() => {
    if (started.current) return;
    started.current = true;
    const raw = location.hash.slice(1);
    if (raw) {
      history.replaceState(history.state, "", "/pay");
      token.current = raw;
    }
    if (token.current) refresh(true);
    else set(undefined);
  }, []);
  const raw = paise(amount);
  return (
    <main className="frame book publicBook">
      <div className="topbar">
        <Brand />
        <Theme />
      </div>
      <article className="sheet stack">
        <h1>Test checkout</h1>
        <div className="notice">
          Sandbox only. No money will move. Test payments change the business’s
          sandbox ledger.
        </div>
        {load.problem ? (
          <Retry error={load.problem} onClick={() => refresh(!data)} />
        ) : !data ? (
          load.busy ? (
            <Loading />
          ) : (
            <p>Open the original test payment link to continue.</p>
          )
        ) : (
          <>
            <Summary data={data} publicView />
            {result ? (
              <div className="stack">
                <p role="status">
                  {result.state === "DEFERRED"
                    ? "Test transfer saved with its callback withheld. Run reconciliation in Payments."
                    : "Test attempt queued. Refresh to check the verified result."}
                </p>
                {open(data) &&
                  result.state !== "DEFERRED" &&
                  data.lastEvent && (
                    <Button
                      variant="outline"
                      onClick={() => {
                        change(decimal(data.remainingPaise));
                        accepted(undefined);
                        key(null);
                      }}
                    >
                      Another test attempt
                    </Button>
                  )}
              </div>
            ) : (
              open(data) && (
                <form
                  className="stack"
                  onSubmit={(e) => {
                    e.preventDefault();
                    if (!raw) return;
                    const body = {
                      token: token.current,
                      amountPaise: raw,
                      outcome,
                    };
                    void send.run(async () =>
                      accepted(
                        await check(
                          api.POST("/public/checkout/attempts", {
                            params: command(key(body)),
                            body,
                          }),
                        ),
                      ),
                    );
                  }}
                >
                  <Field
                    label="Test amount in rupees"
                    inputMode="decimal"
                    required
                    value={amount}
                    onChange={(e) => change(e.target.value)}
                  />
                  <label className="field">
                    Test outcome
                    <select
                      value={outcome}
                      onChange={(e) => choose(e.target.value as typeof outcome)}
                    >
                      <option value="SUCCESS">Successful transfer</option>
                      <option value="FAILED">Failed transfer</option>
                      <option value="MISSED">
                        Transfer with missing callback
                      </option>
                    </select>
                  </label>
                  <Button type="submit" disabled={!raw} busy={send.busy}>
                    Submit test payment
                  </Button>
                  {!!send.problem && <Alert>{explain(send.problem)}</Alert>}
                </form>
              )
            )}
            <Button
              variant="outline"
              busy={load.busy}
              onClick={() => refresh()}
            >
              Refresh status
            </Button>
          </>
        )}
      </article>
    </main>
  );
}
