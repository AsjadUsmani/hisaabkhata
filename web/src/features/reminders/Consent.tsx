"use client";
import { useState } from "react";
import { Button, Field, Alert, useTask } from "@/components/ui";
import { api, check, command, explain } from "@/lib/api";
import { useCommand } from "../khata/shared";
import {
  names,
  useAction,
  usePages,
  Choose,
  languages,
  when,
  type Channel,
} from "./shared";
export function Consent({
  businessId,
  accountId,
  inWindow,
}: {
  businessId: string;
  accountId: string;
  inWindow: boolean;
}) {
  const path = { businessId, accountId },
    action = useAction(businessId),
    chat = useAction(businessId);
  const history = usePages(businessId, ["consent", accountId], (cursor) =>
    check(
      api.GET("/businesses/{businessId}/accounts/{accountId}/consents", {
        params: { path, query: { cursor } },
      }),
    ),
  );
  const [channel, choose] = useState<Channel>("EMAIL"),
    [language, translate] = useState<keyof typeof languages>("en"),
    [evidence, record] = useState("");
  function decide(granted: boolean) {
    const body = { channel, language, granted, evidence: evidence.trim() };
    void action.perform(body, async (k) => {
      await check(
        api.POST("/businesses/{businessId}/accounts/{accountId}/consents", {
          params: { path, ...k },
          body,
        }),
      );
      record("");
      return granted
        ? "Permission recorded."
        : "Reminders stopped. Pending messages cancelled.";
    });
  }
  const [blocked, block] = useState(false);
  function openChat() {
    const popup = window.open("about:blank", "_blank");
    if (!popup) {
      block(true);
      return;
    }
    popup.opener = null;
    block(false);
    void chat.perform(["chat", accountId], async (k) => {
      let data;
      try {
        data = await check(
          api.POST(
            "/businesses/{businessId}/accounts/{accountId}/click-to-chat",
            { params: { path, ...k } },
          ),
        );
      } catch (e) {
        popup.close();
        throw e;
      }
      if (popup.closed)
        return "The window was closed. No opening was recorded.";
      popup.location.replace(data.url);
      await check(
        api.POST("/businesses/{businessId}/messages/{messageId}/opened", {
          params: { path: { businessId, messageId: data.id }, ...command() },
        }),
      );
      return "Chat opened. Review the message and press Send in WhatsApp. Delivery is unconfirmed.";
    });
  }
  return (
    <section className="stack">
      <h3>Customer permission</h3>
      <p>
        Record the customer’s choice for each destination. A saved phone number
        alone gives no permission.
      </p>
      <div className="noticeGrid">
        <Choose
          label="Contact channel"
          value={channel}
          options={names}
          choose={choose}
        />
        <Choose
          label="Message language"
          value={language}
          options={languages}
          choose={translate}
        />
      </div>
      <Field
        label="How and when did they agree or opt out?"
        value={evidence}
        maxLength={240}
        onChange={(e) => record(e.target.value)}
      />
      <div className="row">
        <Button
          busy={action.busy}
          disabled={!evidence.trim()}
          onClick={() => decide(true)}
        >
          Record permission
        </Button>
        <Button
          variant="outline"
          disabled={action.busy || !evidence.trim()}
          onClick={() => decide(false)}
        >
          Record opt-out
        </Button>
      </div>
      {action.feedback}
      <h3>Permission history</h3>
      {history.state ??
        (!history.rows.length ? (
          <p>No decisions saved yet. Reminders are off by default.</p>
        ) : (
          history.rows.map((d) => (
            <article key={d.id} className="noticeLine">
              <strong>
                {names[d.channel]} · {d.granted ? "Agreed" : "Opted out"}
                {d.current ? " · Current" : ""}
              </strong>
              <p>{d.evidence}</p>
              <small>
                {d.language.toUpperCase()} · {when(d.createdAt)}
              </small>
            </article>
          ))
        ))}
      {history.more}
      <div className="inset stack">
        <h3>WhatsApp click-to-chat</h3>
        <p>
          Opens a prefilled message with a private statement link. The customer
          must agree first. You press Send. Opening a chat counts towards the
          daily cap.
        </p>
        {inWindow ? (
          <Button variant="outline" busy={chat.busy} onClick={openChat}>
            Open WhatsApp chat
          </Button>
        ) : (
          <p>Available from 9 am to 8 pm IST.</p>
        )}
        {blocked && (
          <Alert>Allow pop-ups to open WhatsApp, then try again.</Alert>
        )}
        {chat.feedback}
      </div>
    </section>
  );
}
export function StopReminders({ linkId }: { linkId: string }) {
  const task = useTask(),
    key = useCommand(),
    [done, set] = useState(false);
  return done ? (
    <p role="status">Reminders stopped for this account.</p>
  ) : (
    <details className="inset">
      <summary>Stop reminders</summary>
      <p>
        This stops email, SMS and WhatsApp reminders for this account. Your
        statement stays available.
      </p>
      <Button
        variant="outline"
        busy={task.busy}
        onClick={() =>
          void task.run(async () => {
            await check(
              api.POST("/public/opt-outs", {
                params: {
                  header: {
                    "X-Statement": linkId,
                    ...command(key(linkId)).header,
                  },
                },
              }),
            );
            set(true);
          })
        }
      >
        Stop all reminders
      </Button>
      {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
    </details>
  );
}
