import { describe, expect, it } from "vitest";
import { formatConsoleRequest, parseConsoleRequest } from "./consoleRequest";

describe("parseConsoleRequest", () => {
  it("reads a request without a body", () => {
    expect(parseConsoleRequest("get /v1/collections")).toEqual({ method: "GET", path: "/v1/collections" });
  });

  it("reads a JSON body on the next lines", () => {
    const r = parseConsoleRequest('POST /v1/collections/docs/search\n{\n  "mode": "keyword",\n  "text": "apple"\n}');
    expect(r).toEqual({ method: "POST", path: "/v1/collections/docs/search", body: { mode: "keyword", text: "apple" } });
  });

  it("adds a missing leading slash", () => {
    expect(parseConsoleRequest("GET actuator/info").path).toBe("/actuator/info");
  });

  it("rejects other methods, other paths, and bad JSON", () => {
    expect(() => parseConsoleRequest("PATCH /v1/collections")).toThrow(/method/);
    expect(() => parseConsoleRequest("GET https://example.com/v1/")).toThrow(/path/);
    expect(() => parseConsoleRequest("GET /v2/x")).toThrow(/path/);
    expect(() => parseConsoleRequest("POST /v1/x\n{bad")).toThrow(/JSON/);
    expect(() => parseConsoleRequest("")).toThrow(/first line/);
  });

  it("formats a request that parses back to itself", () => {
    const r = { method: "PUT", path: "/v1/collections/c", body: { dim: 3, metric: "cosine" } };
    expect(parseConsoleRequest(formatConsoleRequest(r))).toEqual(r);
  });
});
