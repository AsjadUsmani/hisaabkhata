"use client";
import { useState } from "react";
import { ArrowLeft, Bell } from "lucide-react";
import { api, check, type Models } from "@/lib/api";
import { Button, Loading } from "@/components/ui";
import { Retry } from "../khata/shared";
import { Consent } from "./Consent";
import { Rules, Compose } from "./Compose";
import { Templates } from "./Templates";
import { Delivery, Channels } from "./Delivery";
import { Alerts } from "./Alerts";
import { usePolicy, useAction, match, when, type Props } from "./shared";
function Policy({
  businessId,
  policy,
  owner,
}: {
  businessId: string;
  policy: Models["NoticeSettings"];
  owner: boolean;
}) {
  const task = useAction(businessId);
  function save(paused: boolean, daily: number) {
    const body = { paused, daily };
    void task.perform([body, policy.version], async (k) => {
      await check(
        api.PATCH("/businesses/{businessId}/automation", {
          params: { path: { businessId }, ...match(policy.version, k) },
          body,
        }),
      );
      return "Automation settings saved.";
    });
  }
  return (
    <div className="inset stack">
      <div className="spread">
        <strong>Automation {policy.paused ? "paused" : "on"}</strong>
        {owner && (
          <Button
            variant="outline"
            busy={task.busy}
            onClick={() => save(!policy.paused, policy.daily)}
          >
            {policy.paused ? "Resume automation" : "Pause automation"}
          </Button>
        )}
      </div>
      <label className="field">
        Daily cap per customer
        <select
          value={policy.daily}
          disabled={!owner || task.busy}
          onChange={(e) => save(policy.paused, +e.target.value)}
        >
          {[1, 2, 3].map((n) => (
            <option key={n} value={n}>
              {n}
            </option>
          ))}
        </select>
      </label>
      <small>
        Pausing stops scheduled rules. Manually queued reminders still follow
        the daily cap and sending hours.
      </small>
      {task.feedback}
    </div>
  );
}
export function Reminders({ back, ...props }: Props & { back: () => void }) {
  const { businessId, account, owner } = props;
  const [tab, select] = useState(account ? "Permission" : "Send");
  const policy = usePolicy(businessId);
  const tabs = [
    ...(account ? ["Permission"] : []),
    "Send",
    "Rules",
    "Message log",
    "Templates",
    ...(owner ? ["Channels", "Owner alerts"] : []),
  ];
  return (
    <section className="book reportPage stack reminders">
      <div className="spread">
        <Button variant="ghost" onClick={back}>
          <ArrowLeft size={18} />
          {account ? "Ledger" : "Khata"}
        </Button>
        <h2>Reminders</h2>
      </div>
      <div className="sheet stack">
        <div className="spread">
          <h3>{account?.displayName ?? "Business reminders"}</h3>
          {policy.data && (
            <span className="reminderBadge">
              <Bell size={16} />
              Automation {policy.data.paused ? "paused" : "on"}
            </span>
          )}
        </div>
        <nav className="row" aria-label="Reminder tools">
          {tabs.map((name) => (
            <Button
              key={name}
              variant={name === tab ? "primary" : "ghost"}
              aria-pressed={name === tab}
              onClick={() => select(name)}
            >
              {name}
            </Button>
          ))}
        </nav>
        {policy.isError ? (
          <Retry error={policy.error} onClick={policy.refetch} />
        ) : !policy.data ? (
          <Loading />
        ) : (
          <>
            {["Permission", "Send", "Rules"].includes(tab) && (
              <div className="reminderHint">
                Sending hours · 9 am to 8 pm IST · {policy.data.daily} per
                customer per day
                {!policy.data.inWindow && (
                  <p>
                    Queued reminders wait until {when(policy.data.nextWindow)}.
                  </p>
                )}
              </div>
            )}
            {tab === "Permission" && account && (
              <Consent
                businessId={businessId}
                accountId={account.id}
                inWindow={policy.data.inWindow}
              />
            )}
            {tab === "Send" && (
              <Compose {...props} log={() => select("Message log")} />
            )}
            {tab === "Rules" && (
              <>
                <Policy
                  businessId={businessId}
                  policy={policy.data}
                  owner={owner}
                />
                <Rules {...props} />
              </>
            )}
            {tab === "Message log" && <Delivery {...props} />}
            {tab === "Templates" && <Templates {...props} />}
            {tab === "Channels" && owner && <Channels {...props} />}
            {tab === "Owner alerts" && owner && <Alerts {...props} />}
          </>
        )}
      </div>
    </section>
  );
}
