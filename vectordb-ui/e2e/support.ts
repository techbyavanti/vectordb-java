import { expect } from "@playwright/test";
import type { Page } from "@playwright/test";

/** The API key of the service under test (scripts/run.sh e2e and CI set it). */
export const API_KEY = process.env["VECTORDB_API_KEY"] ?? "";

export const DIM = 4;
export const RECORD_COUNT = 25;
/** The one record whose text contains "apple". */
export const APPLE_ID = "doc-07";

/**
 * The test records as JSON Lines: doc-00 to doc-24, each with a different unit vector, a year
 * from 2000 to 2024, and a text. Only APPLE_ID has the word "apple".
 */
export function recordsJsonLines(): string {
  const lines: string[] = [];
  for (let i = 0; i < RECORD_COUNT; i++) {
    const id = `doc-${String(i).padStart(2, "0")}`;
    const angle = (i * Math.PI) / RECORD_COUNT;
    const vector = [Math.cos(angle), Math.sin(angle), (i % 5) / 10, 1 / (i + 1)];
    const text = id === APPLE_ID ? "a red apple on the table" : `note number ${i} about pears`;
    lines.push(JSON.stringify({ id, vector, metadata: { year: 2000 + i }, text }));
  }
  return lines.join("\n");
}

/** A collection name that no earlier run used. */
export function uniqueCollectionName(): string {
  return `e2e-${Date.now().toString(36)}`;
}

/**
 * Records the problems that a user does not see in a passing test: failed requests (status 400 or
 * more, or no response), uncaught page errors, and console errors. A request is expected to fail
 * only while `allowUnauthorized` returns true, and then only with 401 on the API.
 *
 * The requests come from the Chrome DevTools Protocol, because the browser fetches the page icon
 * outside the page, and Playwright's own request events do not show it (lesson L34).
 */
export async function watchProblems(page: Page, allowUnauthorized: () => boolean): Promise<() => void> {
  const problems: string[] = [];
  const cdp = await page.context().newCDPSession(page);
  await cdp.send("Network.enable");
  cdp.on("Network.responseReceived", ({ response }) => {
    const path = new URL(response.url).pathname;
    const expected = response.status === 401 && path.startsWith("/v1/") && allowUnauthorized();
    if (response.status >= 400 && !expected) {
      problems.push(`${response.status} ${path}`);
    }
  });
  cdp.on("Network.loadingFailed", ({ errorText, canceled }) => {
    if (!canceled) {
      problems.push(`failed request: ${errorText}`);
    }
  });
  page.on("pageerror", (error) => problems.push(`page error: ${error.message}`));
  page.on("console", (message) => {
    // A failed response also logs "Failed to load resource"; the response check covers it.
    if (message.type() === "error" && !message.text().startsWith("Failed to load resource")) {
      problems.push(`console error: ${message.text()}`);
    }
  });
  return () => expect(problems, "failed requests and errors in the browser").toEqual([]);
}

/** Opens a page of the UI with the menu. */
export async function openPage(page: Page, title: string): Promise<void> {
  await page.getByRole("navigation", { name: "Pages" }).getByRole("link", { name: title, exact: true }).click();
}

/** Types the API key and waits until the collection list loads with it. */
export async function useApiKey(page: Page): Promise<void> {
  const loaded = page.waitForResponse((r) => new URL(r.url()).pathname === "/v1/collections" && r.ok());
  await page.getByLabel("API key").fill(API_KEY);
  await page.getByRole("button", { name: "Use key" }).click();
  await loaded;
}
