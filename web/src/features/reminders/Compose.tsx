"use client";
import { useState } from "react";
import { Button, Field } from "@/components/ui";
import { api, check, type Models } from "@/lib/api";
import { paise, rupees } from "@/lib/money";
import {
  usePages,
  useAction,
  match,
  Choose,
  Tick,
  channels,
  names,
  when,
  type Props,
  type Channel,
} from "./shared";
const occasions = {
  BEFORE: "Before due date",
  DUE: "On the due date",
  LATE_3: "3 days overdue",
  LATE_7: "7 days overdue",
  LATE_15: "15 days overdue",
  WEEKLY: "Weekly · Monday",
  MONTHLY: "Monthly · first day",
};
type Trigger = keyof typeof occasions;
type Plan = Models["NoticePlan"];
export function Compose({
  businessId,
  account,
  rule = false,
  log,
}: {
  businessId: string;
  account?: Props["account"];
  rule?: boolean;
  log: () => void;
}) {
  const [order, setOrder] = useState<Channel[]>(["EMAIL"]),
    [minimum, setMinimum] = useState("0"),
    [tag, filter] = useState(""),
    [pdf, attach] = useState(false),
    [trigger, schedule] = useState<Trigger>("DUE"),
    [before, days] = useState("1"),
    [title, rename] = useState(""),
    [preview, show] = useState<Models["NoticePreview"]>(),
    [done, complete] = useState(false);
  const task = useAction(businessId),
    path = { businessId };
  const raw = paise(minimum);
  const plan: Plan = {
    accountId: account?.id,
    channels: order,
    tag: tag.trim() || undefined,
    minimumPaise: raw ?? "",
    attachPdf: pdf && order.includes("EMAIL"),
  };
  function review() {
    if (rule) {
      const body = {
        plan,
        trigger,
        beforeDays: trigger === "BEFORE" ? Number(before) : 1,
        name: title.trim(),
        enabled: false,
      };
      void task.perform(["rule", body], async (k) => {
        await check(
          api.POST("/businesses/{businessId}/reminder-rules", {
            params: { path, ...k },
            body,
          }),
        );
        rename("");
        return "Rule saved. Turn it on in the list below.";
      });
    } else
      void task.perform(["preview", plan], async (k) => {
        const result = await check(
          api.POST("/businesses/{businessId}/reminders/previews", {
            params: { path, ...k },
            body: plan,
          }),
        );
        show(result);
        complete(false);
        return "";
      });
  }
  function run() {
    if (!preview) return;
    const body = { previewId: preview.id };
    void task.perform(body, async (k) => {
      const result = await check(
        api.POST("/businesses/{businessId}/reminders/runs", {
          params: { path, ...k },
          body,
        }),
      );
      complete(true);
      show(undefined);
      return (
        result.queued +
        " queued · " +
        result.skipped +
        " skipped after rechecking. See the message log for the outcome."
      );
    });
  }
  return (
    <div className="stack">
      <h3>
        {rule ? "New rule" : account ? "Send a reminder" : "Bulk reminders"}
      </h3>
      <p>
        {account ? account.displayName : "Customers with a balance due"} · Only
        customers who agreed to a selected channel qualify.
      </p>
      <fieldset
        disabled={task.busy}
        className="stack"
        onChange={() => {
          show(undefined);
          complete(false);
        }}
      >
        {rule && (
          <>
            <Field
              label="Rule name"
              value={title}
              maxLength={60}
              onChange={(e) => rename(e.target.value)}
            />
            <Choose
              label="Schedule"
              options={occasions}
              value={trigger}
              choose={schedule}
            />
            {trigger === "BEFORE" && (
              <Field
                type="number"
                min="1"
                max="30"
                label="Days before due date"
                value={before}
                onChange={(e) => days(e.target.value)}
              />
            )}
          </>
        )}
        <div className="noticeGrid">
          <Field
            label="Minimum due in rupees"
            inputMode="decimal"
            value={minimum}
            onChange={(e) => setMinimum(e.target.value)}
          />
          {!account && (
            <Field
              label="Customer tag (optional)"
              value={tag}
              maxLength={40}
              onChange={(e) => filter(e.target.value)}
            />
          )}
        </div>
        <p>
          <strong>Channel order</strong>
        </p>
        <p>
          Choose channels in order. The first available channel with permission
          is used.
        </p>
        <div className="row">
          {channels.map((c) => (
            <Button
              key={c}
              variant={order.includes(c) ? "primary" : "outline"}
              aria-pressed={order.includes(c)}
              onClick={() => {
                show(undefined);
                setOrder(
                  order.includes(c)
                    ? order.filter((v) => v !== c)
                    : [...order, c],
                );
              }}
            >
              {order.includes(c) ? order.indexOf(c) + 1 + " · " : ""}
              {names[c]}
            </Button>
          ))}
        </div>
        {order.includes("EMAIL") && (
          <Tick value={pdf} change={attach}>
            Attach PDF statement to email
          </Tick>
        )}
        <Button
          busy={task.busy}
          disabled={
            !raw ||
            !order.length ||
            (rule &&
              (!title.trim() ||
                (trigger === "BEFORE" &&
                  (!Number.isInteger(+before) || +before < 1 || +before > 30))))
          }
          onClick={review}
        >
          {rule ? "Save paused rule" : "Preview recipients"}
        </Button>
      </fieldset>
      {task.feedback}
      {done && (
        <Button variant="outline" onClick={log}>
          View message log
        </Button>
      )}
      {preview && (
        <section className="inset stack" aria-live="polite">
          <div className="spread">
            <h3>
              {preview.eligible} eligible · {preview.excluded} excluded
            </h3>
            <strong>Estimated {rupees(preview.estimatedPaise)}</strong>
          </div>
          {preview.groups.map((g) => (
            <div key={g.channel} className="spread">
              <span>
                {names[g.channel]} · {g.count} ·{" "}
                {g.mode === "SANDBOX" ? "Local test only" : "Live email"}
              </span>
              <strong>{rupees(g.estimatedPaise)}</strong>
            </div>
          ))}
          {preview.eligible > 0 ? (
            <>
              <p className="sampleCopy">{preview.sample}</p>
              <small>
                Scheduled for {when(preview.scheduledAt)}. Preview expires{" "}
                {when(preview.expiresAt)}.
              </small>
              <Button busy={task.busy} onClick={run}>
                {preview.groups.some((g) => g.mode === "RESEND")
                  ? "Confirm and queue live batch"
                  : "Queue sandbox reminders"}
              </Button>
            </>
          ) : (
            <p>
              Check the balance, contact details, permission, channel order and
              daily cap.
            </p>
          )}
        </section>
      )}
    </div>
  );
}
export function Rules(props: Props) {
  const { businessId, account } = props;
  const list = usePages(businessId, "rules", (cursor) =>
    check(
      api.GET("/businesses/{businessId}/reminder-rules", {
        params: { path: { businessId }, query: { cursor } },
      }),
    ),
  );
  const task = useAction(businessId);
  const rows = list.rows.filter(
    (v) => !account || v.config.plan.accountId === account.id,
  );
  return (
    <>
      <Compose {...props} rule log={() => {}} />
      <h3>Saved rules</h3>
      <p>
        Checks run every 15 minutes during sending hours. Due dates use the
        oldest unpaid bill. A paused business overrides individual rules.
      </p>
      {task.feedback}
      {list.state ??
        (!rows.length ? (
          <p>No matching rules on this page.</p>
        ) : (
          rows.map((r) => (
            <article className="noticeLine" key={r.id}>
              <div className="spread">
                <strong>{r.config.name}</strong>
                <Button
                  variant="outline"
                  disabled={task.busy}
                  onClick={() =>
                    void task.perform(r, async (k) => {
                      await check(
                        api.PATCH(
                          "/businesses/{businessId}/reminder-rules/{ruleId}",
                          {
                            params: {
                              path: { businessId, ruleId: r.id },
                              ...match(r.version, k),
                            },
                            body: { ...r.config, enabled: !r.config.enabled },
                          },
                        ),
                      );
                      return r.config.enabled
                        ? "Rule paused."
                        : "Rule enabled. Check the business automation switch.";
                    })
                  }
                >
                  {r.config.enabled ? "Pause rule" : "Enable rule"}
                </Button>
              </div>
              <p>
                {occasions[r.config.trigger]}{" "}
                {r.config.trigger === "BEFORE"
                  ? "· " + r.config.beforeDays + " days"
                  : ""}{" "}
                · {r.config.plan.channels.map((c) => names[c]).join(" → ")}
              </p>
              <small>
                Minimum {rupees(r.config.plan.minimumPaise)} ·{" "}
                {r.config.plan.accountId
                  ? "One customer"
                  : r.config.plan.tag || "All customers"}
              </small>
            </article>
          ))
        ))}
      {list.more}
    </>
  );
}
