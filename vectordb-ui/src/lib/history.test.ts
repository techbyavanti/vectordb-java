import { describe, expect, it } from "vitest";
import { HISTORY_SIZE, addToHistory } from "./history";

describe("addToHistory", () => {
  it("puts the newest first and removes an older copy", () => {
    expect(addToHistory(["b", "a"], "a")).toEqual(["a", "b"]);
  });

  it("keeps at most HISTORY_SIZE entries and ignores empty text", () => {
    const full = Array.from({ length: HISTORY_SIZE }, (_, i) => `r${i}`);
    const next = addToHistory(full, "new");
    expect(next).toHaveLength(HISTORY_SIZE);
    expect(next[0]).toBe("new");
    expect(addToHistory(["a"], "   ")).toEqual(["a"]);
  });
});
