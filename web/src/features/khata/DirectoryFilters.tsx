import { useState } from "react";
import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import { api, check, command, explain, type Models } from "@/lib/api";
import { Button, Alert, Field, Loading, useTask } from "@/components/ui";
import { paise } from "@/lib/money";
import { Retry, useCommand } from "./shared";

type Filters = Models["Filters"];
function decimal(value?: string) {
  if (!value) return "";
  const n = BigInt(value);
  return (n / 100n).toString() + "." + (n % 100n).toString().padStart(2, "0");
}
export function DirectoryFilters({
  businessId,
  filters,
  apply,
  reset,
}: {
  businessId: string;
  filters: Filters;
  apply: (values: Filters) => void;
  reset: () => void;
}) {
  const path = { businessId },
    task = useTask(),
    key = useCommand(),
    cache = useQueryClient();
  const [error, setError] = useState(""),
    [success, setSuccess] = useState("");
  const views = useInfiniteQuery({
    queryKey: ["views", businessId],
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam }) =>
      check(
        api.GET("/businesses/{businessId}/saved-views", {
          params: { path, query: { cursor: pageParam } },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  function useView(next: Filters) {
    apply({
      kind: undefined,
      sort: undefined,
      status: undefined,
      activityFrom: undefined,
      activityTo: undefined,
      archived: undefined,
      minPaise: undefined,
      maxPaise: undefined,
      tag: undefined,
      ...next,
    });
  }
  return (
    <details className="advanced">
      <summary>
        {filters.archived
          ? "Viewing archived accounts"
          : "More filters and saved views"}
      </summary>
      <div className="stack">
        {views.isError ? (
          <Retry error={views.error} onClick={views.refetch} />
        ) : views.isPending ? (
          <Loading />
        ) : (
          <div className="row">
            {views.data.pages
              .flatMap((v) => v.items)
              .map((view) => (
                <Button
                  key={view.id}
                  variant="outline"
                  onClick={() => useView(view.filters)}
                >
                  {view.name}
                </Button>
              ))}
            {views.hasNextPage && (
              <Button variant="ghost" onClick={() => views.fetchNextPage()}>
                More views
              </Button>
            )}
          </div>
        )}
        <form
          className="stack"
          key={JSON.stringify(filters)}
          onSubmit={(e) => {
            e.preventDefault();
            const payload = new FormData(e.currentTarget);
            const get = (key: string) => String(payload.get(key) ?? "").trim();
            const minPaise = paise(get("minimum")),
              maxPaise = paise(get("maximum")),
              name = get("view"),
              activityFrom = get("from") || undefined,
              activityTo = get("to") || undefined;
            task.clear();
            setError("");
            setSuccess("");
            if (
              (get("minimum") && !minPaise) ||
              (get("maximum") && !maxPaise) ||
              (minPaise && maxPaise && BigInt(minPaise) > BigInt(maxPaise))
            )
              return setError("Check the minimum and maximum balances.");
            if (activityFrom && activityTo && activityFrom > activityTo)
              return setError("The end date must follow the start date.");
            const next = {
              ...filters,
              tag: get("tag") || undefined,
              minPaise,
              maxPaise,
              activityFrom,
              activityTo,
              archived: payload.has("archived") || undefined,
            };
            if (name)
              task.run(async () => {
                const body = { name, filters: next };
                await check(
                  api.POST("/businesses/{businessId}/saved-views", {
                    params: { path, ...command(key(body)) },
                    body,
                  }),
                );
                await cache.invalidateQueries({
                  queryKey: ["views", businessId],
                });
                setSuccess("View saved.");
                apply(next);
              });
            else apply(next);
          }}
        >
          <label className="row">
            <input
              name="archived"
              type="checkbox"
              defaultChecked={filters.archived}
            />
            Show archived accounts only
          </label>
          <Field
            name="tag"
            label="Tag"
            maxLength={40}
            defaultValue={filters.tag}
          />
          <div className="pair">
            <Field
              name="minimum"
              label="Min balance ₹"
              inputMode="decimal"
              defaultValue={decimal(filters.minPaise)}
            />
            <Field
              name="maximum"
              label="Max balance ₹"
              inputMode="decimal"
              defaultValue={decimal(filters.maxPaise)}
            />
          </div>
          <Field
            name="from"
            type="date"
            label="Active from"
            defaultValue={filters.activityFrom}
          />
          <Field
            name="to"
            type="date"
            label="Active through"
            defaultValue={filters.activityTo}
          />
          <Field
            name="view"
            label="Save as a view (optional)"
            maxLength={60}
            hint="Search text stays out of saved views."
          />
          {error && <Alert>{error}</Alert>}
          {task.problem != null && <Alert>{explain(task.problem)}</Alert>}
          {success && <p role="status">{success}</p>}
          <div className="row">
            <Button type="submit" busy={task.busy}>
              Apply filters
            </Button>
            <Button variant="ghost" onClick={reset}>
              Clear filters
            </Button>
          </div>
        </form>
      </div>
    </details>
  );
}
