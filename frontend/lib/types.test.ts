import { describe, expect, it } from "vitest";
import { formatCents } from "./types";

describe("formatCents", () => {
  it("formats 9900 cents as $99.00", () => {
    expect(formatCents(9900)).toBe("$99.00");
  });
  it("formats zero", () => {
    expect(formatCents(0)).toBe("$0.00");
  });
});
