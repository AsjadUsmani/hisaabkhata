"use client";
import { useState, type ReactNode } from "react";
import {
  useInfiniteQuery,
  useQueryClient,
  useQuery,
} from "@tanstack/react-query";
import { Button, Loading, Alert, useTask } from "@/components/ui";
import { api, check, command, explain, type Models } from "@/lib/api";
import { Retry, useCommand, type Account } from "../khata/shared";
export type Channel = Models["NoticeDecision"]["channel"];
export type Props = { businessId: string; account?: Account; owner: boolean };
export const channels: Channel[] = ["EMAIL", "SMS", "WHATSAPP"];
export const names = { EMAIL: "Email", SMS: "SMS", WHATSAPP: "WhatsApp" };
export const languages = { en: "English", hi: "हिन्दी", mr: "मराठी" };
export function usePolicy(businessId: string) {
  return useQuery({
    queryKey: ["notices", businessId, "policy"],
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/automation", {
          params: { path: { businessId } },
        }),
      ),
    staleTime: 0,
    refetchInterval: 60000,
  });
}
export function useAction(businessId: string) {
  const cache = useQueryClient(),
    task = useTask(),
    key = useCommand(),
    [status, set] = useState("");
  function perform(
    body: unknown,
    fn: (k: ReturnType<typeof command>) => Promise<string>,
  ) {
    set("");
    return task.run(async () => {
      const result = await fn(command(key(body)));
      key(null);
      set(result);
      await cache.invalidateQueries({ queryKey: ["notices", businessId] });
    });
  }
  const feedback = task.problem ? (
    <Alert>{explain(task.problem)}</Alert>
  ) : status ? (
    <p className="notice" role="status">
      {status}
    </p>
  ) : null;
  return { perform, busy: task.busy, feedback };
}
export function match(version: number, k: ReturnType<typeof command>) {
  return { header: { ...k.header, "If-Match": '"' + version + '"' } };
}
export function usePages<T>(
  businessId: string,
  key: unknown,
  query: (cursor?: string) => Promise<{ items: T[]; nextCursor?: string }>,
  poll = false,
) {
  const data = useInfiniteQuery({
    queryKey: ["notices", businessId, key],
    queryFn: ({ pageParam }) => query(pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (r) => r.nextCursor,
    staleTime: 0,
    refetchInterval: poll ? 10000 : false,
  });
  const rows = data.data?.pages.flatMap((p) => p.items) ?? [];
  const more = data.hasNextPage ? (
    <Button
      variant="outline"
      busy={data.isFetchingNextPage}
      onClick={() => data.fetchNextPage()}
    >
      Show more
    </Button>
  ) : null;
  const state = data.isError ? (
    <Retry error={data.error} onClick={data.refetch} />
  ) : data.isPending ? (
    <Loading />
  ) : null;
  return { rows, more, state, refresh: data.refetch, busy: data.isFetching };
}
export function Choose<T extends string>({
  label,
  value,
  options,
  choose,
}: {
  label: string;
  value: T;
  options: Record<T, string>;
  choose: (n: T) => void;
}) {
  return (
    <label className="field">
      {label}
      <select value={value} onChange={(e) => choose(e.target.value as T)}>
        {(Object.keys(options) as T[]).map((c) => (
          <option key={c} value={c}>
            {options[c]}
          </option>
        ))}
      </select>
    </label>
  );
}
export function Tick({
  value,
  change,
  children,
  disabled = false,
}: {
  value: boolean;
  change: (n: boolean) => void;
  children: ReactNode;
  disabled?: boolean;
}) {
  return (
    <label className="permission">
      <input
        type="checkbox"
        disabled={disabled}
        checked={value}
        onChange={(e) => change(e.target.checked)}
      />
      {children}
    </label>
  );
}
export const when = (v: string) =>
  new Date(v).toLocaleString("en-IN", {
    dateStyle: "medium",
    timeStyle: "short",
    timeZone: "Asia/Kolkata",
  }) + " IST";
