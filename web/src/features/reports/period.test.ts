import { expect, it } from "vitest";
import { period } from "./period";
it("keeps both dates in the Indian reporting year", () => {
  expect(period({ from: "2025-04-01", to: "2026-03-31" })).toBe(
    "1 Apr 2025 to 31 Mar 2026",
  );
});
it("does not show a sentinel year or repeat single dates", () => {
  expect(period({ from: "0001-01-01", to: "2026-01-21" })).toBe(
    "Beginning to 21 Jan 2026",
  );
  expect(period({ from: "2026-01-21", to: "2026-01-21" })).toBe("21 Jan 2026");
});
