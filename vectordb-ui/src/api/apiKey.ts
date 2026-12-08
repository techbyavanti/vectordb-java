// The API key lives in sessionStorage: it is gone when the tab closes (ADR-0011 decision 3).
// Storage can be blocked (private windows, settings), so every access is guarded.

const KEY = "vectordb.apiKey";

export function readApiKey(): string {
  try {
    return sessionStorage.getItem(KEY) ?? "";
  } catch {
    return "";
  }
}

export function writeApiKey(value: string): void {
  try {
    if (value) {
      sessionStorage.setItem(KEY, value);
    } else {
      sessionStorage.removeItem(KEY);
    }
  } catch {
    // Storage is blocked: the key lasts until the page reloads.
  }
}
