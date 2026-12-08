import { describe, expect, it } from "vitest";
import { batches, parseJsonLines } from "./jsonl";

describe("parseJsonLines", () => {
  it("reads records and skips empty lines", () => {
    const text = '{"id":"a","vector":[1,0],"metadata":{"y":1},"text":"red"}\n\n{"id":"b","vector":[0,1]}\r\n';
    const r = parseJsonLines(text, 2);
    expect(r.errors).toEqual([]);
    expect(r.records).toEqual([
      { id: "a", vector: [1, 0], metadata: { y: 1 }, text: "red" },
      { id: "b", vector: [0, 1] },
    ]);
  });

  it("reports each bad line with its number and keeps the good lines", () => {
    const text = ['{"id":"a","vector":[1]}', "not json", '{"id":"","vector":[1]}', '{"id":"c","vector":[1,2]}', '{"id":"d","vector":["x"]}', '[1]', '{"id":"e","vector":[1],"metadata":[]}'].join("\n");
    const r = parseJsonLines(text, 1);
    expect(r.records.map((x) => x.id)).toEqual(["a"]);
    expect(r.errors.map((e) => e.line)).toEqual([2, 3, 4, 5, 6, 7]);
    expect(r.errors[2]!.message).toContain("dim 1");
  });
});

describe("batches", () => {
  it("splits in order with a short last batch", () => {
    expect(batches([1, 2, 3, 4, 5], 2)).toEqual([[1, 2], [3, 4], [5]]);
    expect(batches([], 3)).toEqual([]);
  });

  it("rejects a size below 1", () => {
    expect(() => batches([1], 0)).toThrow(RangeError);
  });
});
