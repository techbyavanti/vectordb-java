import { describe, expect, it } from "vitest";
import { parseFieldList } from "./fields";

describe("parseFieldList", () => {
  it("splits on commas and trims the names", () => {
    expect(parseFieldList(" year, lang ,tag")).toEqual(["year", "lang", "tag"]);
  });

  it("drops empty names and repeats", () => {
    expect(parseFieldList("year,, year ,")).toEqual(["year"]);
    expect(parseFieldList("   ")).toEqual([]);
  });
});
