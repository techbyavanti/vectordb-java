import { expect, test } from "@playwright/test";
import { API_KEY, DIM, openPage, uniqueCollectionName, useApiKey, watchProblems } from "./support";

const PAGES = ["Collections", "Load", "Search", "Records", "Console", "Service"];

// At phone width (the "phone" project, 390 px), no page scrolls sideways.
test("@phone every page fits the screen width", async ({ page, request }) => {
  expect(API_KEY, "set VECTORDB_API_KEY to the key of the service under test").not.toBe("");
  const name = uniqueCollectionName();
  const headers = { "X-API-Key": API_KEY };
  const created = await request.put(`/v1/collections/${name}`, { headers, data: { dim: DIM, metric: "cosine" } });
  expect(created.ok()).toBe(true);
  try {
    let keyEntered = false;
    const checkProblems = await watchProblems(page, () => !keyEntered);
    await page.goto(`/ui/#/collections?collection=${name}`);
    await expect(page.getByRole("alert")).toBeVisible();
    keyEntered = true;
    await useApiKey(page);
    for (const title of PAGES) {
      await openPage(page, title);
      await expect(page.getByRole("link", { name: title, exact: true })).toHaveAttribute("aria-current", "page");
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
      expect(overflow, `${title} page scrolls sideways`).toBeLessThanOrEqual(0);
    }
    checkProblems();
  } finally {
    await request.delete(`/v1/collections/${name}`, { headers });
  }
});
