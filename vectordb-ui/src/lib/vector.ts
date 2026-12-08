/**
 * Reads a pasted vector: a JSON array ("[0.1, 0.2]") or numbers separated by commas or spaces.
 *
 * @throws Error with a message for the user when a value is not a finite number, or when the
 *     length is not `dim`
 */
export function parseVector(text: string, dim: number): number[] {
  const inner = text.trim().replace(/^\[/, "").replace(/\]$/, "").trim();
  if (!inner) {
    throw new Error("the vector is empty");
  }
  const values = inner.split(/[\s,]+/).filter(Boolean).map(Number);
  if (values.some((v) => !Number.isFinite(v))) {
    throw new Error("the vector must contain only numbers");
  }
  if (values.length !== dim) {
    throw new Error(`the vector has ${values.length} numbers; the collection has dim ${dim}`);
  }
  return values;
}

/** Reads an optional JSON object (a filter); empty text gives undefined. */
export function parseJsonObject(text: string, what: string): Record<string, unknown> | undefined {
  if (!text.trim()) {
    return undefined;
  }
  let value: unknown;
  try {
    value = JSON.parse(text);
  } catch (e) {
    throw new Error(`${what} is not valid JSON: ${(e as Error).message}`);
  }
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    throw new Error(`${what} must be a JSON object`);
  }
  return value as Record<string, unknown>;
}
