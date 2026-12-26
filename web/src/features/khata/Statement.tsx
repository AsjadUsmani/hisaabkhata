import { Fragment, useState } from "react";
import {
  useInfiniteQuery,
  useQuery,
  useQueryClient,
} from "@tanstack/react-query";
import {
  ArrowLeft,
  ArrowUpRight,
  ArrowDownLeft,
  CalendarDays,
  Pin,
  Star,
  UserRoundPen,
} from "lucide-react";
import { api, check, command, explain, type Models } from "@/lib/api";
import { Button, Alert, Loading, useTask } from "@/components/ui";
import { indiaDay, magnitude, rupees } from "@/lib/money";
import {
  type Account,
  type Entry,
  type Path,
  Amount,
  labels,
  options,
  modes,
  Retry,
  useCommand,
} from "./shared";
import { type Action, EntryForm } from "./EntryForm";

import { ranges, readable } from "../reports/period";
import { StatementTools } from "../reports/ShareTools";
type Filter = {
  preset?: Models["Preset"];
  from?: string;
  to?: string;
  mode?: Models["Mode"];
};
type Cursor = { cursor: string; snapshot: string } | undefined;

function Breakdown({
  summary,
  supplier,
}: {
  summary: Models["Summary"];
  supplier: boolean;
}) {
  const totals = [
    ["Opening", summary.openingPaise],
    [supplier ? "Bought" : "You gave", summary.givenPaise],
    [supplier ? "You paid" : "You got", summary.gotPaise],
    ["Closing", summary.closingPaise],
  ];
  return (
    <div className="summary">
      <dl>
        {totals.map(([key, value]) => (
          <div key={key}>
            <dt>{key}</dt>
            <dd>
              {BigInt(value) < 0n ? "Advance " : ""}
              {rupees(magnitude(value))}
            </dd>
          </div>
        ))}
      </dl>
      {summary.adjustmentsPaise !== "0" && (
        <small>Adjustments {rupees(summary.adjustmentsPaise)}</small>
      )}
      {summary.excludedNetPaise !== "0" && (
        <small>Other entries {rupees(summary.excludedNetPaise)}</small>
      )}
    </div>
  );
}

