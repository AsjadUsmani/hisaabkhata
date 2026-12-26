"use client";
import { useEffect, useState } from "react";
import dynamic from "next/dynamic";
import { Disputes } from "../reports/Disputes";
import {
  useInfiniteQuery,
  useQueryClient,
  useQuery,
} from "@tanstack/react-query";
import {
  ArrowLeftRight,
  BookOpen,
  LockKeyhole,
  Pin,
  Plus,
  Search,
  Settings,
  Star,
} from "lucide-react";
import { api, check, type Models } from "@/lib/api";
import { DirectoryFilters } from "./DirectoryFilters";
import { rupees } from "@/lib/money";
import { Button, Loading } from "@/components/ui";
import { Contact } from "./Contact";
import { Statement } from "./Statement";
import { Amount, type Account, Retry, options } from "./shared";

const Reminders = dynamic(
  () => import("../reminders/Reminders").then((m) => m.Reminders),
  { loading: () => <Loading /> },
);
const Payments = dynamic(
  () => import("../payments/Payments").then((m) => m.Payments),
  { ssr: false, loading: () => <Loading /> },
);
const Reports = dynamic(
  () => import("../reports/Reports").then((m) => m.Reports),
  { ssr: false, loading: () => <Loading /> },
);
type Filters = Models["Filters"];
const statusLabels = {
  DUE: "Due",
  ADVANCE: "Advance",
  SETTLED: "Settled",
  OVERDUE: "Overdue",
};
const sortLabels = {
  RECENT: "Recent activity",
  NAME: "Name",
  HIGHEST_DUE: "Highest due",
  OLDEST_DUE: "Oldest due",
};
const kinds = { CUSTOMER: "Customers", SUPPLIER: "Suppliers" };
function initial(): Filters {
  const args = new URLSearchParams(window.location.search),
    state: Filters = {};
  for (const [name, map] of [
    ["kind", kinds],
    ["sort", sortLabels],
    ["status", statusLabels],
  ] as const) {
    const val = args.get(name);
    if (val && Object.hasOwn(map, val)) Object.assign(state, { [name]: val });
  }
  for (const field of ["minPaise", "maxPaise"] as const) {
    const x = args.get(field);
    if (x && /^(0|[1-9][0-9]{0,18})$/.test(x)) state[field] = x;
  }
  for (const field of ["activityFrom", "activityTo"] as const) {
    const x = args.get(field);
    if (x && /^\d{4}-\d{2}-\d{2}$/.test(x)) state[field] = x;
  }
  if (args.get("archived") === "true") state.archived = true;
  return state;
}
export function Khata({
  business,
  back,
  profile,
  security,
}: {
  business: Models["Business"];
  back: () => void;
  profile: () => void;
  security: () => void;
}) {
  const businessId = business.id,
    manage = business.role !== "STAFF";
  const [selected, select] = useState<string>(),
    [editor, edit] = useState<"new" | Account>(),
    [filters, setFilters] = useState<Filters>(initial),
    [search, setSearch] = useState(""),
    [q, setQ] = useState("");
  const cache = useQueryClient();
  const [panel, show] = useState<
    "reports" | "disputes" | "payments" | "reminders"
  >();
  const [payAccount, setPayAccount] = useState<Account>();
  function reminders(a?: Account) {
    setPayAccount(a);
    show("reminders");
    window.scrollTo({ top: 0 });
  }
  function payments(a?: Account) {
    setPayAccount(a);
    show("payments");
    window.scrollTo({ top: 0 });
  }
  const rights = useQuery({
    queryKey: ["khata", businessId, "rights"],
    queryFn: ({ signal }) =>
      check(
        api.GET("/businesses/{businessId}/reports/access", {
          signal,
          params: { path: { businessId } },
        }),
      ),
  });
  function leave() {
    show(undefined);
    window.scrollTo({ top: 0 });
  }
  useEffect(() => {
    const timer = setTimeout(() => setQ(search.trim()), 80);
    return () => clearTimeout(timer);
  }, [search]);
  function change(patch: Filters) {
    const next = { ...filters, ...patch };
    setFilters(next);
    const url = new URL(window.location.href);
    for (const k of [
      "kind",
      "status",
      "sort",
      "minPaise",
      "maxPaise",
      "activityFrom",
      "activityTo",
      "archived",
    ] as const) {
      const v = next[k];
      if (v) url.searchParams.set(k, String(v));
      else url.searchParams.delete(k);
    }
    history.replaceState(history.state, "", url);
  }
  const accounts = useInfiniteQuery({
    queryKey: ["khata", businessId, "list", filters, q],
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam, signal }) =>
      check(
        api.GET("/businesses/{businessId}/accounts", {
          signal,
          params: {
            path: { businessId },
            query: { ...filters, q: q || undefined, cursor: pageParam },
          },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  const all = accounts.data?.pages.flatMap((page) => page.items) ?? [],
    totals = accounts.data?.pages[0].totals;
  function open(id?: string) {
    select(id);
    window.scrollTo({ top: 0 });
  }
  if (panel === "reports" && rights.data?.reports && !rights.isError)
    return (
      <Reports
        businessId={businessId}
        canExport={rights.data.exports}
        close={leave}
      />
    );
  if (panel === "reminders" && manage)
    return (
      <Reminders
        businessId={businessId}
        account={payAccount}
        owner={business.role === "OWNER"}
        back={leave}
      />
    );
  if (panel === "payments" && manage)
    return (
      <Payments
        business={business}
        account={payAccount}
        back={leave}
        profile={profile}
      />
    );
  if (panel === "disputes" && manage)
    return (
      <Disputes
        businessId={businessId}
        close={leave}
        open={(id) => {
          leave();
          open(id);
        }}
      />
    );
  if (editor)
    return (
      <Contact
        businessId={businessId}
        account={editor === "new" ? undefined : editor}
        close={() => edit(undefined)}
        saved={(a) => {
          void cache.invalidateQueries({ queryKey: ["khata"] });
          void cache.invalidateQueries({ queryKey: ["contact"] });
          edit(undefined);
          open(a.id);
        }}
      />
    );
  const reset = () => {
    change({
      status: undefined,
      sort: undefined,
      kind: undefined,
      tag: undefined,
      activityFrom: undefined,
      activityTo: undefined,
      minPaise: undefined,
      maxPaise: undefined,
      archived: undefined,
    });
    setSearch("");
    setQ("");
  };
  return (
    <section className="book">
      <div className="spread bookNav">
        <div>
          <small>Khata</small>
          <h2>{business.profile.name}</h2>
        </div>
        <div className="row">
          {manage && (
            <Button variant="ghost" onClick={() => reminders()}>
              Reminders
            </Button>
          )}
          {manage && (
            <Button variant="ghost" onClick={() => payments()}>
              Payments
            </Button>
          )}
          {rights.data?.reports && !rights.isError && (
            <Button variant="ghost" onClick={() => show("reports")}>
              Reports
            </Button>
          )}
          {manage && (
            <Button variant="ghost" onClick={() => show("disputes")}>
              Disputes
            </Button>
          )}
          <Button variant="ghost" onClick={back}>
            <ArrowLeftRight size={17} />
            Businesses
          </Button>
          {business.role === "OWNER" && (
            <Button
              variant="ghost"
              onClick={profile}
              aria-label="Business settings"
            >
              <Settings size={18} />
            </Button>
          )}
          <Button variant="ghost" onClick={security}>
            <LockKeyhole size={17} />
            Security
          </Button>
        </div>
      </div>
      {rights.isError && (
        <Retry error={rights.error} onClick={rights.refetch} />
      )}
      <div className={"bookPages " + (selected ? "hasSelection" : "")}>
        <aside className="contacts" aria-label="Accounts">
          <div className="spread">
            <h3>Accounts</h3>
            {manage && (
              <Button onClick={() => edit("new")}>
                <Plus size={18} />
                Add account
              </Button>
            )}
          </div>
          <label className="searchBox">
            <Search size={19} />
            <input
              aria-label="Search accounts"
              placeholder="Name, mobile, tag or note"
              type="search"
              value={search}
              maxLength={100}
              onChange={(e) => setSearch(e.target.value)}
            />
          </label>
          <div className="filterBar">
            <select
              aria-label="Account kind"
              value={filters.kind ?? ""}
              onChange={(e) =>
                change({
                  kind: (e.target.value as Filters["kind"]) || undefined,
                })
              }
            >
              <option value="">Everyone</option>
              {options(kinds)}
            </select>
            <select
              aria-label="Balance status"
              value={filters.status ?? ""}
              onChange={(e) =>
                change({
                  status: (e.target.value as Filters["status"]) || undefined,
                })
              }
            >
              <option value="">All balances</option>
              {options(statusLabels)}
            </select>
            <select
              aria-label="Sort accounts"
              value={filters.sort ?? "RECENT"}
              onChange={(e) =>
                change({ sort: e.target.value as Filters["sort"] })
              }
            >
              {options(sortLabels)}
            </select>
          </div>
          <DirectoryFilters
            businessId={businessId}
            filters={filters}
            apply={change}
            reset={reset}
          />
          {totals && (
            <div className="pair totals">
              <span>
                To receive
                <strong className="due">{rupees(totals.receivePaise)}</strong>
              </span>
              <span>
                To pay<strong>{rupees(totals.payPaise)}</strong>
              </span>
            </div>
          )}
          {accounts.isError ? (
            <Retry error={accounts.error} onClick={accounts.refetch} />
          ) : accounts.isPending ? (
            <Loading />
          ) : all.length === 0 ? (
            <div className="empty">
              {q ||
              Object.entries(filters).some(
                ([k, v]) => k !== "sort" && v != null,
              ) ? (
                <>
                  <h3>No matches</h3>
                  <p>Try a different name or number.</p>
                  <Button variant="ghost" onClick={reset}>
                    Clear filters
                  </Button>
                </>
              ) : (
                <>
                  <h3>
                    {manage ? "Add your first account" : "No accounts assigned"}
                  </h3>
                  <p>
                    {manage
                      ? "Start with a customer or supplier’s name and mobile number."
                      : "Ask the owner to assign an account to you."}
                  </p>
                </>
              )}
            </div>
          ) : (
            all.map((a) => (
              <button
                key={a.id}
                className="line person"
                aria-pressed={a.id === selected}
                onClick={() => open(a.id)}
              >
                <div>
                  <strong>{a.displayName}</strong>
                  <small>
                    {a.pinned && <Pin size={14} aria-label="Pinned" />}
                    {a.favourite && <Star size={14} aria-label="Favourite" />}
                    {a.settings.kind === "SUPPLIER" ? "Supplier" : "Customer"}
                  </small>
                </div>
                <Amount
                  supplier={a.settings.kind === "SUPPLIER"}
                  value={a.balance.signedPaise}
                />
              </button>
            ))
          )}
          {accounts.hasNextPage && (
            <Button
              variant="ghost"
              busy={accounts.isFetchingNextPage}
              onClick={() => accounts.fetchNextPage()}
            >
              More accounts
            </Button>
          )}
        </aside>
        <div className="ledger">
          {selected ? (
            <Statement
              key={selected}
              path={{ businessId, accountId: selected }}
              manage={manage}
              payments={payments}
              reminders={reminders}
              canExport={!rights.isError && !!rights.data?.exports}
              back={() => open()}
              edit={edit}
            />
          ) : (
            <div className="empty choose">
              <BookOpen size={42} strokeWidth={1.5} />
              <h3>Open an account</h3>
              <p>Choose a name to see the balance and record an entry.</p>
            </div>
          )}
        </div>
      </div>
    </section>
  );
}
