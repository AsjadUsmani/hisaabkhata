"use client";
import { Khata } from "./khata/Khata";
import { Passkey } from "./Passkey";
import { useState } from "react";
import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import {
  Plus,
  ChevronRight,
  ArrowLeft,
  Store,
  LockKeyhole,
} from "lucide-react";
import { api, check, command, explain, type Models } from "@/lib/api";
import { Alert, Button, Field, Loading, useTask } from "@/components/ui";

type Business = Models["Business"];
export function Businesses({
  onExit,
  onLock,
}: {
  onExit: () => void;
  onLock: () => void;
}) {
  const [screen, go] = useState<
    "home" | "list" | "new" | "security" | "profile"
  >("home");
  const [current, select] = useState<Business>();
  const cache = useQueryClient();
  const list = useInfiniteQuery({
    queryKey: ["businesses"],
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam }) =>
      check(
        api.GET("/businesses", { params: { query: { cursor: pageParam } } }),
      ),
    getNextPageParam: (last) => last.nextCursor,
  });
  const items = list.data?.pages.flatMap((p) => p.items) ?? [];
  if (list.isPending)
    return (
      <section className="panel">
        <Loading />
      </section>
    );
  if (list.isError)
    return (
      <section className="panel">
        <Alert>{explain(list.error)}</Alert>
        <Button onClick={() => list.refetch()}>Retry</Button>
      </section>
    );
  const active =
    items.find((x) => x.id === current?.id) ??
    (items.length === 1 ? items[0] : undefined);
  if (screen === "home" && active)
    return (
      <Khata
        key={active.id}
        business={active}
        back={() => go("list")}
        profile={() => {
          select(active);
          go("profile");
        }}
        security={() => {
          select(active);
          go("security");
        }}
      />
    );
  if (screen === "security")
    return (
      <Security
        onExit={onExit}
        onLock={onLock}
        back={() => go(current ? "home" : "list")}
      />
    );
  if (screen === "new" || screen === "profile")
    return (
      <Profile
        existing={screen === "profile" ? current : undefined}
        back={() => go("list")}
        onSaved={async (b) => {
          await cache.invalidateQueries({ queryKey: ["businesses"] });
          select(b);
          go("home");
        }}
      />
    );
  return (
    <section className="panel stack">
      <div className="spread">
        <h2>{items.length ? "Your businesses" : "Set up your business"}</h2>
        <Button variant="ghost" onClick={() => go("security")}>
          <LockKeyhole size={17} />
          Security
        </Button>
      </div>
      {!items.length && (
        <p>Add your business name and type to start your khata.</p>
      )}
      {items.map((b) => (
        <button
          className="line"
          key={b.id}
          onClick={() => {
            select(b);
            go("home");
          }}
        >
          <Store size={24} />
          <div className="flex-1">
            <strong>{b.profile.name}</strong>
            <small>
              {b.profile.type} · {b.role.toLowerCase()}
            </small>
          </div>
          <ChevronRight size={20} />
        </button>
      ))}
      {list.hasNextPage && (
        <Button variant="ghost" onClick={() => list.fetchNextPage()}>
          More businesses
        </Button>
      )}
      <Button onClick={() => go("new")}>
        <Plus size={19} />
        Add business
      </Button>
    </section>
  );
}
function Profile({
  existing,
  back,
  onSaved,
}: {
  existing?: Business;
  back: () => void;
  onSaved: (b: Business) => Promise<void>;
}) {
  const task = useTask();
  const [step, setStep] = useState(existing ? 2 : 1);
  const [key, newKey] = useState(() => crypto.randomUUID());
  const [data, set] = useState<Models["BusinessInput"]>(
    existing?.profile ?? { name: "", type: "" },
  );
  const canEdit = !existing || existing.role === "OWNER";
  function input(
    name: keyof typeof data,
    label: string,
    required = false,
    maxLength = 100,
  ) {
    return (
      <Field
        label={label}
        required={required}
        maxLength={maxLength}
        disabled={!canEdit || task.busy}
        value={data[name] ?? ""}
        onChange={(e) => {
          newKey(crypto.randomUUID());
          set({ ...data, [name]: e.target.value || undefined });
        }}
      />
    );
  }
  return (
    <form
      className="panel stack"
      onSubmit={(e) => {
        e.preventDefault();
        if (step === 1) {
          setStep(2);
          return;
        }
        task.run(async () => {
          const result = existing
            ? await check(
                api.PATCH("/businesses/{businessId}", {
                  params: {
                    path: { businessId: existing.id },
                    header: {
                      ...command(key).header,
                      "If-Match": '"' + existing.version + '"',
                    },
                  },
                  body: data,
                }),
              )
            : await check(
                api.POST("/businesses", { params: command(key), body: data }),
              );
          await onSaved(result);
        });
      }}
    >
      <Button
        variant="ghost"
        className="self-start"
        onClick={() => (!existing && step === 2 ? setStep(1) : back())}
      >
        <ArrowLeft size={18} />
        Back
      </Button>
      <h2>
        {existing
          ? "Business profile"
          : step === 1
            ? "About your business"
            : "Payment settings"}
      </h2>
      {(existing || step === 1) && (
        <>
          {input("name", "Business name", true)}
          {input("type", "Business type", true, 60)}
        </>
      )}
      {existing && canEdit && (
        <>
          {input("address", "Address", false, 500)}
          {input("contact", "Contact number with +91")}
          {input("gstin", "GSTIN", false, 15)}
          {input("footer", "Message footer", false, 250)}
        </>
      )}
      {step === 2 && canEdit && (
        <>
          {input("upiId", "UPI ID (optional)")}
          <small>You can leave this blank and add it later.</small>
        </>
      )}
      {task.problem != null && <Alert>{explain(task.problem)}</Alert>}
      {canEdit && (
        <Button busy={task.busy} type="submit">
          {step === 1
            ? "Continue"
            : existing
              ? "Save changes"
              : "Create business"}
        </Button>
      )}
    </form>
  );
}
function Security({
  back,
  onExit,
  onLock,
}: {
  back: () => void;
  onExit: () => void;
  onLock: () => void;
}) {
  const devices = useInfiniteQuery({
    queryKey: ["devices"],
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam }) =>
      check(
        api.GET("/auth/devices", { params: { query: { cursor: pageParam } } }),
      ),
    getNextPageParam: (p) => p.nextCursor,
  });
  const task = useTask();
  const [saved, set] = useState(false);
  return (
    <section className="panel stack">
      <Button variant="ghost" className="self-start" onClick={back}>
        <ArrowLeft size={18} />
        Back
      </Button>
      <h2>Security</h2>
      {task.problem != null && <Alert>{explain(task.problem)}</Alert>}
      {saved ? (
        <p role="status">Device PIN set.</p>
      ) : (
        <form
          className="stack"
          onSubmit={(e) => {
            e.preventDefault();
            const pin = String(new FormData(e.currentTarget).get("pin"));
            task.run(async () => {
              await check(
                api.POST("/auth/pin", { params: command(), body: { pin } }),
              );
              set(true);
            });
          }}
        >
          <Field
            label="New six-digit PIN"
            name="pin"
            type="password"
            pattern="[0-9]{6}"
            required
            maxLength={6}
            autoComplete="new-password"
            inputMode="numeric"
          />
          <Button type="submit" busy={task.busy}>
            Set device PIN
          </Button>
        </form>
      )}
      <Button
        variant="outline"
        onClick={() =>
          task.run(async () => {
            await check(api.POST("/auth/lock", { params: command() }));
            onLock();
          })
        }
      >
        Lock this device
      </Button>
      <Passkey purpose="REGISTER" />
      <h3>Signed-in devices</h3>
      {devices.isPending && <Loading />}
      {devices.isError && (
        <Button onClick={() => devices.refetch()}>Retry loading devices</Button>
      )}
      {devices.data?.pages
        .flatMap((p) => p.items)
        .map((d) => (
          <div key={d.id} className="line">
            <div>
              {d.label}
              <small>
                {new Date(d.lastActiveAt).toLocaleString("en-IN", {
                  timeZone: "Asia/Kolkata",
                })}{" "}
                IST
              </small>
            </div>
            {d.current ? (
              <small>This device</small>
            ) : (
              <Button
                variant="danger"
                onClick={() =>
                  task.run(async () => {
                    await check(
                      api.POST("/auth/devices/{deviceId}/revoke", {
                        params: { ...command(), path: { deviceId: d.id } },
                      }),
                    );
                    await devices.refetch();
                  })
                }
              >
                Revoke
              </Button>
            )}
          </div>
        ))}
      {devices.hasNextPage && (
        <Button variant="ghost" onClick={() => devices.fetchNextPage()}>
          Load more
        </Button>
      )}
      <Button
        variant="danger"
        onClick={() =>
          task.run(async () => {
            await check(api.POST("/auth/logout-all", { params: command() }));
            onExit();
          })
        }
      >
        Sign out of all devices
      </Button>
    </section>
  );
}
