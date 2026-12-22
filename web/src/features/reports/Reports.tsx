import { useState } from "react";
import { useInfiniteQuery } from "@tanstack/react-query";
import { BarChart, Bar, XAxis, YAxis, ResponsiveContainer } from "recharts";
import { ChevronRight, ArrowLeft, RefreshCw } from "lucide-react";
import { Button, Loading, Field } from "@/components/ui";
import { api, check, type Models } from "@/lib/api";
import { indiaDay, rupees, magnitude } from "@/lib/money";
import { type Entry, labels, options, Retry } from "../khata/shared";
import { period, ranges, readable } from "./period";
import { Download } from "./Download";

type Kind = Exclude<Models["ReportType"], "STATEMENT">;
const kinds: Record<Kind, string> = {
  RECEIVE_PAY: "To receive and to pay",
  COLLECTIONS_DAY: "Daily collections",
  COLLECTIONS_MONTH: "Monthly collections",
  CASH_FLOW: "Cash flow",
  AGEING: "Ageing",
  TOP_DEBTORS: "Top debtors",
  PAYMENT_MODES: "Payment modes",
  STAFF_ACTIVITY: "Staff activity",
};
const descriptions: Record<Kind, string> = {
  RECEIVE_PAY: "Open balances and advances at the end of the period.",
  AGEING:
    "Outstanding customer dues grouped by days since the due date at period end.",
  TOP_DEBTORS: "Customers with the largest outstanding balances at period end.",
  CASH_FLOW: "Customer receipts less supplier payments, including reversals.",
  COLLECTIONS_DAY: "Customer payments after reversals, grouped by day.",
  COLLECTIONS_MONTH: "Customer payments after reversals, grouped by month.",
  PAYMENT_MODES: "Net customer receipts and supplier payments by payment mode.",
  STAFF_ACTIVITY:
    "Entry count and net change by membership ID and account type.",
};
type Filter = { preset?: Models["Preset"]; from?: string; to?: string };
type Cursor = { cursor: string; snapshot: string } | undefined;
type Props = { businessId: string; canExport: boolean; close: () => void };
function initial() {
  const q = new URLSearchParams(location.search);
  const type = q.get("report"),
    preset = q.get("period");
  const filter: Filter = {
    preset:
      preset && Object.hasOwn(ranges, preset)
        ? (preset as Models["Preset"])
        : undefined,
  };
  if (filter.preset === "CUSTOM") {
    filter.from = q.get("since") ?? "";
    filter.to = q.get("until") ?? "";
  }
  return {
    filter,
    reportType:
      type && Object.hasOwn(kinds, type)
        ? (type as Kind)
        : ("RECEIVE_PAY" as Kind),
  };
}
export function Reports({ businessId, canExport, close }: Props) {
  const [{ filter, reportType }, set] = useState(initial);
  const [active, inspect] = useState<string>();
  const path = { businessId, reportType };
  function change(type: Kind, range: Filter) {
    set({ reportType: type, filter: range });
    inspect(undefined);
    const url = new URL(location.href);
    url.searchParams.set("report", type);
    for (const [k, v] of Object.entries({
      period: range.preset,
      since: range.from,
      until: range.to,
    })) {
      if (v) url.searchParams.set(k, v);
      else url.searchParams.delete(k);
    }
    history.replaceState(history.state, "", url);
  }
  const valid =
    filter.preset !== "CUSTOM" ||
    !!(
      filter.from &&
      filter.to &&
      filter.from <= filter.to &&
      filter.to <= indiaDay()
    );
  const data = useInfiniteQuery({
    queryKey: ["khata", businessId, "report", reportType, filter],
    initialPageParam: undefined as Cursor,
    enabled: valid,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
    refetchOnMount: "always",
    queryFn: ({ pageParam, signal }) =>
      check(
        api.GET("/businesses/{businessId}/reports/{reportType}", {
          signal,
          params: { path, query: pageParam ?? filter },
        }),
      ),
    getNextPageParam: (last): Cursor =>
      last.nextCursor
        ? { snapshot: last.snapshot, cursor: last.nextCursor }
        : undefined,
  });
  const rows = data.data?.pages.flatMap((p) => p.items) ?? [],
    first = data.data?.pages[0];
  const maximum = rows.reduce((n, r) => {
    const value = BigInt(magnitude(r.amountPaise));
    return value > n ? value : n;
  }, 1n);
  const selection = rows.find((r) => r.drilldown === active);
  return (
    <section className="book stack reportPage">
      <div className="spread">
        <Button variant="ghost" onClick={close}>
          <ArrowLeft size={18} />
          Khata
        </Button>
        <h2>Reports</h2>
      </div>
      <div className="reportFilter">
        <label className="field">
          Report
          <select
            value={reportType}
            onChange={(e) => change(e.target.value as Kind, filter)}
          >
            {options(kinds)}
          </select>
        </label>
        <label className="field">
          Period
          <select
            value={filter.preset ?? ""}
            onChange={(e) =>
              change(reportType, {
                preset: (e.target.value as Filter["preset"]) || undefined,
              })
            }
          >
            <option value="">All dates</option>
            {options(ranges)}
          </select>
        </label>
        {filter.preset === "CUSTOM" && (
          <>
            <Field
              label="From"
              type="date"
              value={filter.from ?? ""}
              max={filter.to || indiaDay()}
              onChange={(e) =>
                change(reportType, { ...filter, from: e.target.value })
              }
            />
            <Field
              label="To"
              type="date"
              value={filter.to ?? ""}
              min={filter.from}
              max={indiaDay()}
              onChange={(e) =>
                change(reportType, { ...filter, to: e.target.value })
              }
            />
          </>
        )}
      </div>
      {!valid ? (
        <p role="status">Choose a start and end date through today.</p>
      ) : data.isError ? (
        <Retry error={data.error} onClick={data.refetch} />
      ) : !first ? (
        <Loading />
      ) : (
        <div className="sheet">
          <div className="spread">
            <div>
              <h3>{kinds[reportType]}</h3>
              <small>{period(first)}</small>
            </div>
            <Button
              variant="ghost"
              busy={data.isFetching}
              onClick={() => {
                inspect(undefined);
                void data.refetch();
              }}
            >
              <RefreshCw size={16} />
              Refresh
            </Button>
          </div>
          <p>{descriptions[reportType]}</p>
          {selection ? (
            <Drilldown
              key={first.snapshot + selection.drilldown}
              path={path}
              row={selection}
              snapshot={first.snapshot}
              back={() => inspect(undefined)}
            />
          ) : (
            <>
              {!rows.some((r) => r.count > 0) && (
                <div className="empty">
                  No matching entries. Try a different period.
                </div>
              )}
              <div className="reportRows">
                {rows.map((row) => {
                  const rate = Number(
                    (BigInt(magnitude(row.amountPaise)) * 1000n) / maximum,
                  );
                  const color =
                    reportType === "COLLECTIONS_DAY" ||
                    reportType === "COLLECTIONS_MONTH"
                      ? "var(--got)"
                      : reportType === "TOP_DEBTORS" ||
                          reportType === "AGEING" ||
                          row.label === "To receive"
                        ? "var(--due)"
                        : "var(--brand)";
                  return (
                    <button
                      key={row.drilldown}
                      className="reportRow"
                      disabled={!row.count}
                      onClick={() => {
                        inspect(row.drilldown);
                        window.scrollTo({ top: 0 });
                      }}
                    >
                      <span>
                        {row.label}
                        <small>
                          {row.count} {row.count === 1 ? "entry" : "entries"}
                        </small>
                      </span>
                      <strong style={{ color }}>
                        {rupees(row.amountPaise)}
                      </strong>
                      {row.count > 0 && <ChevronRight aria-hidden size={20} />}
                      <div className="spark" aria-hidden="true">
                        {rate > 0 && (
                          <ResponsiveContainer width="100%" height={6}>
                            <BarChart
                              margin={{ top: 0, right: 0, bottom: 0, left: 0 }}
                              layout="vertical"
                              accessibilityLayer={false}
                              data={[{ rate }]}
                            >
                              <XAxis hide type="number" domain={[0, 1000]} />
                              <YAxis hide type="category" />
                              <Bar
                                dataKey="rate"
                                fill={color}
                                barSize={6}
                                isAnimationActive={false}
                              />
                            </BarChart>
                          </ResponsiveContainer>
                        )}
                      </div>
                    </button>
                  );
                })}
              </div>
              {data.hasNextPage && (
                <Button
                  variant="ghost"
                  busy={data.isFetchingNextPage}
                  onClick={() => data.fetchNextPage()}
                >
                  More results
                </Button>
              )}
              {canExport && (
                <Download
                  key={first.snapshot}
                  businessId={businessId}
                  input={{
                    report: reportType,
                    snapshot: first.snapshot,
                    filters: {},
                  }}
                />
              )}
            </>
          )}
        </div>
      )}
    </section>
  );
}

