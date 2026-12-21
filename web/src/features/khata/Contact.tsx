import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { ArrowLeft } from "lucide-react";
import { api, command, check, ApiError, explain, type Models } from "@/lib/api";
import { paise } from "@/lib/money";
import { Alert, Button, Field, Loading, useTask } from "@/components/ui";
import { useCommand, Retry, type Account } from "./shared";

export function Contact({
  businessId,
  account,
  close,
  saved,
}: {
  businessId: string;
  account?: Account;
  close: () => void;
  saved: (a: Account) => void;
}) {
  const key = useCommand(),
    task = useTask();
  const [duplicate, allow] = useState(false),
    [error, invalid] = useState("");
  const path = { businessId, customerId: account?.customerId ?? "" };
  const profile = useQuery({
    queryKey: ["contact", path],
    enabled: !!account,
    queryFn: () =>
      check(
        api.GET("/businesses/{businessId}/customers/{customerId}", {
          params: { path },
        }),
      ),
  });
  if (account && profile.isLoading) return <Loading />;
  if (account && profile.isError)
    return <Retry error={profile.error} onClick={profile.refetch} />;
  const current = profile.data?.profile;
  return (
    <form
      className="panel stack"
      onSubmit={(event) => {
        event.preventDefault();
        const form = new FormData(event.currentTarget);
        const field = (name: string) => String(form.get(name) ?? "").trim();
        const digits = field("mobile").replace(/[ ()-]/g, "");
        const mobile = /^\d{10}$/.test(digits) ? "+91" + digits : digits;
        const limit = paise(field("limit"));
        if (!/^\+[1-9]\d{7,14}$/.test(mobile))
          return invalid(
            "Enter a ten-digit Indian mobile number or include the country code.",
          );
        if (field("limit") && limit == null)
          return invalid(
            "Check the credit limit. Use up to two decimal places.",
          );
        invalid("");
        const data: Models["Profile"] = {
          ...current,
          name: field("name"),
          mobile,
          notes: field("notes") || undefined,
          address: field("address") || undefined,
          email: field("email") || undefined,
          tags: field("tags")
            .split(",")
            .map((x) => x.trim())
            .filter(Boolean),
        };
        task.run(async () => {
          if (profile.data && account) {
            await check(
              api.PATCH("/businesses/{businessId}/customers/{customerId}", {
                params: {
                  path,
                  header: {
                    ...command(key(data)).header,
                    "If-Match": '"' + profile.data.version + '"',
                  },
                },
                body: data,
              }),
            );
            saved(account);
            return;
          }
          const body: Models["CustomerInput"] = {
            profile: data,
            confirmDuplicate: duplicate,
            account: {
              kind: field("kind") === "SUPPLIER" ? "SUPPLIER" : "CUSTOMER",
              creditLimitPaise: limit,
              limitAction: field("action") === "BLOCK" ? "BLOCK" : "WARN",
              termDays: field("terms") ? Number(field("terms")) : undefined,
            },
          };
          const result = await check(
            api.POST("/businesses/{businessId}/customers", {
              params: { path: { businessId }, ...command(key(body)) },
              body,
            }),
          );
          saved(result.accounts[0]);
        });
      }}
    >
      <div className="spread">
        <Button variant="ghost" onClick={close}>
          <ArrowLeft size={18} /> Khata
        </Button>
        <h3>{account ? "Edit profile" : "New account"}</h3>
      </div>
      {!account && (
        <label className="field">
          Account type
          <select name="kind">
            <option value="CUSTOMER">Customer</option>
            <option value="SUPPLIER">Supplier</option>
          </select>
        </label>
      )}
      <Field
        label="Name"
        name="name"
        autoComplete="off"
        maxLength={120}
        defaultValue={current?.name}
        required
      />
      <Field
        label="Mobile number"
        name="mobile"
        type="tel"
        autoComplete="off"
        defaultValue={current?.mobile}
        onChange={() => allow(false)}
        required
      />
      <details>
        <summary>More details</summary>
        <div className="stack">
          <Field
            label="Email"
            type="email"
            name="email"
            defaultValue={current?.email}
          />
          <Field
            label="Address"
            name="address"
            maxLength={500}
            defaultValue={current?.address}
          />
          <Field
            label="Tags · separate with commas"
            name="tags"
            defaultValue={current?.tags?.join(", ")}
          />
          <Field
            label="Notes"
            name="notes"
            maxLength={1000}
            defaultValue={current?.notes}
          />
          {!account && (
            <>
              <Field
                label="Credit limit in ₹"
                inputMode="decimal"
                name="limit"
              />
              <label className="field">
                Above the limit
                <select name="action">
                  <option value="WARN">Warn me</option>
                  <option value="BLOCK">Block new credit</option>
                </select>
              </label>
              <Field
                label="Payment due after how many days?"
                type="number"
                min={0}
                max={36500}
                name="terms"
              />
            </>
          )}
        </div>
      </details>
      {error && <Alert>{error}</Alert>}
      {task.problem != null && <Alert>{explain(task.problem)}</Alert>}
      {!account &&
        task.problem instanceof ApiError &&
        task.problem.code === "DUPLICATE_PHONE" && (
          <label className="row">
            <input
              type="checkbox"
              checked={duplicate}
              onChange={(e) => allow(e.target.checked)}
            />
            Create a separate account for this number
          </label>
        )}
      <Button busy={task.busy} type="submit">
        {account ? "Save changes" : "Create account"}
      </Button>
    </form>
  );
}
