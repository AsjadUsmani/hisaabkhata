"use client";
import { useState } from "react";
import {
  useQuery,
  useInfiniteQuery,
  useQueryClient,
} from "@tanstack/react-query";
import { ArrowLeft, ChevronRight, RefreshCw } from "lucide-react";
import { api, check, command, explain, type Models } from "@/lib/api";
import { rupees } from "@/lib/money";
import { Button, Loading, Alert, useTask } from "@/components/ui";
import { Retry, type Account, useCommand } from "../khata/shared";
import {
  Code,
  Summary,
  states,
  open,
  eventNames,
  moment,
  RequestForm,
} from "./common";
import { ConfirmDeposit, Receipt } from "./Actions";

type Props = {
  business: Models["Business"];
  account?: Account;
  back: () => void;
  profile: () => void;
};
export function Payments({ business, account, back, profile }: Props) {
  const businessId = business.id,
    owner = business.role === "OWNER";
  const [selection, choose] = useState<string>();
  const cache = useQueryClient();
  function changed() {
    void cache.invalidateQueries({ queryKey: ["khata"] });
    void cache.invalidateQueries({ queryKey: ["payments", businessId] });
  }
  const list = useInfiniteQuery({
    queryKey: ["payments", businessId, "list", account?.id],
    staleTime: 0,
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam, signal }) =>
      check(
        api.GET("/businesses/{businessId}/payment-requests", {
          signal,
          params: {
            path: { businessId },
            query: { accountId: account?.id, cursor: pageParam },
          },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  const rows = list.data?.pages.flatMap((p) => p.items) ?? [];
  function select(id?: string) {
    choose(id);
    window.scrollTo({ top: 0 });
  }
  return (
    <section className="book stack reportPage payments">
      <div className="spread">
        <Button
          variant="ghost"
          onClick={() => {
            changed();
            if (selection) select();
            else back();
          }}
        >
          <ArrowLeft size={18} />
          {selection ? "Requests" : account ? "Ledger" : "Khata"}
        </Button>
        <h2>Payments</h2>
      </div>
      <div className="sheet stack">
        <div>
          <small>{account ? "Customer" : "Business"}</small>
          <h3>{account?.displayName ?? business.profile.name}</h3>
        </div>
        {selection ? (
          <Details
            businessId={businessId}
            requestId={selection}
            owner={owner}
            reload={changed}
          />
        ) : (
          <>
            {account ? (
              <RequestForm
                path={{ businessId, accountId: account.id }}
                due={account.balance.signedPaise}
                onCreate={(v) => {
                  changed();
                  select(v.id);
                }}
              />
            ) : (
              <>
                <p>
                  Open a customer ledger and choose Request payment to collect a
                  specific amount.
                </p>
                {owner && <Settings business={business} profile={profile} />}
              </>
            )}
            <div>
              <div className="spread">
                <h3>Payment requests</h3>
                <Button
                  variant="ghost"
                  onClick={() => list.refetch()}
                  busy={list.isFetching}
                >
                  <RefreshCw size={17} />
                  Refresh
                </Button>
              </div>
              {list.isError ? (
                <Retry error={list.error} onClick={list.refetch} />
              ) : list.isPending ? (
                <Loading />
              ) : !rows.length ? (
                <p>No payment requests yet.</p>
              ) : (
                rows.map((v) => (
                  <button
                    key={v.id}
                    className="line requestLine"
                    onClick={() => select(v.id)}
                  >
                    <div>
                      {!account && (
                        <strong>
                          {v.accountName}
                          <br />
                        </strong>
                      )}
                      {v.mode === "UPI" ? "UPI" : "Sandbox"} ·{" "}
                      {v.id.slice(0, 8)}
                      <small>{states[v.state]}</small>
                      {v.lastEvent === "REVIEW" && <small>Needs review</small>}
                    </div>
                    <strong>{rupees(v.amountPaise)}</strong>
                    <ChevronRight size={18} />
                  </button>
                ))
              )}
              {list.hasNextPage && (
                <Button
                  busy={list.isFetchingNextPage}
                  onClick={() => list.fetchNextPage()}
                  variant="outline"
                >
                  More requests
                </Button>
              )}
            </div>
          </>
        )}
      </div>
    </section>
  );
}

function Settings({ business, profile }: Pick<Props, "business" | "profile">) {
  const businessId = business.id,
    path = { businessId },
    cache = useQueryClient();
  const [jobId, setJob] = useState<string>(),
    [counter, show] = useState(false);
  const config = useQuery({
    queryKey: ["payments", businessId, "gateway"],
    queryFn: () =>
      check(api.GET("/businesses/{businessId}/gateway", { params: { path } })),
    staleTime: 0,
  });
  const qr = useQuery({
    queryKey: ["payments", businessId, "counter", business.version],
    enabled: counter,
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/counter-qr", { params: { path } }),
      ),
  });
  const job = useQuery({
    queryKey: ["payments", businessId, "reconcile", jobId],
    enabled: !!jobId,
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/jobs/{jobId}", {
          params: { path: { businessId, jobId: jobId! } },
        }),
      ),
    refetchInterval: (q) => (q.state.data?.state === "PENDING" ? 1500 : false),
  });
  const task = useTask(),
    key = useCommand(),
    configData = config.data;
  function toggle() {
    if (!configData) return;
    void task.run(async () => {
      const body = { enabled: !configData.enabled };
      await check(
        api.PATCH("/businesses/{businessId}/gateway", {
          params: {
            path,
            header: {
              ...command(key([body, configData.version])).header,
              "If-Match": '"' + configData.version + '"',
            },
          },
          body,
        }),
      );
      await cache.invalidateQueries({ queryKey: ["payments"] });
    });
  }
  function run() {
    void task.run(async () => {
      const result = await check(
        api.POST("/businesses/{businessId}/reconciliations", {
          params: { path, ...command(key(["reconcile", jobId])) },
        }),
      );
      setJob(result.id);
    });
  }
  return (
    <>
      <div className="inset stack">
        <div>
          <h3>Simple UPI</h3>
          <p>
            {business.profile.upiId ??
              "Add the business UPI ID to generate QR codes."}
          </p>
        </div>
        <div className="row">
          <Button variant="outline" onClick={profile}>
            {business.profile.upiId ? "Edit UPI ID" : "Add UPI ID"}
          </Button>
          {business.profile.upiId && (
            <Button
              variant="ghost"
              aria-expanded={counter}
              onClick={() => show(!counter)}
            >
              {counter ? "Hide QR" : "Counter QR"}
            </Button>
          )}
        </div>
        {counter &&
          (qr.isError ? (
            <Retry error={qr.error} onClick={qr.refetch} />
          ) : qr.data ? (
            <Code code={qr.data} counter />
          ) : (
            <Loading />
          ))}
      </div>
      {config.isError ? (
        <Retry error={config.error} onClick={config.refetch} />
      ) : !configData ? (
        <Loading />
      ) : configData.available ? (
        <div className="inset stack">
          <div>
            <h3>Test gateway · {configData.enabled ? "Enabled" : "Off"}</h3>
            <p>
              This local sandbox accepts simulated UPI payments. Test receipts
              affect your ledger. Use sample accounts only.
            </p>
          </div>
          <div className="row">
            <Button variant="outline" busy={task.busy} onClick={toggle}>
              {configData.enabled
                ? "Pause test gateway"
                : "Enable test gateway"}
            </Button>
            {configData.endpoint && (
              <Button
                variant="ghost"
                disabled={task.busy}
                busy={
                  !!jobId && (job.isPending || job.data?.state === "PENDING")
                }
                onClick={run}
              >
                Reconcile now
              </Button>
            )}
          </div>
          {job.isError ? (
            <Retry error={job.error} onClick={job.refetch} />
          ) : (
            job.data && (
              <div role="status">
                {job.data.state === "DONE" ? (
                  <>
                    Recovered {job.data.recovered} missed callbacks ·{" "}
                    {job.data.flagged} events need review
                    <Button
                      variant="ghost"
                      onClick={() => {
                        void cache.invalidateQueries({ queryKey: ["khata"] });
                        void cache.invalidateQueries({
                          queryKey: ["payments", businessId, "list"],
                        });
                      }}
                    >
                      Refresh balances
                    </Button>
                  </>
                ) : job.data.state === "FAILED" ? (
                  "Reconciliation failed. Retry the check."
                ) : (
                  "Checking provider records…"
                )}
              </div>
            )
          )}
          {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
        </div>
      ) : (
        <p>Gateway payments are unavailable in this environment.</p>
      )}
    </>
  );
}

