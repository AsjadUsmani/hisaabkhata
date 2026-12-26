import { useState } from "react";
import { useInfiniteQuery } from "@tanstack/react-query";
import { ArrowLeft, RefreshCw } from "lucide-react";
import { api, check, command, explain, type Models } from "@/lib/api";
import { Button, Loading, Alert, useTask } from "@/components/ui";
import { rupees } from "@/lib/money";
import { Retry, useCommand } from "../khata/shared";
import { readable } from "./period";
const states = {
  OPEN: "Open",
  UNDER_REVIEW: "Under review",
  RESOLVED: "Resolved",
  DECLINED: "Declined",
};
type Props = {
  businessId: string;
  close: () => void;
  open: (id: string) => void;
};
export function Disputes({ businessId, close, open }: Props) {
  const data = useInfiniteQuery({
    queryKey: ["khata", businessId, "disputes"],
    initialPageParam: undefined as string | undefined,
    staleTime: 0,
    queryFn: ({ pageParam, signal }) =>
      check(
        api.GET("/businesses/{businessId}/disputes", {
          signal,
          params: { path: { businessId }, query: { cursor: pageParam } },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  const rows = data.data?.pages.flatMap((p) => p.items) ?? [];
  return (
    <section className="book stack reportPage">
      <div className="spread">
        <Button variant="ghost" onClick={close}>
          <ArrowLeft size={18} />
          Khata
        </Button>
        <h2>Disputes</h2>
      </div>
      <div className="sheet">
        <div className="spread">
          <h3>Statement queries</h3>
          <Button
            variant="ghost"
            busy={data.isFetching}
            onClick={() => data.refetch()}
          >
            <RefreshCw size={16} />
            Refresh
          </Button>
        </div>
        <p>
          Review an entry with the customer. Record any correction separately in
          the ledger.
        </p>
        {data.isError ? (
          <Retry error={data.error} onClick={data.refetch} />
        ) : data.isPending ? (
          <Loading />
        ) : !rows.length ? (
          <div className="empty">
            No disputes have been raised on shared statements.
          </div>
        ) : (
          rows.map((item) => (
            <Review
              key={item.id + item.state}
              item={item}
              businessId={businessId}
              refresh={data.refetch}
              open={open}
            />
          ))
        )}
        {data.hasNextPage && (
          <Button
            variant="ghost"
            busy={data.isFetchingNextPage}
            onClick={() => data.fetchNextPage()}
          >
            More disputes
          </Button>
        )}
      </div>
    </section>
  );
}
function Review({
  item,
  businessId,
  refresh,
  open,
}: {
  item: Models["Dispute"];
  businessId: string;
  refresh: () => void;
  open: Props["open"];
}) {
  const [decision, choose] = useState<Models["Resolution"]["decision"]>(
      item.state === "OPEN" ? "UNDER_REVIEW" : "RESOLVED",
    ),
    [reason, write] = useState("");
  const task = useTask(),
    key = useCommand();
  function save() {
    const body = { decision, reason: reason.trim() };
    void task.run(async () => {
      await check(
        api.POST("/businesses/{businessId}/disputes/{disputeId}/decisions", {
          params: {
            path: { businessId, disputeId: item.id },
            ...command(key(body)),
          },
          body,
        }),
      );
      refresh();
    });
  }
  return (
    <article className="review">
      <div className="spread">
        <strong>{item.name}</strong>
        <span role="status">{states[item.state]}</span>
      </div>
      <small>
        {item.entryDate && readable(item.entryDate)} ·{" "}
        {item.deltaPaise && rupees(item.deltaPaise)} · Entry{" "}
        {item.entryId.slice(0, 8)}
      </small>
      <blockquote>{item.reason}</blockquote>
      {item.decision && <p>Review note · {item.decision}</p>}
      {item.accountId && (
        <Button variant="ghost" onClick={() => open(item.accountId!)}>
          Open ledger
        </Button>
      )}
      {(item.state === "OPEN" || item.state === "UNDER_REVIEW") && (
        <details>
          <summary>Review dispute</summary>
          <form
            className="stack"
            onSubmit={(e) => {
              e.preventDefault();
              save();
            }}
          >
            <label className="field">
              Decision
              <select
                value={decision}
                onChange={(e) => choose(e.target.value as typeof decision)}
              >
                {item.state === "OPEN" && (
                  <option value="UNDER_REVIEW">Under review</option>
                )}
                <option value="RESOLVED">Resolved</option>
                <option value="DECLINED">Declined</option>
              </select>
            </label>
            <label className="field">
              Review note
              <textarea
                maxLength={1000}
                required
                value={reason}
                onChange={(e) => write(e.target.value)}
              />
            </label>
            <Button type="submit" busy={task.busy} disabled={!reason.trim()}>
              Save decision
            </Button>
            {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
          </form>
        </details>
      )}
    </article>
  );
}
