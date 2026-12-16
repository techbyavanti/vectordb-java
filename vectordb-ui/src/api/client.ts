import type {
  Collection,
  Hit,
  Metric,
  Problem,
  ScrollPage,
  ScrollRequest,
  SearchRequest,
  ServiceInfo,
  Storage,
  VectorRecord,
} from "./types";

/** An HTTP error with the Problem Details body of the service, when it sent one. */
export class ApiError extends Error {
  readonly status: number;
  readonly problem: Problem;

  constructor(status: number, problem: Problem) {
    super(describe(status, problem));
    this.status = status;
    this.problem = problem;
  }
}

function describe(status: number, p: Problem): string {
  const fields = (p.errors ?? []).map((e) => `${e.field}: ${e.message}`).join("; ");
  const main = p.detail ?? p.title ?? `HTTP ${status}`;
  return [p.code ? `${p.code}: ${main}` : main, fields].filter(Boolean).join(" — ");
}

/** The raw result of a request, for the console. */
export interface RawResponse {
  status: number;
  millis: number;
  body: unknown;
}

/**
 * Calls the service on the same origin (ADR-0011). Every call sends the API key, when one is set.
 * Methods throw ApiError for a response that is not 2xx.
 */
export class Client {
  private readonly apiKey: () => string;

  constructor(apiKey: () => string) {
    this.apiKey = apiKey;
  }

  /** Sends any request and returns status, time, and parsed body, also for errors. */
  async raw(method: string, path: string, body?: unknown): Promise<RawResponse> {
    const start = performance.now();
    const response = await fetch(path, this.init(method, body));
    const text = await response.text();
    return {
      status: response.status,
      millis: performance.now() - start,
      body: parse(text),
    };
  }

  private init(method: string, body: unknown): RequestInit {
    const headers: Record<string, string> = { Accept: "application/json" };
    const key = this.apiKey();
    if (key) {
      headers["X-API-Key"] = key;
    }
    if (body === undefined) {
      return { method, headers };
    }
    headers["Content-Type"] = "application/json";
    return { method, headers, body: JSON.stringify(body) };
  }

  private async call<T>(method: string, path: string, body?: unknown): Promise<T> {
    const r = await this.raw(method, path, body);
    if (r.status < 200 || r.status > 299) {
      throw new ApiError(r.status, isObject(r.body) ? (r.body as Problem) : {});
    }
    return r.body as T;
  }

  async collections(): Promise<Collection[]> {
    const r = await this.call<{ collections: Collection[] }>("GET", "/v1/collections");
    return r.collections;
  }

  collection(name: string): Promise<Collection> {
    return this.call("GET", `/v1/collections/${enc(name)}`);
  }

  createCollection(
    name: string,
    dim: number,
    metric: Metric,
    storage: Storage,
    indexedFields: string[],
  ): Promise<Collection> {
    return this.call("PUT", `/v1/collections/${enc(name)}`, { dim, metric, storage, indexedFields });
  }

  deleteCollection(name: string): Promise<unknown> {
    return this.call("DELETE", `/v1/collections/${enc(name)}`);
  }

  flush(name: string): Promise<unknown> {
    return this.call("POST", `/v1/collections/${enc(name)}/flush`);
  }

  compact(name: string): Promise<unknown> {
    return this.call("POST", `/v1/collections/${enc(name)}/compact`);
  }

  upsert(name: string, records: VectorRecord[]): Promise<unknown> {
    return this.call("PUT", `/v1/collections/${enc(name)}/records`, { records });
  }

  record(name: string, id: string): Promise<VectorRecord> {
    return this.call("GET", `/v1/collections/${enc(name)}/records/${enc(id)}`);
  }

  scroll(name: string, request: ScrollRequest): Promise<ScrollPage> {
    return this.call("POST", `/v1/collections/${enc(name)}/records/scroll`, request);
  }

  deleteRecords(name: string, ids: string[]): Promise<unknown> {
    return this.call("POST", `/v1/collections/${enc(name)}/records/delete`, { ids });
  }

  async search(name: string, request: SearchRequest): Promise<Hit[]> {
    const r = await this.call<{ hits: Hit[] }>("POST", `/v1/collections/${enc(name)}/search`, request);
    return r.hits;
  }

  info(): Promise<ServiceInfo> {
    return this.call("GET", "/actuator/info");
  }

  health(): Promise<{ status: string }> {
    return this.call("GET", "/actuator/health");
  }
}

function enc(segment: string): string {
  return encodeURIComponent(segment);
}

function parse(text: string): unknown {
  if (!text) {
    return null;
  }
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

function isObject(v: unknown): boolean {
  return typeof v === "object" && v !== null && !Array.isArray(v);
}