function Details({
  businessId,
  requestId,
  owner,
  reload,
}: {
  businessId: string;
  requestId: string;
  owner: boolean;
  reload: () => void;
}) {
  const path = { businessId, requestId },
    task = useTask(),
    key = useCommand();
  const order = useQuery({
    queryKey: ["payments", businessId, "order", requestId],
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/payment-requests/{requestId}", {
          params: { path },
        }),
      ),
    staleTime: 0,
  });
  const payments = useInfiniteQuery({
    queryKey: ["payments", businessId, "receipts", requestId],
    initialPageParam: undefined as string | undefined,
    staleTime: 0,
    queryFn: ({ pageParam }) =>
      check(
        api.GET(
          "/businesses/{businessId}/payment-requests/{requestId}/payments",
          { params: { path, query: { cursor: pageParam } } },
        ),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  const events = useInfiniteQuery({
    queryKey: ["payments", businessId, "events", requestId],
    initialPageParam: undefined as string | undefined,
    staleTime: 0,
    queryFn: ({ pageParam }) =>
      check(
        api.GET(
          "/businesses/{businessId}/payment-requests/{requestId}/events",
          { params: { path, query: { cursor: pageParam } } },
        ),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  const [ask, confirm] = useState(false);
  const v = order.data;
  if (order.isError)
    return <Retry error={order.error} onClick={order.refetch} />;
  if (!v) return <Loading />;
  const rows = payments.data?.pages.flatMap((p) => p.items) ?? [],
    history = events.data?.pages.flatMap((p) => p.items) ?? [];
  function cancel() {
    void task.run(async () => {
      await check(
        api.POST(
          "/businesses/{businessId}/payment-requests/{requestId}/cancel",
          { params: { path, ...command(key(requestId)) } },
        ),
      );
      confirm(false);
      reload();
    });
  }
  return (
    <>
      <strong>{v.accountName}</strong>
      <Summary data={v} />
      <div className="row">
        <Button variant="outline" busy={order.isFetching} onClick={reload}>
          <RefreshCw size={17} />
          Refresh payment
        </Button>
        {open(v) && (
          <Button variant="ghost" onClick={() => confirm(!ask)}>
            {ask ? "Keep request" : "Cancel request"}
          </Button>
        )}
      </div>
      {ask && open(v) && (
        <div className="inset">
          <p>
            Closing a request keeps every receipt. Previously saved UPI codes
            may still transfer funds.
          </p>
          <Button variant="danger" busy={task.busy} onClick={cancel}>
            Confirm cancellation
          </Button>
        </div>
      )}
      {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
      {v.mode === "UPI" &&
        open(v) &&
        (owner ? (
          <ConfirmDeposit
            key={v.receivedPaise}
            data={v}
            businessId={businessId}
            reload={reload}
          />
        ) : (
          <p>Only the owner can confirm a bank deposit.</p>
        ))}
      <div>
        <h3>Receipts</h3>
        {payments.isError ? (
          <Retry error={payments.error} onClick={payments.refetch} />
        ) : payments.isPending ? (
          <Loading />
        ) : !rows.length ? (
          <p>No verified receipts yet.</p>
        ) : (
          rows.map((r) => (
            <Receipt
              key={[r.id, r.refundedPaise, r.pendingPaise, r.reversed].join(
                "/",
              )}
              data={r}
              owner={owner}
              businessId={businessId}
              reload={reload}
            />
          ))
        )}
        {payments.hasNextPage && (
          <Button
            variant="ghost"
            busy={payments.isFetchingNextPage}
            onClick={() => payments.fetchNextPage()}
          >
            More receipts
          </Button>
        )}
      </div>
      {v.mode === "SANDBOX" && (
        <div>
          <h3>Test gateway events</h3>
          {events.isError ? (
            <Retry error={events.error} onClick={events.refetch} />
          ) : events.isPending ? (
            <Loading />
          ) : !history.length ? (
            <p>Refresh after submitting your test payment.</p>
          ) : (
            history.map((event) => (
              <div className="line" key={event.eventId}>
                <div>
                  {eventNames[event.outcome] ?? event.outcome}
                  <small>
                    {moment(event.occurredAt)} · {event.eventId.slice(0, 8)}
                  </small>
                </div>
                <strong>{rupees(event.amountPaise)}</strong>
              </div>
            ))
          )}
          {events.hasNextPage && (
            <Button
              variant="ghost"
              busy={events.isFetchingNextPage}
              onClick={() => events.fetchNextPage()}
            >
              More events
            </Button>
          )}
        </div>
      )}
    </>
  );
}
