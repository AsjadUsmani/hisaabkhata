import { test, expect } from "@playwright/test";
import { counter } from "./counter";

test("manual UPI needs bank confirmation and a signed sandbox receipt settles the rest", async ({
  page,
}, info) => {
  const { button, field, layout } = await counter(page, true);
  await button("You gave").click();
  await field("Amount in rupees").fill("800.50");
  await button("Save entry · ₹800.50").click();
  const balance = page.locator(".accountHeader .amount");
  await expect(balance).toHaveText("Due ₹800.50");
  await button("Request payment").click();
  await button("Generate UPI QR").click();
  await expect(
    page.getByRole("link", { name: "Open UPI app" }),
  ).toHaveAttribute("href", /am=800.50&cu=INR/);
  await expect(button("Confirm deposit")).toBeDisabled();
  await layout();
  if (process.env.HD_SCREENSHOTS)
    await page.screenshot({ path: info.outputPath("qr.png"), fullPage: true });
  await field("Amount received in rupees").fill("300");
  await field("Bank transaction reference").fill("UTR123456789");
  await page.getByRole("checkbox", { name: /checked this deposit/ }).check();
  await button("Confirm deposit").click();
  await expect(page.locator(".payStatus")).toHaveText("Part paid");
  await button("Requests").click();
  await button("Ledger").click();
  await expect(balance).toHaveText("Due ₹500.50");
  await button("Accounts").click();
  await button("Payments").click();
  await button("Enable test gateway").click();
  await expect(button("Pause test gateway")).toBeVisible();
  await button("Counter QR").click();
  await expect(button("Print counter QR")).toBeVisible();
  await layout();
  await button("Khata").click();
  await page.getByRole("button", { name: /Anjali Patel/ }).click();
  await button("Request payment").click();
  await page
    .getByRole("combobox", { name: "Collection method" })
    .selectOption("SANDBOX");
  await button("Create test link").click();
  const checkout = await page
    .getByRole("link", { name: "Open test checkout" })
    .getAttribute("href");
  if (!checkout) throw Error("Missing checkout");
  const visitor = await page.context().newPage();
  await visitor.goto(checkout);
  await expect(visitor.getByLabel("Test amount in rupees")).toHaveValue(
    "500.50",
  );
  await expect(visitor).toHaveURL(/\/pay$/);
  if (process.env.HD_SCREENSHOTS)
    await visitor.screenshot({
      path: info.outputPath("checkout.png"),
      fullPage: true,
    });
  await visitor.getByRole("button", { name: "Submit test payment" }).click();
  await expect(visitor.getByText(/Test attempt queued/)).toBeVisible();
  await visitor.close();
  await expect(async () => {
    await button("Refresh payment").click();
    await expect(page.locator(".payStatus")).toHaveText("Paid", {
      timeout: 700,
    });
  }).toPass({ timeout: 12000 });
  await layout();
  await button("Requests").click();
  await button("Ledger").click();
  await expect(balance).toHaveText("Settled ₹0");
  await layout();
});

test("anonymous statement QR and owner correction keep a complete history", async ({
  page,
  browser,
}) => {
  const { button, field, layout } = await counter(page, true);
  await button("You gave").click();
  await field("Amount in rupees").fill("120");
  await button("Save entry · ₹120").click();
  await expect(page.locator(".accountHeader .amount")).toHaveText("Due ₹120");
  await button("Share statement").click();
  await page.getByLabel("Allow payment requests").check();
  await button("Create link").click();
  const url = await field("Statement link").inputValue();
  const client = await browser.newContext({
    viewport: page.viewportSize(),
    colorScheme: (await page.evaluate(
      () => matchMedia("(prefers-color-scheme: dark)").matches,
    ))
      ? "dark"
      : "light",
  });
  try {
    const guest = await client.newPage();
    await guest.goto(url);
    await guest.getByText("Pay this statement").click();
    await guest.getByRole("button", { name: "Generate UPI QR" }).click();
    await expect(
      guest.getByRole("link", { name: "Open UPI app" }),
    ).toHaveAttribute("href", /am=120.00&cu=INR/);
    await expect(guest.getByText("Anjali Patel")).toHaveCount(0);
    expect(
      await guest.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
    ).toBe(true);
    await button("Accounts").click();
    await button("Payments").click();
    await page.getByRole("button", { name: /Anjali Patel/ }).click();
    await field("Bank transaction reference").fill("UPI0123456789");
    await page.getByRole("checkbox", { name: /checked this deposit/ }).check();
    await button("Confirm deposit").click();
    await expect(page.locator(".payStatus")).toHaveText("Paid");
    await guest.getByRole("button", { name: "Refresh payment" }).click();
    await expect(guest.locator(".payStatus")).toHaveText("Paid");
    await page.getByText("Reverse deposit", { exact: true }).click();
    await field("Reason for reversal").fill("Wrong customer");
    await button("Confirm reversal").click();
    await expect(page.getByText(/Deposit reversed/)).toBeVisible();
    await layout();
    await button("Requests").click();
    await button("Khata").click();
    await page.getByRole("button", { name: /Anjali Patel/ }).click();
    await expect(page.locator(".accountHeader .amount")).toHaveText("Due ₹120");
  } finally {
    await client.close();
  }
});
