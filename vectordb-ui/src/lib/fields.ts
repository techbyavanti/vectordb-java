// The metadata fields to index, typed as one line: names separated by commas (ADR-0004 decision 7).

/** The field names in `text`, trimmed, without empty names and repeats, in the typed order. */
export function parseFieldList(text: string): string[] {
  const names = text
    .split(",")
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
  return [...new Set(names)];
}
