import { useState, useRef } from "react";
import { useInfiniteQuery } from "@tanstack/react-query";
import { Copy, Link2 } from "lucide-react";
import { api, check, command, explain, type Models } from "@/lib/api";
import { Button, Loading, Alert, useTask } from "@/components/ui";
import { Retry, type Path } from "../khata/shared";
import { period } from "./period";
import { Download } from "./Download";
const route = "/businesses/{businessId}/accounts/{accountId}/share-links";
type Props = {
  path: Path;
  page: Models["EntryPage"];
  mode?: Models["Mode"];
  manage: boolean;
  canExport: boolean;
  supplier: boolean;
};
export function StatementTools({
  path,
  page,
  mode,
  manage,
  canExport,
  supplier,
}: Props) {
  const [show, setShow] = useState(false);
  if (!manage && !canExport) return null;
  return (
    <section className="statementTools">
      <div className="spread">
        {manage && (
          <Button
            variant="ghost"
            aria-expanded={show}
            onClick={() => setShow(!show)}
          >
            <Link2 size={18} />
            Share statement
          </Button>
        )}
        {canExport && (
          <Download
            businessId={path.businessId}
            input={{
              report: "STATEMENT",
              snapshot: page.snapshot,
              filters: {
                accountId: path.accountId,
                mode,
                from: page.from,
                to: page.to,
              },
            }}
          />
        )}
      </div>
      {manage && show && (
        <Shares supplier={supplier} path={path} page={page} filtered={!!mode} />
      )}
    </section>
  );
}

function Shares({
  path,
  page,
  filtered,
  supplier,
}: {
  path: Path;
  page: Models["EntryPage"];
  filtered: boolean;
  supplier: boolean;
}) {
  const [days, duration] = useState(7),
    [pdf, allowPdf] = useState(true),
    [payment, allowPayment] = useState(false),
    [dispute, allowDispute] = useState(true);
  const [created, setCreated] = useState<Models["ShareLink"]>(),
    [notice, say] = useState("");
  const attempt = useRef<{
    key: ReturnType<typeof crypto.randomUUID>;
    body: Models["LinkInput"];
  } | null>(null);
  const task = useTask();
  const links = useInfiniteQuery({
    queryKey: ["khata", path, "links"],
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam, signal }) =>
      check(
        api.GET(route, {
          signal,
          params: { path, query: { cursor: pageParam } },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  function create() {
    say("");
    void task.run(async () => {
      const { snapshot, from, to } = page;
      attempt.current ??= {
        key: crypto.randomUUID(),
        body: {
          from,
          to,
          snapshot,
          allowPdf: pdf,
          allowPayment: payment,
          allowDispute: dispute,
          expiresAt: new Date(Date.now() + days * 86400000).toISOString(),
        },
      };
      const { key, body } = attempt.current;
      const data = await check(
        api.POST(route, { params: { path, ...command(key) }, body }),
      );
      setCreated(data);
      attempt.current = null;
      await links.refetch();
    });
  }
  function revoke(linkId: string) {
    say("");
    void task.run(async () => {
      await check(
        api.POST(
          "/businesses/{businessId}/accounts/{accountId}/share-links/{linkId}/revoke",
          { params: { path: { ...path, linkId }, ...command() } },
        ),
      );
      if (created?.id === linkId) setCreated(undefined);
      say("Link revoked. Access has ended.");
      await links.refetch();
    });
  }
  const all = links.data?.pages.flatMap((p) => p.items) ?? [];
  return (
    <div className="inset stack">
      <h3>Private statement link</h3>
      <div>
        {period(page)}
        <p>
          Anyone with this link can see this statement and its opening balance.
          Later entries and private notes stay hidden.
        </p>
      </div>
      {filtered ? (
        <p>Choose all payment modes before creating a link.</p>
      ) : created?.url ? (
        <div className="stack">
          <label className="field">
            Statement link
            <input
              readOnly
              value={created.url}
              onFocus={(e) => e.target.select()}
            />
          </label>
          <small>Copy this link now. It will be hidden when you leave.</small>
          <div className="row">
            <Button
              onClick={async () => {
                try {
                  await navigator.clipboard.writeText(created.url!);
                  say("Link copied.");
                } catch {
                  say("Select the link and copy it manually.");
                }
              }}
            >
              <Copy size={16} />
              Copy link
            </Button>
            <Button
              variant="ghost"
              onClick={() => {
                setCreated(undefined);
                say("");
              }}
            >
              Hide link
            </Button>
          </div>
        </div>
      ) : (
        <fieldset
          disabled={task.busy}
          onChange={() => (attempt.current = null)}
        >
          <label className="field">
            Link lifetime
            <select
              value={days}
              onChange={(e) => duration(Number(e.target.value))}
            >
              <option value="1">1 day</option>
              <option value="7">7 days</option>
              <option value="14">14 days</option>
            </select>
          </label>
          <label className="permission">
            <input
              type="checkbox"
              checked={pdf}
              onChange={(e) => allowPdf(e.target.checked)}
            />{" "}
            Allow PDF download
          </label>
          <label className="permission">
            <input
              type="checkbox"
              checked={dispute}
              onChange={(e) => allowDispute(e.target.checked)}
            />{" "}
            Allow entry disputes
          </label>
          {!supplier && BigInt(page.summary.closingPaise) > 0n && (
            <label className="permission">
              <input
                type="checkbox"
                checked={payment}
                onChange={(e) => allowPayment(e.target.checked)}
              />{" "}
              Allow payment requests
            </label>
          )}
          <Button busy={task.busy} onClick={create}>
            Create link
          </Button>
        </fieldset>
      )}
      {notice && <p role="status">{notice}</p>}
      {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
      <div>
        <h3>Issued links</h3>
        {links.isError ? (
          <Retry error={links.error} onClick={links.refetch} />
        ) : links.isPending ? (
          <Loading />
        ) : !all.length ? (
          <p>There are no links for this account yet.</p>
        ) : (
          all.map((link) => (
            <div className="line" key={link.id}>
              <div>
                {period(link)}
                <small>
                  {link.state === "REVOKED"
                    ? "Revoked"
                    : link.state === "ACTIVE"
                      ? "Expires"
                      : "Expired"}
                  {link.state !== "REVOKED" &&
                    " " +
                      new Date(link.expiresAt).toLocaleString("en-IN", {
                        timeZone: "Asia/Kolkata",
                        dateStyle: "medium",
                        timeStyle: "short",
                      }) +
                      " IST"}
                </small>
                <small>
                  {link.allowPdf ? "PDF allowed" : "View only"} ·{" "}
                  {link.allowDispute ? "Disputes allowed" : "Disputes off"}
                  {link.allowPayment && " · Payments enabled"}
                </small>
              </div>
              {link.state === "ACTIVE" && (
                <Button
                  variant="danger"
                  disabled={task.busy}
                  onClick={() => revoke(link.id)}
                >
                  Revoke
                </Button>
              )}
            </div>
          ))
        )}
        {links.hasNextPage && (
          <Button
            variant="ghost"
            busy={links.isFetchingNextPage}
            onClick={() => links.fetchNextPage()}
          >
            More links
          </Button>
        )}
      </div>
    </div>
  );
}
