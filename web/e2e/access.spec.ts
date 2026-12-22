import { test, expect } from "@playwright/test";
import { readFile } from "node:fs/promises";
import { resolve } from "node:path";
import { randomUUID } from "node:crypto";

test("owner can verify, add a business, save preferences and log back in", async ({
  page,
}, testInfo) => {
  const devtools = await page.context().newCDPSession(page);
  await devtools.send("WebAuthn.enable");
  await devtools.send("WebAuthn.addVirtualAuthenticator", {
    options: {
      protocol: "ctap2",
      transport: "internal",
      hasResidentKey: true,
      hasUserVerification: true,
      isUserVerified: true,
      automaticPresenceSimulation: true,
    },
  });
  await page.goto("/");
  const byName = (name: string) =>
    page.getByRole("button", { name, exact: true });
  await expect(
    page.getByRole("heading", { name: "Welcome back" }),
  ).toBeVisible();
  const noOverflow = async () =>
    expect(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= window.innerWidth,
      ),
    ).toBe(true);
  await noOverflow();
  if (process.env.HD_SCREENSHOTS)
    await page.screenshot({ path: testInfo.project.name + ".png" });
  await byName("Create account").click();
  const email = randomUUID() + "@example.org",
    password = randomUUID();
  const fill = async () => {
    await page.getByLabel("Email address").fill(email);
    await page.getByLabel("Password", { exact: true }).fill(password);
  };
  await fill();
  await byName("Create account").click();
  const path = await page.locator("code").innerText();
  const id = path.match(/[0-9a-f-]{36}\.txt$/)?.[0];
  if (!id) throw Error("Sandbox challenge unavailable");
  const token = await readFile(
    resolve(process.env.HD_INBOX ?? "../.sandbox", id),
    "utf8",
  );
  await page.getByLabel("Verification token").fill(token.trim());
  await byName("Verify and continue").click();
  await byName("Add business").click();
  await page.getByLabel("Business name").fill("नवीन स्टोअर्स");
  await page.getByLabel("Business type").fill("General store");
  await byName("Continue").click();
  await byName("Create business").click();
  await expect(page.getByText("नवीन स्टोअर्स")).toBeVisible();
  await page.getByLabel("Theme", { exact: true }).selectOption("dark");
  await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
  await noOverflow();
  await byName("Sign out").click();
  await fill();
  await byName("Sign in").click();
  await expect(page.getByText("नवीन स्टोअर्स")).toBeVisible();
  await byName("Security").click();
  await byName("Add a passkey").click();
  await expect(page.getByText("Passkey registered.")).toBeVisible();
  await byName("Sign out").click();
  await byName("Sign in with a passkey").click();
  await byName("Security").click();
  await page.getByLabel("New six-digit PIN").fill("653049");
  await byName("Set device PIN").click();
  await expect(page.getByText("Device PIN set.")).toBeVisible();
  await byName("Lock this device").click();
  await page.getByLabel("PIN", { exact: true }).fill("653049");
  await byName("Unlock").click();
  await expect(page.getByText("नवीन स्टोअर्स")).toBeVisible();
  await noOverflow();
});
