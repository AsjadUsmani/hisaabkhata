"use client";
import { useEffect, useRef, useState } from "react";
import {
  QueryClient,
  QueryClientProvider,
  useInfiniteQuery,
} from "@tanstack/react-query";
import { Brand, Theme, Button, Loading, Alert, useTask } from "@/components/ui";
import { api, check, command, explain, ApiError, type Models } from "@/lib/api";
import { rupees } from "@/lib/money";
import { Amount, type Entry, labels, useCommand } from "../khata/shared";
import { StopReminders } from "../reminders/Consent";
import { PublicPay } from "../payments/common";
import { Download } from "./Download";
import { period, readable } from "./period";
const storageKey = "hd-statement-id";
const unavailable =
  "This statement is unavailable. Reopen the original link or request a new one from the business.";
function failed(error: unknown) {
  if (error instanceof ApiError && error.code === "DUPLICATE")
    return "A dispute was already recorded for this entry.";
  return error instanceof ApiError &&
    [401, 403, 404, 410].includes(error.status)
    ? unavailable
    : explain(error);
}
export function CustomerStatement() {
  const [client] = useState(
    () =>
      new QueryClient({
        defaultOptions: {
          queries: { retry: false, gcTime: 0, networkMode: "always" },
        },
      }),
  );
  const [link, setLink] = useState<string>(),
    [error, fail] = useState<unknown>();
  const attempt = useRef<{
    token: string;
    key: ReturnType<typeof crypto.randomUUID>;
  } | null>(null);
  const started = useRef(false);
  async function exchange() {
    fail(undefined);
    try {
      const hash = window.location.hash.slice(1);
      if (hash) {
        history.replaceState(history.state, "", "/s");
        attempt.current = { token: hash, key: crypto.randomUUID() };
        sessionStorage.removeItem(storageKey);
      }
      if (attempt.current) {
        const { token, key } = attempt.current;
        const { linkId } = await check(
          api.POST("/public/sessions", {
            params: command(key),
            body: { token },
          }),
        );
        attempt.current = null;
        sessionStorage.setItem(storageKey, linkId);
      }
      const id = sessionStorage.getItem(storageKey);
      if (!id) throw new ApiError(404, "UNAVAILABLE");
      setLink(id);
    } catch (e) {
      fail(e);
    }
  }
  useEffect(() => {
    if (!started.current) {
      started.current = true;
      void exchange();
    }
    function reopen() {
      location.reload();
    }
    window.addEventListener("hashchange", reopen);
    return () => window.removeEventListener("hashchange", reopen);
  }, []);
  return (
    <main className="frame book publicBook">
      <div className="topbar">
        <Brand />
        <Theme />
      </div>
      <QueryClientProvider client={client}>
        {error ? (
          <div className="sheet stack">
            <Alert>{failed(error)}</Alert>
            <Button onClick={exchange}>Retry</Button>
          </div>
        ) : link ? (
          <Statement linkId={link} />
        ) : (
          <Loading />
        )}
      </QueryClientProvider>
    </main>
  );
}

