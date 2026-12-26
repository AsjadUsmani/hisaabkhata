"use client";
import { useState } from "react";
import { api, check } from "@/lib/api";
import { Button } from "@/components/ui";
import {
  Choose,
  languages,
  names,
  useAction,
  usePages,
  type Props,
  type Channel,
} from "./shared";
const initial = {
  en: "Hello {name}, your balance with {business} is {amount}. View your statement or pay here {link}",
  hi: "नमस्ते {name}, {business} में आपका बकाया {amount} है। खाता देखें या भुगतान करें {link}",
  mr: "नमस्कार {name}, {business} येथे तुमची बाकी {amount} आहे. खाते पाहा किंवा पैसे भरा {link}",
};
export function Templates({ businessId, owner, account }: Props) {
  const path = { businessId },
    task = useAction(businessId);
  const list = usePages(businessId, "templates", (cursor) =>
    check(
      api.GET("/businesses/{businessId}/templates", {
        params: { path, query: { cursor } },
      }),
    ),
  );
  const [channel, choose] = useState<Channel>("EMAIL"),
    [language, translate] = useState<keyof typeof initial>("en"),
    [body, write] = useState<string>();
  const revisions = list.rows.filter(
      (v) => v.channel === channel && v.language === language,
    ),
    latest = revisions[0];
  const text = body ?? latest?.body ?? initial[language];
  const valid = ["{name}", "{business}", "{amount}", "{link}"].every(
    (k) => text.split(k).length === 2,
  );
  const raw = { channel, language, body: text };
  return (
    <>
      <h3>Message templates</h3>
      <p>
        Use each variable once. A short opt-out instruction is added
        automatically. SMS and WhatsApp edits require a new review before use.
      </p>
      <div className="noticeGrid">
        <Choose
          label="Template channel"
          options={names}
          value={channel}
          choose={(v) => {
            choose(v);
            write(undefined);
          }}
        />
        <Choose
          label="Template language"
          options={languages}
          value={language}
          choose={(v) => {
            translate(v);
            write(undefined);
          }}
        />
      </div>
      {list.state ?? (
        <>
          <label className="field">
            Template text
            <textarea
              rows={5}
              maxLength={480}
              value={text}
              onChange={(e) => write(e.target.value)}
            />
          </label>
          <small>{"{name} · {business} · {amount} · {link}"}</small>
          <p className="sampleCopy">
            {text
              .replace("{name}", account?.displayName ?? "[customer]")
              .replace("{business}", "[business]")
              .replace("{amount}", "[amount due]")
              .replace("{link}", "[private statement link]")}
          </p>
          <Button
            busy={task.busy}
            disabled={!valid || !text.trim() || text === latest?.body}
            onClick={() =>
              void task.perform([latest?.id, raw], async (k) => {
                if (latest)
                  await check(
                    api.POST(
                      "/businesses/{businessId}/templates/{templateId}/revisions",
                      {
                        params: {
                          path: { businessId, templateId: latest.id },
                          ...k,
                        },
                        body: raw,
                      },
                    ),
                  );
                else
                  await check(
                    api.POST("/businesses/{businessId}/templates", {
                      params: { path, ...k },
                      body: raw,
                    }),
                  );
                write(undefined);
                return channel === "EMAIL"
                  ? "Email template saved."
                  : "Revision saved. This channel is paused for this language until review.";
              })
            }
          >
            Save revision
          </Button>
          {task.feedback}
          {owner && latest?.status === "REQUIRES_APPROVAL" && (
            <Button
              variant="outline"
              busy={task.busy}
              onClick={() =>
                void task.perform(latest.id, async (k) => {
                  await check(
                    api.POST(
                      "/businesses/{businessId}/templates/{templateId}/submissions",
                      {
                        params: {
                          path: { businessId, templateId: latest.id },
                          ...k,
                        },
                      },
                    ),
                  );
                  return "Enabled for local tests only. No external approval was requested.";
                })
              }
            >
              Use in sandbox only
            </Button>
          )}
          <h3>Revision history</h3>
          {!latest && <p>Using the built-in reminder text.</p>}
          {revisions.map((t) => (
            <div key={t.id} className="noticeLine">
              <strong>
                Version {t.revision} ·{" "}
                {t.status.replaceAll("_", " ").toLowerCase()}
              </strong>
              <p>{t.body}</p>
            </div>
          ))}
          {list.more}
        </>
      )}
    </>
  );
}
