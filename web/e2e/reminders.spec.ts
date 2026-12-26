import { test, expect } from "@playwright/test";
import { counter } from "./counter";

test("consent, preview and queue respect customer withdrawal in a separate browser", async ({
  page,
  browser,
}, info) => {
  const { button, field, layout } = await counter(page, true, true);
  await button("You gave").click();
  await field("Amount in rupees").fill("849.50");
  await button("Save entry · ₹849.50").click();
  await expect(page.locator(".accountHeader .amount")).toHaveText(
    "Due ₹849.50",
  );
  await button("Customer reminders").click();
  await field("How and when did they agree or opt out?").fill(
    "Signed customer request at counter today",
  );
  await button("Record permission").click();
  await expect(page.getByText("Permission recorded.")).toBeVisible();
  await layout();
  await button("Send").click();
  await page.getByLabel("Attach PDF statement to email").check();
  await button("Preview recipients").click();
  await expect(page.getByText("1 eligible · 0 excluded")).toBeVisible();
  await expect(page.locator(".sampleCopy")).toContainText("₹849.50");
  await layout();
  if (process.env.HD_SCREENSHOTS)
    await page.screenshot({
      path: info.outputPath("reminders.png"),
      fullPage: true,
    });
  await button("Queue sandbox reminders").click();
  await button("View message log").click();
  await expect(page.getByText("Anjali Patel · Email")).toBeVisible();
  await layout();
  await button("Ledger").click();
  await button("Share statement").click();
  await button("Create link").click();
  const url = await field("Statement link").inputValue();
  const guest = await browser.newPage({ viewport: page.viewportSize() });
  await guest.goto(url);
  await guest.getByText("Stop reminders", { exact: true }).click();
  await guest.getByRole("button", { name: "Stop all reminders" }).click();
  await expect(
    guest.getByText("Reminders stopped for this account."),
  ).toBeVisible();
  await guest.close();
  await button("Accounts").click();
  await button("Reminders").click();
  await button("Preview recipients").click();
  await expect(page.getByText("0 eligible · 1 excluded")).toBeVisible();
  await expect(button("Queue sandbox reminders")).toHaveCount(0);
  await button("Rules").click();
  await field("Rule name").fill("Monthly statement");
  await page
    .getByRole("combobox", { name: "Schedule", exact: true })
    .selectOption("MONTHLY");
  await button("Save paused rule").click();
  await expect(
    page.getByText("Monthly statement", { exact: true }),
  ).toBeVisible();
  await button("Enable rule").click();
  await expect(button("Pause rule")).toBeVisible();
  await button("Resume automation").click();
  await expect(button("Pause automation")).toBeVisible();
  await layout();
  await button("Channels").click();
  await page
    .getByRole("combobox", { name: "Channel settings", exact: true })
    .selectOption("SMS");
  await field("Estimated paise per message").fill("25");
  await button("Save estimate").click();
  await expect(page.getByText(/Estimate updated/)).toBeVisible();
  await button("Owner alerts").click();
  await page.getByText("Choose owner alerts").click();
  await page
    .getByRole("checkbox", { name: "Payment failed", exact: true })
    .uncheck();
  await button("Save alert settings").click();
  await expect(page.getByText("Alert settings saved.")).toBeVisible();
  await layout();
});
