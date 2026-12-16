// Request and response bodies of the HTTP API (ADR-0009).

export type Metric = "cosine" | "dot" | "l2";
export type Storage = "float32" | "int8";
export type SearchMode = "vector" | "keyword" | "hybrid";

export const METRICS: readonly Metric[] = ["cosine", "dot", "l2"];
export const STORAGES: readonly Storage[] = ["float32", "int8"];

export type Metadata = Record<string, unknown>;

export interface Collection {
  name: string;
  dim: number;
  metric: string;
  storage: string;
  records: number;
  /** Metadata fields with an index for filters (ADR-0004 decision 7). */
  indexedFields?: string[];
}

export interface VectorRecord {
  id: string;
  vector: number[];
  metadata?: Metadata | null;
  text?: string | null;
}

export interface ScrollRequest {
  after?: string;
  limit?: number;
  filter?: Metadata;
  withVectors?: boolean;
}

/** One page of records in ID order; `next` is the `after` value of the next page. */
export interface ScrollPage {
  records: { id: string; vector?: number[] | null; metadata: Metadata; text?: string | null }[];
  next?: string | null;
}

export interface Fusion {
  rrfK?: number;
  candidateK?: number;
  vectorWeight?: number;
  keywordWeight?: number;
}

export interface SearchRequest {
  mode: SearchMode;
  vector?: number[];
  text?: string;
  k?: number;
  filter?: Metadata;
  fusion?: Fusion;
}

export interface Hit {
  id: string;
  score: number;
  metadata: Metadata;
}

/** RFC 9457 Problem Details with the service's extension fields. */
export interface Problem {
  title?: string;
  status?: number;
  detail?: string;
  code?: string;
  errors?: { field: string; message: string }[];
}

/** The service part of /actuator/info (ADR-0011). */
export interface ServiceInfo {
  build?: { version?: string };
  vectordb?: {
    durability: string;
    authentication: boolean;
    ui: boolean;
    limits: { maxRequestBytes: number; maxBatch: number; maxK: number };
  };
}
