"use client";
import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Button, Field, Loading } from "@/components/ui";
import { api, check, type Models } from "@/lib/api";
import { rupees } from "@/lib/money";
import { Retry } from "../khata/shared";
import {
  usePages,
  useAction,
  match,
  Choose,
  names,
  when,
  type Props,
  type Channel,
} from "./shared";
const outcomes: Record<string, string> = {
  QUEUED: "Queued",
  SIMULATED: "Sandbox · saved locally",
  OPTED_OUT: "Opted out",
  CANCELLED: "Cancelled",
  READY: "Chat prepared",
  OPENED: "Chat opened · delivery unconfirmed",
  SENDING: "Submitting",
  ACCEPTED: "Accepted by provider",
  SENT: "Sent",
  DELIVERED: "Delivered",
  READ: "Read",
  BOUNCED: "Delivery failed",
  UNKNOWN: "Outcome unknown · check provider",
  FAILED: "Failed",
};
function detail(s?: string) {
  return s?.toLowerCase().replaceAll("_", " ");
}
function RecordDetail({
  businessId,
  msg,
}: {
  businessId: string;
  msg: Models["NoticeMessage"];
}) {
  const path = { businessId, messageId: msg.id };
  const events = usePages(businessId, ["events", msg.id, msg.state], (cursor) =>
    check(
      api.GET("/businesses/{businessId}/messages/{messageId}/events", {
        params: { path, query: { cursor } },
      }),
    ),
  );
  const local = useQuery({
    queryKey: ["notices", businessId, "content", msg.id],
    enabled: msg.hasContent,
    gcTime: 0,
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/messages/{messageId}/sandbox", {
          params: { path },
        }),
      ),
  });
  const task = useAction(businessId);
  return (
    <div className="inset stack">
      {events.state ??
        events.rows.map((e) => (
          <p key={e.id}>
            {outcomes[e.state] ?? e.state} · {when(e.createdAt)}
          </p>
        ))}
      {events.more}
      {msg.hasContent &&
        (local.isError ? (
          <Retry error={local.error} onClick={local.refetch} />
        ) : !local.data ? (
          <Loading />
        ) : (
          <>
            <strong>Local copy · no message sent</strong>
            <p className="sampleCopy">{local.data.text}</p>
            <a
              className="btn outlineBtn"
              target="_blank"
              rel="noreferrer"
              href={local.data.statementUrl}
            >
              Open test statement
            </a>
            {local.data.pdf && (
              <a
                className="btn outlineBtn"
                download="statement.pdf"
                href={"data:application/pdf;base64," + local.data.pdf}
              >
                Download attached PDF
              </a>
            )}
            {local.data.qr && (
              <>
                <p>UPI QR can move real money. Do not pay during tests.</p>
                <img
                  width={220}
                  height={220}
                  src={local.data.qr}
                  alt="UPI payment code from local WhatsApp preview"
                />
              </>
            )}
          </>
        ))}
      {msg.state === "FAILED" && msg.attempts < 3 && (
        <Button
          busy={task.busy}
          onClick={() =>
            void task.perform(msg, async (k) => {
              await check(
                api.POST(
                  "/businesses/{businessId}/messages/{messageId}/retry",
                  { params: { path, ...k } },
                ),
              );
              return "Retry queued for eligibility checks.";
            })
          }
        >
          Retry failed message
        </Button>
      )}
      {task.feedback}
    </div>
  );
}
export function Delivery({ businessId, account }: Props) {
  const [open, show] = useState<string>();
  const list = usePages(
    businessId,
    ["log", account?.id],
    (cursor) =>
      check(
        api.GET("/businesses/{businessId}/messages", {
          params: {
            path: { businessId },
            query: { cursor, accountId: account?.id },
          },
        }),
      ),
    true,
  );
  return (
    <>
      <div className="spread">
        <h3>Message log</h3>
        <Button
          variant="outline"
          busy={list.busy}
          onClick={() => list.refresh()}
        >
          Refresh log
        </Button>
      </div>
      {list.state ??
        (!list.rows.length ? (
          <p>
            No reminders yet. Preview recipients before queueing the first
            batch.
          </p>
        ) : (
          list.rows.map((m) => (
            <article className="noticeLine" key={m.id}>
              <div className="spread">
                <strong>
                  {m.name} · {names[m.channel]}
                </strong>
                <span>{outcomes[m.state] ?? m.state}</span>
              </div>
              <p>{detail(m.reason)}</p>
              <small>
                {when(m.createdAt)} · Estimated {rupees(m.estimatedPaise)}
              </small>
              <Button
                variant="ghost"
                aria-expanded={m.id === open}
                onClick={() => show(m.id === open ? undefined : m.id)}
              >
                {m.id === open
                  ? "Hide details"
                  : m.hasContent
                    ? "View local copy"
                    : "View history"}
              </Button>
              {m.id === open && (
                <RecordDetail businessId={businessId} msg={m} />
              )}
            </article>
          ))
        ))}
      {list.more}
    </>
  );
}
function ChannelPanel({
  businessId,
  channel,
}: {
  businessId: string;
  channel: Channel;
}) {
  const path = { businessId, channel },
    task = useAction(businessId);
  const setting = useQuery({
    queryKey: ["notices", businessId, "channel", channel],
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/channels/{channel}", {
          params: { path },
        }),
      ),
  });
  const [rate, price] = useState("");
  if (setting.isError)
    return <Retry error={setting.error} onClick={setting.refetch} />;
  if (!setting.data) return <Loading />;
  const cfg = setting.data;
  const modes: Partial<Record<Models["NoticeChange"]["mode"], string>> = {
    OFF: "Off",
    ...(cfg.sandboxAvailable ? { SANDBOX: "Local sandbox" } : {}),
    ...(cfg.liveAvailable ? { RESEND: "Live · Resend" } : {}),
  };
  return (
    <div className="inset stack">
      <h3>{names[channel]}</h3>
      <p>
        {channel === "EMAIL"
          ? "Sandbox saves local copies. Live email needs an explicitly enabled sender and verified domain."
          : channel === "SMS"
            ? "DLT registration, sender header and approved templates are required for live SMS."
            : "Automated WhatsApp is sandbox only. Use customer permissions to open click-to-chat manually."}
      </p>
      <p>Current method · {modes[cfg.mode] ?? "Unavailable"}</p>
      <div className="row">
        {(Object.keys(modes) as Models["NoticeChange"]["mode"][])
          .filter((m) => m !== cfg.mode)
          .map((mode) => (
            <Button
              key={mode}
              variant="outline"
              busy={task.busy}
              onClick={() =>
                void task.perform([channel, cfg.version, mode], async (k) => {
                  await check(
                    api.PATCH("/businesses/{businessId}/channels/{channel}", {
                      params: { path, ...match(cfg.version, k) },
                      body: { mode },
                    }),
                  );
                  return "Channel updated.";
                })
              }
            >
              Use {modes[mode]}
            </Button>
          ))}
      </div>
      {channel !== "EMAIL" && (
        <>
          <Field
            label="Estimated paise per message"
            inputMode="numeric"
            value={rate}
            placeholder={cfg.ratePaise}
            onChange={(e) => price(e.target.value)}
          />
          <Button
            variant="outline"
            busy={task.busy}
            disabled={!/^(0|[1-9][0-9]{0,5})$/.test(rate)}
            onClick={() =>
              void task.perform([channel, rate], async (k) => {
                await check(
                  api.POST("/businesses/{businessId}/rates", {
                    params: { path: { businessId }, ...k },
                    body: { channel, ratePaise: rate },
                  }),
                );
                price("");
                return "Estimate updated for future previews.";
              })
            }
          >
            Save estimate
          </Button>
        </>
      )}
      {task.feedback}
    </div>
  );
}
export function Channels({ businessId }: Props) {
  const [channel, choose] = useState<Channel>("EMAIL");
  const usage = useQuery({
    queryKey: ["notices", businessId, "spend"],
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/usage", {
          params: { path: { businessId } },
        }),
      ),
    staleTime: 0,
  });
  return (
    <>
      <Choose
        label="Channel settings"
        value={channel}
        options={names}
        choose={choose}
      />
      <ChannelPanel key={channel} businessId={businessId} channel={channel} />
      <h3>Business usage</h3>
      <p>
        Estimates use the rate saved when each request was queued. The local
        sandbox makes no charge.
      </p>
      {usage.isError ? (
        <Retry error={usage.error} onClick={usage.refetch} />
      ) : !usage.data ? (
        <Loading />
      ) : (
        usage.data.items.map((r) => (
          <div key={r.channel} className="noticeLine">
            <strong>{names[r.channel]}</strong>
            <p>
              {r.simulated} simulated · {r.processed} accepted by provider
            </p>
            <p>
              Estimated {rupees(r.estimatedPaise)} · Recorded spend{" "}
              {rupees(r.spentPaise)}
            </p>
          </div>
        ))
      )}
    </>
  );
}
