"use client";
import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { api, check, type Models } from "@/lib/api";
import { Button, Loading, Alert } from "@/components/ui";
import { Retry } from "../khata/shared";
import { usePages, useAction, match, Tick, when, type Props } from "./shared";
type Pref = Models["NoticePreferences"];
type EventName = Pref["email"][number];
const labels: Record<EventName, string> = {
  PAYMENT: "Payment received",
  PAYMENT_FAILED: "Payment failed",
  DUE: "Due today",
  OVERDUE: "Newly overdue",
  LIMIT: "Credit limit crossed",
  DISPUTE: "Dispute raised",
  MESSAGE_FAILED: "Message failure",
  SUMMARY: "Daily summary",
};
function Settings({
  businessId,
  view,
}: {
  businessId: string;
  view: Models["NoticePrefView"];
}) {
  const [prefs, set] = useState(view.settings),
    [issue, fail] = useState("");
  const task = useAction(businessId),
    device = useAction(businessId),
    path = { businessId };
  function toggle(k: keyof Pref, item: EventName, enabled: boolean) {
    set({
      ...prefs,
      [k]: enabled ? [...prefs[k], item] : prefs[k].filter((x) => x !== item),
    });
  }
  const supported =
    typeof window !== "undefined" &&
    "serviceWorker" in navigator &&
    "PushManager" in window &&
    "Notification" in window;
  async function push(enabled: boolean) {
    fail("");
    try {
      if (!view.pushKey || !supported) return;
      if (enabled && (await Notification.requestPermission()) !== "granted") {
        fail(
          "Allow notifications in browser settings to register this device.",
        );
        return;
      }
      await navigator.serviceWorker.register("/push.js");
      const manager = (await navigator.serviceWorker.ready).pushManager;
      let sub = await manager.getSubscription();
      if (!sub && enabled)
        sub = await manager.subscribe({
          userVisibleOnly: true,
          applicationServerKey: view.pushKey,
        });
      if (!sub) {
        fail("This device has no push subscription.");
        return;
      }
      const body = { endpoint: sub.endpoint, enabled };
      await device.perform(body, async (k) => {
        await check(
          api.POST("/businesses/{businessId}/push-subscriptions", {
            params: { path, ...k },
            body,
          }),
        );
        return enabled
          ? "Device registered. Choose which alerts to receive below."
          : "Device removed from this business.";
      });
    } catch {
      fail(
        "Could not register browser push. Check site permissions and connectivity.",
      );
    }
  }
  return (
    <details className="inset">
      <summary>Choose owner alerts</summary>
      <div className="stack">
        <p>
          Switch off an event to mute it everywhere. External alerts follow the
          same sending hours as reminders.
        </p>
        {view.pushKey && supported ? (
          <div className="row">
            <Button
              variant="outline"
              busy={device.busy}
              onClick={() => push(true)}
            >
              Enable push here
            </Button>
            <Button
              variant="ghost"
              busy={device.busy}
              onClick={() => push(false)}
            >
              Remove device
            </Button>
          </div>
        ) : (
          <small>
            Push requires a supported browser and configured server keys.
          </small>
        )}
        {issue && <Alert>{issue}</Alert>}
        {device.feedback}
        {(Object.keys(labels) as EventName[]).map((k) => {
          const active = !prefs.muted.includes(k);
          return (
            <section className="noticeLine" key={k}>
              <Tick value={active} change={(v) => toggle("muted", k, !v)}>
                <strong>{labels[k]}</strong>
              </Tick>
              {active && (
                <div className="row">
                  {view.emailAvailable && (
                    <Tick
                      value={prefs.email.includes(k)}
                      change={(v) => toggle("email", k, v)}
                    >
                      Email
                    </Tick>
                  )}
                  {view.whatsappAvailable && (
                    <Tick
                      value={prefs.whatsapp.includes(k)}
                      change={(v) => toggle("whatsapp", k, v)}
                    >
                      WhatsApp preview
                    </Tick>
                  )}
                  {view.pushKey && supported && (
                    <Tick
                      value={prefs.push.includes(k)}
                      change={(v) => toggle("push", k, v)}
                    >
                      Push
                    </Tick>
                  )}
                </div>
              )}
            </section>
          );
        })}
        <Button
          busy={task.busy}
          onClick={() =>
            void task.perform([prefs, view.version], async (k) => {
              await check(
                api.PATCH("/businesses/{businessId}/notification-settings", {
                  params: { path, ...match(view.version, k) },
                  body: prefs,
                }),
              );
              return "Alert settings saved.";
            })
          }
        >
          Save alert settings
        </Button>
        {task.feedback}
      </div>
    </details>
  );
}
export function Alerts({ businessId }: Props) {
  const path = { businessId },
    task = useAction(businessId);
  const list = usePages(
    businessId,
    "alerts",
    (cursor) =>
      check(
        api.GET("/businesses/{businessId}/notifications", {
          params: { path, query: { cursor } },
        }),
      ),
    true,
  );
  const view = useQuery({
    queryKey: ["notices", businessId, "prefs"],
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/notification-settings", {
          params: { path },
        }),
      ),
  });
  return (
    <>
      {view.isError ? (
        <Retry error={view.error} onClick={view.refetch} />
      ) : !view.data ? (
        <Loading />
      ) : (
        <Settings businessId={businessId} view={view.data} />
      )}
      <h3>Owner inbox</h3>
      {task.feedback}
      {list.state ??
        (!list.rows.length ? (
          <p>
            No alerts yet. Payments, due dates and disputes will appear here.
          </p>
        ) : (
          list.rows.map((n) => (
            <article key={n.id} className="noticeLine">
              <div className="spread">
                <strong>{labels[n.kind]}</strong>
                <small>{n.seen ? "Read" : "New"}</small>
              </div>
              <p>{n.detail}</p>
              <small>{when(n.createdAt)}</small>
              {n.external && <p>{n.external}</p>}
              {!n.seen && (
                <Button
                  variant="ghost"
                  busy={task.busy}
                  onClick={() =>
                    void task.perform(n.id, async (k) => {
                      await check(
                        api.POST(
                          "/businesses/{businessId}/notifications/{notificationId}/read",
                          {
                            params: {
                              path: { businessId, notificationId: n.id },
                              ...k,
                            },
                          },
                        ),
                      );
                      return "Marked as read.";
                    })
                  }
                >
                  Mark read
                </Button>
              )}
            </article>
          ))
        ))}
      {list.more}
    </>
  );
}