export function Statement({
  path,
  manage,
  canExport,
  payments,
  reminders,
  back,
  edit,
}: {
  path: Path;
  manage: boolean;
  canExport: boolean;
  payments: (a: Account) => void;
  reminders: (a: Account) => void;
  back: () => void;
  edit: (a: Account) => void;
}) {
  const cache = useQueryClient(),
    task = useTask(),
    key = useCommand();
  const [action, setAction] = useState<Action>(),
    [saved, setSaved] = useState<Models["Posting"]>();
  const [filter, setFilter] = useState<Filter>(() => {
    const q = new URLSearchParams(window.location.search),
      p = q.get("range"),
      mode = q.get("mode");
    return {
      preset:
        p && Object.hasOwn(ranges, p) ? (p as Models["Preset"]) : undefined,
      from: q.get("from") || undefined,
      to: q.get("to") || undefined,
      mode:
        mode && Object.hasOwn(modes, mode)
          ? (mode as Models["Mode"])
          : undefined,
    };
  });
  function change(next: Filter) {
    setFilter(next);
    const url = new URL(window.location.href);
    for (const name of ["preset", "from", "to", "mode"] as const) {
      const k = name === "preset" ? "range" : name;
      const val = next[name];
      if (val) url.searchParams.set(k, val);
      else url.searchParams.delete(k);
    }
    history.replaceState(history.state, "", url);
  }
  const account = useQuery({
    queryKey: ["khata", path, "details"],
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/accounts/{accountId}", {
          params: { path },
        }),
      ),
  });
  const valid =
    filter.preset !== "CUSTOM" ||
    !!(filter.from && filter.to && filter.from <= filter.to);
  const entries = useInfiniteQuery({
    queryKey: ["khata", path, "statement", filter],
    enabled: valid,
    initialPageParam: undefined as Cursor,
    queryFn: ({ pageParam, signal }) =>
      check(
        api.GET("/businesses/{businessId}/accounts/{accountId}/statement", {
          signal,
          params: { path, query: { ...filter, ...pageParam } },
        }),
      ),
    getNextPageParam: (last): Cursor =>
      last.nextCursor
        ? { cursor: last.nextCursor, snapshot: last.snapshot }
        : undefined,
  });
  const a = account.data;
  if (account.isError)
    return <Retry error={account.error} onClick={account.refetch} />;
  if (!a) return <Loading />;
  const supplier = a.settings.kind === "SUPPLIER",
    debit = supplier ? "BOUGHT_ON_CREDIT" : "YOU_GAVE",
    credit = supplier ? "YOU_PAID" : "YOU_GOT";
  const first = entries.data?.pages[0],
    rows = entries.data?.pages.flatMap((p) => p.items) ?? [];
  function start(action: Action) {
    task.clear();
    setSaved(undefined);
    setAction(action);
    window.scrollTo({ top: 0 });
  }
  function refreshed(post?: Models["Posting"]) {
    setAction(undefined);
    setSaved(post);
    void cache.invalidateQueries({ queryKey: ["khata"] });
  }
  function flag(field: "pinned" | "favourite") {
    const body = { pinned: !!a?.pinned, favourite: !!a?.favourite };
    body[field] = !body[field];
    task.run(async () => {
      await check(
        api.POST("/businesses/{businessId}/accounts/{accountId}/preferences", {
          params: { path, ...command() },
          body,
        }),
      );
      refreshed();
    });
  }
  if (action && !a.archived)
    return (
      <EntryForm
        account={a}
        path={path}
        action={action}
        close={() => setAction(undefined)}
        saved={refreshed}
      />
    );
  function undo(entry: Entry) {
    task.run(async () => {
      const body = { reason: "Undo latest entry" };
      const entryId = entry.id;
      const result = await check(
        api.POST(
          "/businesses/{businessId}/accounts/{accountId}/entries/{entryId}/reversals",
          {
            params: {
              path: { ...path, entryId },
              ...command(key({ entryId, body })),
            },
            body,
          },
        ),
      );
      refreshed(result);
    });
  }
  return (
    <section className="statement">
      <div className="spread">
        <Button variant="ghost" onClick={back}>
          <ArrowLeft size={18} />
          Accounts
        </Button>
        <div className="row tools">
          <Button
            variant="ghost"
            aria-label="Pin account"
            aria-pressed={a.pinned}
            disabled={task.busy}
            onClick={() => flag("pinned")}
          >
            <Pin size={19} fill={a.pinned ? "currentColor" : "none"} />
          </Button>
          <Button
            variant="ghost"
            aria-label="Favourite"
            aria-pressed={a.favourite}
            disabled={task.busy}
            onClick={() => flag("favourite")}
          >
            <Star size={19} fill={a.favourite ? "currentColor" : "none"} />
          </Button>
          {manage && (
            <Button
              variant="ghost"
              aria-label="Edit profile"
              onClick={() => edit(a)}
            >
              <UserRoundPen size={19} />
            </Button>
          )}
        </div>
      </div>
      <div className="accountHeader">
        <div>
          <small>{supplier ? "Supplier" : "Customer"}</small>
          <h2>{a.displayName}</h2>
        </div>
        <Amount supplier={supplier} value={a.balance.signedPaise} />
      </div>
      {manage && !supplier && !a.archived && (
        <div className="row">
          <Button variant="outline" onClick={() => payments(a)}>
            Request payment
          </Button>
          <Button variant="outline" onClick={() => reminders(a)}>
            Customer reminders
          </Button>
        </div>
      )}
      {a.oldestDue && (
        <p className="dueDate">
          {a.oldestDue < indiaDay() ? "Overdue since" : "Next due"}{" "}
          {readable(a.oldestDue)}
        </p>
      )}
      {saved && (
        <div role="status" className="spread saved">
          {saved.entries.length > 1
            ? "Entry corrected"
            : saved.entries[0].type === "REVERSAL"
              ? "Entry reversed"
              : "Entry saved"}
          {manage &&
            !a.archived &&
            saved.entries.length === 1 &&
            saved.entries[0].type !== "REVERSAL" && (
              <Button
                variant="ghost"
                busy={task.busy}
                onClick={() => undo(saved.entries[0])}
              >
                Undo
              </Button>
            )}
        </div>
      )}
      {task.problem != null && <Alert>{explain(task.problem)}</Alert>}
      <div className="filterBar">
        <CalendarDays size={19} aria-hidden />
        <select
          aria-label="Date range"
          value={filter.preset ?? ""}
          onChange={(e) =>
            change({
              mode: filter.mode,
              preset: (e.target.value as Models["Preset"]) || undefined,
            })
          }
        >
          <option value="">All dates</option>
          {options(ranges)}
        </select>
        <select
          aria-label="Filter payment mode"
          value={filter.mode ?? ""}
          onChange={(e) =>
            change({
              ...filter,
              mode: (e.target.value as Models["Mode"]) || undefined,
            })
          }
        >
          <option value="">All modes</option>
          {options(modes)}
        </select>
      </div>
      {filter.preset === "CUSTOM" && (
        <div className="pair">
          <label className="field">
            From
            <input
              type="date"
              value={filter.from ?? ""}
              onChange={(e) =>
                change({ ...filter, from: e.target.value || undefined })
              }
            />
          </label>
          <label className="field">
            To
            <input
              type="date"
              value={filter.to ?? ""}
              onChange={(e) =>
                change({ ...filter, to: e.target.value || undefined })
              }
            />
          </label>
        </div>
      )}
      {!valid ? (
        <p>Choose a start and end date in order.</p>
      ) : entries.isError ? (
        <Retry error={entries.error} onClick={entries.refetch} />
      ) : !first ? (
        <Loading />
      ) : (
        <>
          <Breakdown summary={first.summary} supplier={supplier} />
          <StatementTools
            supplier={supplier}
            key={[first.snapshot, first.from, first.to, filter.mode].join("/")}
            path={path}
            page={first}
            mode={filter.mode}
            manage={manage}
            canExport={canExport}
          />
          {rows.length === 0 && (
            <div className="empty">
              <h3>
                {first.snapshot === "0"
                  ? "Start this khata"
                  : "No entries match"}
              </h3>
              <p>
                {first.snapshot === "0"
                  ? "Use the buttons below to record the first entry."
                  : "Try changing the date or payment mode."}
              </p>
              {manage && !a.archived && first.snapshot === "0" && (
                <Button
                  variant="outline"
                  onClick={() => start({ type: "OPENING" })}
                >
                  Add opening balance
                </Button>
              )}
            </div>
          )}
          {rows.map((row, i) => {
            const outgoing = BigInt(row.deltaPaise) > 0n;
            return (
              <Fragment key={row.id}>
                {row.entryDate !== rows[i - 1]?.entryDate && (
                  <h3 className="day">{readable(row.entryDate)}</h3>
                )}
                <details className="movement">
                  <summary>
                    <span>
                      <strong>{labels[row.type]}</strong>
                      {row.paymentMode && (
                        <small> · {modes[row.paymentMode]}</small>
                      )}
                      {row.reversed && <small> · Reversed</small>}
                      {row.note && (
                        <small className="oneLine">{row.note}</small>
                      )}
                    </span>
                    <span className="text-right">
                      <strong className={outgoing ? "due" : "received"}>
                        {outgoing ? "+" : "−"}
                        {rupees(magnitude(row.deltaPaise))}
                      </strong>
                      <small className="running">
                        {BigInt(row.runningBalancePaise) < 0n
                          ? "Advance"
                          : "Balance"}{" "}
                        {rupees(magnitude(row.runningBalancePaise))}
                      </small>
                    </span>
                  </summary>
                  <div className="entryInfo">
                    {row.reason && <p>{row.reason}</p>}
                    {row.managedReceipt && (
                      <small>Linked receipt · Managed in Payments</small>
                    )}
                    {row.note && <p>{row.note}</p>}
                    {row.dueDate && <p>Due {readable(row.dueDate)}</p>}
                    {row.reference && <p>Reference {row.reference}</p>}
                    <small>
                      Entry {row.sequence} · Added{" "}
                      {new Date(row.createdAt).toLocaleString("en-IN", {
                        timeZone: "Asia/Kolkata",
                      })}{" "}
                      IST
                    </small>
                    {!a.archived &&
                      row.type !== "REVERSAL" &&
                      !row.reversed &&
                      !row.managedReceipt && (
                        <div className="row">
                          {outgoing && (
                            <Button
                              variant="outline"
                              onClick={() =>
                                start({ type: credit, against: row })
                              }
                            >
                              Apply payment here
                            </Button>
                          )}
                          {manage && (
                            <>
                              <Button
                                variant="ghost"
                                onClick={() =>
                                  start({
                                    type: row.type as Models["PostingKind"],
                                    original: row,
                                  })
                                }
                              >
                                Correct
                              </Button>
                              <Button
                                variant="ghost"
                                onClick={() =>
                                  start({ type: "REVERSAL", original: row })
                                }
                              >
                                Reverse
                              </Button>
                            </>
                          )}
                        </div>
                      )}
                  </div>
                </details>
              </Fragment>
            );
          })}
          {entries.hasNextPage && (
            <Button
              variant="ghost"
              busy={entries.isFetchingNextPage}
              onClick={() => entries.fetchNextPage()}
            >
              Earlier entries
            </Button>
          )}
        </>
      )}
      {manage && !a.archived && (
        <details className="adjust">
          <summary>Other entries</summary>
          <div className="row">
            <Button
              variant="outline"
              onClick={() => start({ type: "DISCOUNT" })}
            >
              Discount
            </Button>
            <Button
              variant="outline"
              onClick={() => start({ type: "WRITE_OFF" })}
            >
              Write-off
            </Button>
          </div>
        </details>
      )}
      {a.archived ? (
        <p className="notice">
          Archived · Read only.{" "}
          {manage ? "Open Edit profile to restore this account." : ""}
        </p>
      ) : (
        <footer className="pair fixedActions">
          <Button className="outBtn" onClick={() => start({ type: debit })}>
            <ArrowUpRight size={20} />
            {labels[debit]}
          </Button>
          <Button className="inBtn" onClick={() => start({ type: credit })}>
            <ArrowDownLeft size={20} />
            {labels[credit]}
          </Button>
        </footer>
      )}
    </section>
  );
}
