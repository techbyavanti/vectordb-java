/** A request typed in the console, in the Kibana Console syntax (ADR-0011). */
export interface ConsoleRequest {
  method: string;
  path: string;
  body?: unknown;
}

export const CONSOLE_METHODS = ["GET", "PUT", "POST", "DELETE"] as const;
const ALLOWED_PREFIXES = ["/v1/", "/actuator/"];

/**
 * Parses "METHOD /path" on the first line and an optional JSON body on the next lines. The path
 * must start with /v1/ or /actuator/, so the console sends requests only to the service API.
 *
 * @throws Error with a message for the user when the text is not a valid request
 */
export function parseConsoleRequest(text: string): ConsoleRequest {
  const trimmed = text.trim();
  const newline = trimmed.indexOf("\n");
  const first = (newline < 0 ? trimmed : trimmed.slice(0, newline)).trim();
  const rest = newline < 0 ? "" : trimmed.slice(newline + 1).trim();
  const match = /^([A-Za-z]+)\s+(\S+)$/.exec(first);
  if (!match) {
    throw new Error('the first line must be "METHOD /path", for example: GET /v1/collections');
  }
  const method = match[1]!.toUpperCase();
  if (!(CONSOLE_METHODS as readonly string[]).includes(method)) {
    throw new Error(`method must be one of ${CONSOLE_METHODS.join(", ")}`);
  }
  const path = match[2]!.startsWith("/") ? match[2]! : `/${match[2]!}`;
  if (!ALLOWED_PREFIXES.some((p) => path.startsWith(p) || `${path}/` === p)) {
    throw new Error("the path must start with /v1/ or /actuator/");
  }
  if (!rest) {
    return { method, path };
  }
  try {
    return { method, path, body: JSON.parse(rest) };
  } catch (e) {
    throw new Error(`the body is not valid JSON: ${(e as Error).message}`);
  }
}

/** The console text of a request: the inverse of parseConsoleRequest. */
export function formatConsoleRequest(r: ConsoleRequest): string {
  const head = `${r.method} ${r.path}`;
  return r.body === undefined ? head : `${head}\n${JSON.stringify(r.body, null, 2)}`;
}