function Drilldown({
  path,
  row,
  snapshot,
  back,
}: {
  path: { businessId: string; reportType: Kind };
  row: Models["ReportRow"];
  snapshot: string;
  back: () => void;
}) {
  const { drilldown } = row;
  const data = useInfiniteQuery({
    queryKey: ["khata", path, "entries", snapshot, drilldown],
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam, signal }) =>
      check(
        api.GET("/businesses/{businessId}/reports/{reportType}/entries", {
          signal,
          params: { path, query: { snapshot, drilldown, cursor: pageParam } },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  return (
    <div className="reportRows">
      <Button variant="ghost" onClick={back}>
        <ArrowLeft size={18} />
        All results
      </Button>
      <div className="spread">
        <h3>{row.label}</h3>
        <strong className="money">{rupees(row.amountPaise)}</strong>
      </div>
      {data.isError ? (
        <Retry error={data.error} onClick={data.refetch} />
      ) : data.isPending ? (
        <Loading />
      ) : (
        data.data.pages
          .flatMap((p) => p.items)
          .map((e) => (
            <div className="line" key={e.entryId}>
              <div>
                <strong>{e.name}</strong>
                <small>
                  {readable(e.entryDate)} ·{" "}
                  {labels[e.type as Entry["type"]] ?? e.type}
                </small>
                <small>Ledger change {rupees(e.deltaPaise)}</small>
              </div>
              <div className="numeric">
                <small>
                  {path.reportType === "AGEING" ? "Outstanding" : "In total"}
                </small>
                <strong>{rupees(e.contributionPaise)}</strong>
              </div>
            </div>
          ))
      )}
      {data.hasNextPage && (
        <Button
          variant="ghost"
          busy={data.isFetchingNextPage}
          onClick={() => data.fetchNextPage()}
        >
          More entries
        </Button>
      )}
    </div>
  );
}
