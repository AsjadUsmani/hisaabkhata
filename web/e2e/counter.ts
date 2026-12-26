import { type Page, expect } from "@playwright/test";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import { resolve } from "node:path";

export async function counter(page: Page, upi = false, email = false) {
  const button = (name: string) =>
    page.getByRole("button", { name, exact: true });
  const field = (name: string) => page.getByLabel(name, { exact: true });
  const layout = async () =>
    expect(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
    ).toBe(true);
  await page.goto("/");
  await button("Create account").click();
  await field("Email address").fill(randomUUID() + "@example.org");
  await field("Password").fill(randomUUID());
  await button("Create account").click();
  const tokenFile = (await page.locator("code").innerText()).match(
    /[0-9a-f-]{36}\.txt$/,
  )?.[0];
  if (!tokenFile) throw Error("Missing sandbox verification");
  await field("Verification token").fill(
    (
      await readFile(
        resolve(process.env.HD_INBOX ?? "../.sandbox", tokenFile),
        "utf8",
      )
    ).trim(),
  );
  await button("Verify and continue").click();
  await button("Add business").click();
  await field("Business name").fill("Sharma Stores");
  await field("Business type").fill("Retail");
  await button("Continue").click();
  if (upi) await field("UPI ID (optional)").fill("example@bank");
  await button("Create business").click();
  await button("Add account").click();
  await field("Name").fill("Anjali Patel");
  await field("Mobile number").fill("9876543210");
  if (email) {
    await page.getByText("More details", { exact: true }).click();
    await field("Email").fill("customer@example.org");
  }
  await button("Create account").click();
  return { button, field, layout };
}
