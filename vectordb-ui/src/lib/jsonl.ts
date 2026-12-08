import type { VectorRecord } from "../api/types";

/** A line of a JSON Lines file that is not a valid record. */
export interface LineError {
  line: number;
  message: string;
}

export interface ParsedRecords {
  records: VectorRecord[];
  errors: LineError[];
}

/**
 * Reads one record per line: {"id": "...", "vector": [...], "metadata": {...}, "text": "..."}.
 * Empty lines are skipped. A bad line is reported with its 1-based number; it does not stop the
 * other lines. When `dim` is given, a vector of another length is an error.
 */
export function parseJsonLines(text: string, dim?: number): ParsedRecords {
  const records: VectorRecord[] = [];
  const errors: LineError[] = [];
  const lines = text.split(/\r?\n/);
  lines.forEach((raw, index) => {
    const line = raw.trim();
    if (!line) {
      return;
    }
    const result = toRecord(line, dim);
    if (typeof result === "string") {
      errors.push({ line: index + 1, message: result });
    } else {
      records.push(result);
    }
  });
  return { records, errors };
}

function toRecord(line: string, dim: number | undefined): VectorRecord | string {
  let value: unknown;
  try {
    value = JSON.parse(line);
  } catch {
    return "not valid JSON";
  }
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return "not a JSON object";
  }
  const o = value as Record<string, unknown>;
  if (typeof o.id !== "string" || !o.id) {
    return "id must be a non-empty string";
  }
  if (!Array.isArray(o.vector) || !o.vector.every((x) => typeof x === "number" && Number.isFinite(x))) {
    return "vector must be an array of numbers";
  }
  if (dim !== undefined && o.vector.length !== dim) {
    return `vector has ${o.vector.length} numbers; the collection has dim ${dim}`;
  }
  if (o.metadata !== undefined && o.metadata !== null && (typeof o.metadata !== "object" || Array.isArray(o.metadata))) {
    return "metadata must be a JSON object";
  }
  if (o.text !== undefined && o.text !== null && typeof o.text !== "string") {
    return "text must be a string";
  }
  const record: VectorRecord = { id: o.id, vector: o.vector as number[] };
  if (o.metadata) {
    record.metadata = o.metadata as Record<string, unknown>;
  }
  if (typeof o.text === "string") {
    record.text = o.text;
  }
  return record;
}

/** Splits items into batches of at most `size` items, in order. */
export function batches<T>(items: readonly T[], size: number): T[][] {
  if (!Number.isInteger(size) || size < 1) {
    throw new RangeError("batch size must be a positive integer");
  }
  const out: T[][] = [];
  for (let i = 0; i < items.length; i += size) {
    out.push(items.slice(i, i + size));
  }
  return out;
}
