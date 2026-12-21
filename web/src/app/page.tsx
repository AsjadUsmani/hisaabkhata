"use client";
import { useEffect, useState } from "react";
import {
  QueryClient,
  QueryClientProvider,
  useQuery,
} from "@tanstack/react-query";
import { api, ApiError, bootstrap, check, command, explain } from "@/lib/api";
import { Brand, Theme, Loading, Button, Alert, useTask } from "@/components/ui";
import { Access } from "@/features/Access";
import { Businesses } from "@/features/Businesses";

export default function Page() {
  const [cache] = useState(
    () =>
      new QueryClient({
        defaultOptions: { queries: { retry: false, staleTime: 15000 } },
      }),
  );
  return (
    <QueryClientProvider client={cache}>
      <Workspace cache={cache} />
    </QueryClientProvider>
  );
}
function Workspace({ cache }: { cache: QueryClient }) {
  const [locked, setLock] = useState(false);
  const [offline, setOffline] = useState(false);
  const task = useTask();
  const session = useQuery({
    queryKey: ["session"],
    queryFn: async () => {
      const info = await bootstrap();
      try {
        return { user: await check(api.GET("/me")), sandbox: info.sandbox };
      } catch (e) {
        if (e instanceof ApiError && (e.status === 401 || e.status === 423))
          return { user: null, sandbox: info.sandbox };
        throw e;
      }
    },
  });
  function reset() {
    cache.clear();
    setLock(false);
    void session.refetch();
  }
  useEffect(() => {
    const lock = () => {
      cache.removeQueries({ predicate: (q) => q.queryKey[0] !== "session" });
      setLock(true);
    };
    const exit = () => {
      cache.removeQueries({ predicate: (q) => q.queryKey[0] !== "session" });
      cache.setQueryData(["session"], (s?: { sandbox: boolean }) =>
        s ? { ...s, user: null } : s,
      );
    };
    const online = () => setOffline(!navigator.onLine);
    window.addEventListener("hd:locked", lock);
    window.addEventListener("hd:signed-out", exit);
    window.addEventListener("online", online);
    window.addEventListener("offline", online);
    online();
    return () => {
      window.removeEventListener("hd:locked", lock);
      window.removeEventListener("hd:signed-out", exit);
      window.removeEventListener("online", online);
      window.removeEventListener("offline", online);
    };
  }, [cache]);
  if (offline && !session.data?.user)
    return (
      <main className="panel stack">
        <h2>You’re offline</h2>
        <p>Reconnect to access your business.</p>
      </main>
    );
  if (session.isPending)
    return (
      <main className="panel">
        <Loading />
      </main>
    );
  if (session.isError)
    return (
      <main className="panel stack">
        <Alert>{explain(session.error)}</Alert>
        <Button onClick={() => session.refetch()}>Retry</Button>
      </main>
    );
  if (!session.data.user || locked)
    return (
      <Access
        key={locked ? "lock" : "sign"}
        onSuccess={reset}
        sandbox={session.data.sandbox}
        locked={locked}
      />
    );
  return (
    <main className="frame">
      <header className="topbar">
        <Brand />
        <div className="row">
          <Theme />
          <Button
            disabled={offline}
            variant="ghost"
            onClick={() =>
              task.run(async () => {
                await check(api.POST("/auth/logout", { params: command() }));
                reset();
              })
            }
          >
            Sign out
          </Button>
        </div>
      </header>
      {task.problem != null && <Alert>{explain(task.problem)}</Alert>}
      {offline && (
        <div className="notice connection" role="alert">
          You’re offline. Keep this tab open. Reconnect before saving or leaving
          this screen.
        </div>
      )}
      <fieldset disabled={offline} style={{ minWidth: 0 }}>
        <Businesses onExit={reset} onLock={() => setLock(true)} />
      </fieldset>
    </main>
  );
}
