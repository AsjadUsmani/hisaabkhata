import { describe, it, expect } from "vitest";
import { rupees, paise, indiaDay } from "./money";
describe("counter amounts", () => {
  it("preserves 64-bit paise and formats Indian grouping", () => {
    expect(rupees("12500000")).toBe("₹1,25,000");
    expect(rupees("-5")).toBe("−₹0.05");
    expect(paise("92233720368547758.07")).toBe("9223372036854775807");
    expect(paise("92233720368547758.08")).toBeUndefined();
    expect(paise("17.2")).toBe("1720");
  });
  it("rejects imprecise or ambiguous inputs", () => {
    for (const input of ["1.003", "5e6", "1,203", "-5", "2.1.0", ""])
      expect(paise(input)).toBeUndefined();
  });
  it("starts the business day at midnight in India", () => {
    expect(indiaDay(new Date("2026-03-31T18:29:59Z"))).toBe("2026-03-31");
    expect(indiaDay(new Date("2026-03-31T18:30:00Z"))).toBe("2026-04-01");
  });
});