function Statement({ linkId }: { linkId: string }) {
  const [expired, expire] = useState(false);
  const query = useInfiniteQuery({
    queryKey: ["shared", linkId],
    initialPageParam: undefined as string | undefined,
    enabled: !expired,
    refetchInterval: 60000,
    refetchOnWindowFocus: "always",
    queryFn: ({ pageParam, signal }) =>
      check(
        api.GET("/public/statement", {
          signal,
          params: {
            query: { cursor: pageParam },
            header: { "X-Statement": linkId },
          },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  const first = query.data?.pages[0];
  const deadline = first?.expiresAt;
  useEffect(() => {
    if (!deadline) return;
    const timer = setTimeout(
      () => expire(true),
      Math.max(0, Date.parse(deadline) - Date.now()),
    );
    function resume() {
      if (deadline && Date.parse(deadline) <= Date.now()) expire(true);
    }
    window.addEventListener("pageshow", resume);
    return () => {
      clearTimeout(timer);
      window.removeEventListener("pageshow", resume);
    };
  }, [deadline]);
  if (expired) return <Alert>{unavailable}</Alert>;
  if (query.isError)
    return (
      <div className="sheet stack">
        <Alert>{failed(query.error)}</Alert>
        <Button onClick={() => query.refetch()}>Retry</Button>
      </div>
    );
  if (!first) return <Loading />;
  const entries = query.data?.pages.flatMap((p) => p.items) ?? [];
  return (
    <article className="sheet stack">
      <div>
        <small>{first.supplier ? "Supplier" : "Customer"} statement</small>
        <h1>{first.businessName}</h1>
        <p>{period(first)}</p>
      </div>
      <div className="spread balanceLine">
        <span>Closing balance</span>
        <Amount value={first.summary.closingPaise} supplier={first.supplier} />
      </div>
      <div>
        <div className="spread">
          <span>Opening balance</span>
          <Amount
            value={first.summary.openingPaise}
            supplier={first.supplier}
          />
        </div>
        <p>
          Entries use the business’s point of view. This statement stays as it
          was when shared.
        </p>
      </div>
      {first.allowPayment &&
        !first.supplier &&
        BigInt(first.summary.closingPaise) > 0n && (
          <PublicPay due={first.summary.closingPaise} linkId={linkId} />
        )}
      {first.allowPdf && <Download linkId={linkId} />}
      {!first.supplier && <StopReminders linkId={linkId} />}
      <div>
        <h2>Entries</h2>
        {!entries.length && <p>No entries in this period.</p>}
        {entries.map((entry) => (
          <article className="review" key={entry.id}>
            <div className="spread">
              <strong>
                {labels[entry.type as Entry["type"]] ?? entry.type}
              </strong>
              <strong className="movementValue">
                {rupees(entry.deltaPaise)}
              </strong>
            </div>
            <div className="spread">
              <small>{readable(entry.entryDate)}</small>
              <Amount
                value={entry.runningBalancePaise}
                supplier={first.supplier}
              />
            </div>
            {first.allowDispute && (
              <Question linkId={linkId} entryId={entry.id} />
            )}
          </article>
        ))}
        {query.hasNextPage && (
          <Button
            variant="outline"
            busy={query.isFetchingNextPage}
            onClick={() => query.fetchNextPage()}
          >
            Older entries
          </Button>
        )}
      </div>
      <small>
        Private link · This session ends at{" "}
        {new Date(first.expiresAt).toLocaleTimeString("en-IN", {
          timeZone: "Asia/Kolkata",
          timeStyle: "short",
        })}{" "}
        IST.
      </small>
    </article>
  );
}

function Question({ linkId, entryId }: { linkId: string; entryId: string }) {
  const [reason, write] = useState(""),
    [sent, confirm] = useState<Models["Dispute"]>();
  const task = useTask(),
    key = useCommand();
  if (sent)
    return <p role="status">Dispute recorded · {sent.id.slice(0, 8)}</p>;
  return (
    <details>
      <summary>I disagree with this entry</summary>
      <form
        className="stack"
        onSubmit={(e) => {
          e.preventDefault();
          const body = { entryId, reason: reason.trim() };
          void task.run(async () =>
            confirm(
              await check(
                api.POST("/public/statement/disputes", {
                  params: {
                    header: {
                      "X-Statement": linkId,
                      ...command(key(body)).header,
                    },
                  },
                  body,
                }),
              ),
            ),
          );
        }}
      >
        <label className="field">
          What looks wrong?
          <textarea
            maxLength={1000}
            required
            value={reason}
            onChange={(e) => write(e.target.value)}
          />
        </label>
        <Button type="submit" busy={task.busy} disabled={!reason.trim()}>
          Submit dispute
        </Button>
        {!!task.problem && <Alert>{failed(task.problem)}</Alert>}
      </form>
    </details>
  );
}
