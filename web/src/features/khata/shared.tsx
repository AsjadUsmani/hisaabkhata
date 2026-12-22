import { useRef } from "react";
import { rupees, magnitude } from "@/lib/money";
import { type Models, explain } from "@/lib/api";
import { Alert, Button } from "@/components/ui";
export type Account = Models["Account"];
export type Entry = Models["Entry"];
export type Path = { businessId: string; accountId: string };
export const labels: Record<Entry["type"], string> = {
  OPENING: "Opening balance",
  YOU_GOT: "You got",
  YOU_GAVE: "You gave",
  YOU_PAID: "You paid",
  BOUGHT_ON_CREDIT: "Bought on credit",
  DISCOUNT: "Discount",
  WRITE_OFF: "Write-off",
  REVERSAL: "Reversal",
};
export const modes: Record<Models["Mode"], string> = {
  CASH: "Cash",
  UPI: "UPI",
  BANK: "Bank",
  CHEQUE: "Cheque",
  OTHER: "Other",
};
export function Amount({
  value,
  supplier = false,
}: {
  value: string;
  supplier?: boolean;
}) {
  const n = BigInt(value);
  return (
    <span className={"amount " + (n > 0n ? "due" : n < 0n ? "received" : "")}>
      <small>
        {n === 0n
          ? "Settled"
          : n < 0n
            ? "Advance"
            : supplier
              ? "To pay"
              : "Due"}
      </small>{" "}
      {rupees(magnitude(value))}
    </span>
  );
}
export function Retry({
  error,
  onClick,
}: {
  error: unknown;
  onClick: () => void;
}) {
  return (
    <div className="stack">
      <Alert>{explain(error)}</Alert>
      <Button variant="outline" onClick={onClick}>
        Retry
      </Button>
    </div>
  );
}
export function options<T extends string>(labels: Record<T, string>) {
  return Object.entries<string>(labels).map(([key, label]) => (
    <option value={key} key={key}>
      {label}
    </option>
  ));
}
// Retain the request identity until either the input changes or the editor unmounts.
export function useCommand() {
  const previous = useRef<{
    body: string;
    key: ReturnType<typeof crypto.randomUUID>;
  } | null>(null);
  return (request: unknown) => {
    const body = JSON.stringify(request);
    if (!previous.current || previous.current.body !== body)
      previous.current = { body, key: crypto.randomUUID() };
    return previous.current.key;
  };
}
