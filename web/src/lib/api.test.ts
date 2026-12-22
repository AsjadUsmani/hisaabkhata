import { describe, it, expect } from "vitest";
import { command, explain, ApiError } from "./api";

describe("request boundary", () => {
  it("generates unique keys and retains a supplied key for a retry", () => {
    const first = command().header["Idempotency-Key"];
    expect(first).not.toBe(command().header["Idempotency-Key"]);
    expect(command(first).header["Idempotency-Key"]).toBe(first);
  });
  it("never renders a raw provider error", () => {
    expect(explain(new Error("secret"))).not.toContain("secret");
    expect(explain(new ApiError(429, "RATE_LIMITED"))).toMatch(/wait/);
  });
});
