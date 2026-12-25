import { test, expect } from "@playwright/test";
import { readFile } from "node:fs/promises";
import { counter } from "./counter";
test("an owner reconciles a report, shares a statement and reviews a dispute", async ({
  page,
  browser,
}, info) => {
  const { button, field, layout } = await counter(page);
  await button("You gave").click();
  await field("Amount in rupees").fill("800.50");
  await button("Save entry · ₹800.50").click();
  await expect(page.locator(".accountHeader .amount")).toHaveText(
    "Due ₹800.50",
  );
  await button("Share statement").click();
  await button("Create link").click();
  const url = await field("Statement link").inputValue();
  await layout();
  const client = await browser.newContext({
    viewport: page.viewportSize(),
    colorScheme: info.project.name === "phone" ? "dark" : "light",
  });
  const visitor = await client.newPage();
  const response = await visitor.goto(url);
  expect(response?.headers()["x-robots-tag"]).toContain("noindex");
  await expect(visitor.locator(".balanceLine .amount")).toHaveText(
    "Due ₹800.50",
  );
  await expect(visitor).toHaveURL(/\/s$/);
  await expect(visitor.getByText("Anjali Patel")).toHaveCount(0);
  expect(
    await visitor.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  ).toBe(true);
  if (process.env.HD_SCREENSHOTS)
    await visitor.screenshot({
      path: info.outputPath("statement.png"),
      fullPage: true,
    });
  const pdf = visitor.waitForEvent("download", { timeout: 15000 });
  await visitor.getByRole("button", { name: "Download PDF" }).click();
  expect(
    (await readFile(await (await pdf).path())).subarray(0, 4).toString(),
  ).toBe("%PDF");
  await visitor.getByText("I disagree with this entry").click();
  await visitor
    .getByLabel("What looks wrong?")
    .fill("Please check this amount");
  await visitor.getByRole("button", { name: "Submit dispute" }).click();
  await expect(visitor.getByText(/Dispute recorded/)).toBeVisible();
  await button("Revoke").click();
  await expect(page.getByText(/Link revoked/)).toBeVisible();
  await visitor.reload();
  await expect(visitor.getByRole("main").getByRole("alert")).toContainText(
    "statement is unavailable",
  );
  await client.close();
  await button("Accounts").click();
  await button("Disputes").click();
  await expect(page.getByText("Please check this amount")).toBeVisible();
  await page.getByText("Review dispute", { exact: true }).click();
  await page
    .getByRole("combobox", { name: "Decision", exact: true })
    .selectOption("RESOLVED");
  await field("Review note").fill("Reviewed with customer");
  await button("Save decision").click();
  await expect(page.getByText("Resolved", { exact: true })).toBeVisible();
  await layout();
  await button("Khata").click();
  await button("Reports").click();
  const row = page.locator(".reportRow").filter({ hasText: "To receive" });
  await expect(row).toContainText("₹800.50");
  await layout();
  if (process.env.HD_SCREENSHOTS)
    await page.screenshot({
      path: info.outputPath("reports.png"),
      fullPage: true,
    });
  await row.click();
  await expect(page.getByText("Anjali Patel")).toBeVisible();
  await button("All results").click();
  await page
    .getByRole("combobox", { name: "Report", exact: true })
    .selectOption("AGEING");
  await expect(
    page.locator(".reportRow").filter({ hasText: "No due date" }),
  ).toContainText("₹800.50");
  await field("File format").selectOption("CSV");
  const csv = page.waitForEvent("download", { timeout: 15000 });
  await button("Download CSV").click();
  expect(await readFile(await (await csv).path(), "utf8")).toContain("800.50");
  await layout();
});
