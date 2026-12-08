import { describe, expect, it } from "vitest";
import { parseJsonObject, parseVector } from "./vector";

describe("parseVector", () => {
  it("reads a JSON array or separated numbers", () => {
    expect(parseVector("[1, 0.5, -2e-3]", 3)).toEqual([1, 0.5, -0.002]);
    expect(parseVector("1 2,3", 3)).toEqual([1, 2, 3]);
  });

  it("rejects text, a wrong length, and an empty vector", () => {
    expect(() => parseVector("1, x", 2)).toThrow(/numbers/);
    expect(() => parseVector("[1, 2]", 3)).toThrow(/dim 3/);
    expect(() => parseVector(" [ ] ", 3)).toThrow(/empty/);
  });
});

describe("parseJsonObject", () => {
  it("gives undefined for empty text and an object for JSON", () => {
    expect(parseJsonObject("  ", "filter")).toBeUndefined();
    expect(parseJsonObject('{"year": {"$gte": 2020}}', "filter")).toEqual({ year: { $gte: 2020 } });
  });

  it("rejects arrays and bad JSON", () => {
    expect(() => parseJsonObject("[1]", "filter")).toThrow(/filter must be a JSON object/);
    expect(() => parseJsonObject("{", "filter")).toThrow(/filter is not valid JSON/);
  });
});
