import { test, expect } from "@playwright/test";
import { counter } from "./counter";
test("cash counter records credit, shows advance and reverses the payment", async ({
  page,
}, info) => {
  const { button, field, layout } = await counter(page);
  await button("You gave").click();
  for (const n of ["1", "2", "5", "0", "0", "0"]) await button(n).click();
  await layout();
  await page.context().setOffline(true);
  await expect(page.getByText(/You’re offline/)).toBeVisible();
  await expect(button("Save entry · ₹1,25,000")).toBeDisabled();
  await page.context().setOffline(false);
  await expect(field("Amount in rupees")).toHaveValue("125000");
  await button("Save entry · ₹1,25,000").click();
  const balance = page.locator(".accountHeader .amount");
  await expect(balance).toHaveText("Due ₹1,25,000");
  await button("You got").click();
  await field("Amount in rupees").fill("125010.75");
  await page
    .getByRole("combobox", { name: "Payment mode", exact: true })
    .selectOption("UPI");
  await button("Save entry · ₹1,25,010.75").click();
  await expect(balance).toHaveText("Advance ₹10.75");
  await button("Undo").click();
  await expect(balance).toHaveText("Due ₹1,25,000");
  await expect(page.locator(".movement")).toHaveCount(3);
  await field("Date range").selectOption("TODAY");
  await expect(page.locator(".movement")).toHaveCount(3);
  await expect(page).toHaveURL(/range=TODAY/);
  await layout();
  if (process.env.HD_SCREENSHOTS)
    await page.screenshot({
      path: info.project.name + "-ledger.png",
      fullPage: true,
    });
  await button("Accounts").click();
  await field("Search accounts").fill("Anjli");
  await expect(
    page.getByRole("button", { name: /Anjali Patel/ }),
  ).toBeVisible();
  await field("Search accounts").fill("64999500");
  await expect(page.getByText("No matches")).toBeVisible();
  await field("Search accounts").fill("65432");
  await page.getByRole("button", { name: /Anjali Patel/ }).click();
  await expect(balance).toHaveText("Due ₹1,25,000");
  await layout();
  await button("Edit profile").click();
  await page.getByText("Archive account", { exact: true }).click();
  await field("Reason for change").fill("Contact temporarily inactive");
  await button("Confirm archive").click();
  await expect(page.getByText(/Archived · Read only/)).toBeVisible();
  await expect(button("You gave")).toHaveCount(0);
  await expect(balance).toHaveText("Due ₹1,25,000");
  await button("Accounts").click();
  await field("Search accounts").clear();
  await page.getByText("More filters and saved views", { exact: true }).click();
  await field("Show archived accounts only").check();
  await field("Min balance ₹").fill("100");
  await page.getByLabel(/Save as a view/).fill("Old accounts");
  await button("Apply filters").click();
  await expect(button("Old accounts")).toBeVisible();
  await expect(page).toHaveURL(/archived=true/);
  await page.getByRole("button", { name: /Anjali Patel/ }).click();
  await button("Edit profile").click();
  await page.getByText("Restore account", { exact: true }).click();
  await field("Reason for change").fill("Customer returned");
  await button("Confirm restore").click();
  await expect(button("You gave")).toBeVisible();
  await expect(balance).toHaveText("Due ₹1,25,000");
  await layout();
});
