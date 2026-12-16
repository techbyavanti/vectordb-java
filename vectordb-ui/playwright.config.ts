import { defineConfig, devices } from "@playwright/test";

// The browser test of the web UI (ADR-0012). It needs a running service that serves the UI and
// requires an API key: scripts/run.sh e2e starts one, and CI runs it against the Docker image.
export default defineConfig({
  testDir: "e2e",
  // The flow steps share one collection, so they run in order in one worker.
  fullyParallel: false,
  workers: 1,
  forbidOnly: !!process.env["CI"],
  // No retries: a step that fails once is a defect to fix, not to hide.
  retries: 0,
  timeout: 60_000,
  reporter: process.env["CI"] ? [["list"], ["html", { open: "never" }]] : "list",
  use: {
    baseURL: process.env["VECTORDB_URL"] ?? "http://localhost:8080",
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
  },
  // The full Chromium build in new headless mode: unlike the headless shell, it requests the page
  // icon as a browser does, so the test sees an icon request that fails (lesson L31).
  projects: [
    { name: "desktop", use: { ...devices["Desktop Chrome"], channel: "chromium" }, grepInvert: /@phone/ },
    {
      name: "phone",
      use: { ...devices["Desktop Chrome"], channel: "chromium", viewport: { width: 390, height: 844 } },
      grep: /@phone/,
    },
  ],
});
