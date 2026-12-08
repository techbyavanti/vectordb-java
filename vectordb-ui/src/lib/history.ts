/**
 * The last console requests, newest first, kept in the browser (localStorage). Only the request
 * text is kept, never the API key. Storage can be blocked, so every access is guarded.
 */
export const HISTORY_SIZE = 50;
const KEY = "vectordb.consoleHistory";

/** Adds `entry` at the front, removes an older copy of it, and keeps HISTORY_SIZE entries. */
export function addToHistory(history: readonly string[], entry: string): string[] {
  const text = entry.trim();
  if (!text) {
    return [...history];
  }
  return [text, ...history.filter((h) => h !== text)].slice(0, HISTORY_SIZE);
}

export function loadHistory(): string[] {
  try {
    const value: unknown = JSON.parse(localStorage.getItem(KEY) ?? "[]");
    return Array.isArray(value) ? value.filter((v): v is string => typeof v === "string") : [];
  } catch {
    return [];
  }
}

export function saveHistory(history: readonly string[]): void {
  try {
    localStorage.setItem(KEY, JSON.stringify(history));
  } catch {
    // Storage is blocked: the history lasts until the page reloads.
  }
}
