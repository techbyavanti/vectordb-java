import { expect, test } from "@playwright/test";
import {
  API_KEY,
  APPLE_ID,
  DIM,
  openPage,
  RECORD_COUNT,
  recordsJsonLines,
  uniqueCollectionName,
  useApiKey,
  watchProblems,
} from "./support";

// The flow of lesson L31, as a user does it: key, create, load, search, browse, delete.
test("a user creates, loads, searches, browses, and deletes a collection", async ({ page }) => {
  expect(API_KEY, "set VECTORDB_API_KEY to the key of the service under test").not.toBe("");
  const name = uniqueCollectionName();
  let keyEntered = false;
  const checkProblems = await watchProblems(page, () => !keyEntered);
  const results = page.getByRole("heading", { name: /results in/ });
  // Row 0 is the table header.
  const firstRow = page.getByRole("row").nth(1);
  const idCells = page.getByRole("cell", { name: /^doc-\d\d$/ });

  await test.step("the service asks for the API key", async () => {
    await page.goto("/ui/");
    await expect(page.getByRole("alert")).toHaveText("The service needs an API key: enter it at the top right.");
    keyEntered = true;
    await useApiKey(page);
    await expect(page.getByRole("alert")).toHaveCount(0);
  });

  await test.step("create a collection with an indexed field", async () => {
    await page.getByLabel("Name").fill(name);
    await page.getByLabel("Dim").fill(String(DIM));
    await page.getByLabel("Indexed fields (optional)").fill("year");
    await page.getByRole("button", { name: "Create" }).click();
    const row = page.getByRole("row").filter({ hasText: name });
    await expect(row).toHaveClass("selected");
    await expect(row.getByRole("cell")).toHaveText([name, String(DIM), "cosine", "float32", "year", "0"]);
  });

  await test.step("load records from a JSON Lines file", async () => {
    await openPage(page, "Load");
    await page.locator('input[type="file"]').setInputFiles({
      name: "records.jsonl",
      mimeType: "application/json",
      buffer: Buffer.from(recordsJsonLines()),
    });
    await expect(page.getByText(`records.jsonl: ${RECORD_COUNT} valid records`)).toBeVisible();
    await page.getByRole("button", { name: `Upload ${RECORD_COUNT} records` }).click();
    await expect(page.getByText(`${RECORD_COUNT} / ${RECORD_COUNT}`)).toBeVisible();
  });

  await test.step("keyword search finds the record with the word", async () => {
    await openPage(page, "Search");
    await page.getByLabel("Text").fill("apple");
    await page.getByRole("button", { name: "Search" }).click();
    await expect(results).toHaveText(/^1 results in/);
    await expect(firstRow.getByRole("cell").nth(1)).toHaveText(APPLE_ID);
  });

  await test.step("more like this returns the same record first, with score 1", async () => {
    await firstRow.getByRole("button", { name: "More like this" }).click();
    await expect(page.getByRole("radio", { name: "vector" })).toBeChecked();
    await expect(results).toHaveText(/^10 results in/);
    await expect(firstRow.getByRole("cell").nth(1)).toHaveText(APPLE_ID);
    await expect(firstRow.getByRole("cell").nth(2)).toHaveText("1.0000");
  });

  await test.step("a filter on the indexed field keeps only the matching records", async () => {
    await page.getByLabel("Filter (JSON, optional)").fill('{"year": {"$gte": 2020}}');
    await page.getByRole("button", { name: "Search" }).click();
    await expect(results).toHaveText(/^5 results in/);
    const ids = await idCells.allTextContents();
    expect([...ids].sort()).toEqual(["doc-20", "doc-21", "doc-22", "doc-23", "doc-24"]);
  });

  await test.step("a filter that is not JSON shows an error and sends no request", async () => {
    await page.getByLabel("Filter (JSON, optional)").fill("{year");
    await page.getByRole("button", { name: "Search" }).click();
    await expect(page.getByRole("alert")).toContainText("the filter is not valid JSON");
  });

  await test.step("browse the records page by page in ID order", async () => {
    await openPage(page, "Records");
    await page.getByLabel("Records per page").fill("10");
    await page.getByRole("button", { name: "List" }).click();
    const ids = idCells;
    await expect(ids.first()).toHaveText("doc-00");
    await expect(ids).toHaveCount(10);
    await page.getByRole("button", { name: "Next" }).click();
    await expect(page.getByText("Page 2")).toBeVisible();
    await expect(ids.first()).toHaveText("doc-10");
    await page.getByRole("button", { name: "Next" }).click();
    await expect(ids).toHaveCount(5);
    await expect(page.getByRole("button", { name: "Next" })).toBeDisabled();
    await page.getByRole("button", { name: "Previous" }).click();
    await expect(page.getByText("Page 2")).toBeVisible();
  });

  await test.step("open a record and delete it", async () => {
    await page.getByRole("button", { name: "doc-12", exact: true }).click();
    await expect(page.getByRole("heading", { name: "Record doc-12" })).toBeVisible();
    await expect(page.getByRole("paragraph").filter({ hasText: "note number 12 about pears" })).toBeVisible();
    page.once("dialog", (dialog) => void dialog.accept());
    await page.getByRole("button", { name: "Delete" }).click();
    await expect(page.getByText("Record doc-12 deleted.")).toBeVisible();
    await expect(page.getByRole("button", { name: "doc-12", exact: true })).toHaveCount(0);
  });

  await test.step("delete the collection", async () => {
    await openPage(page, "Collections");
    const row = page.getByRole("row").filter({ hasText: name });
    await expect(row.getByRole("cell").last()).toHaveText(String(RECORD_COUNT - 1));
    const remove = page.getByRole("button", { name: "Delete" });
    await expect(remove).toBeDisabled();
    await page.getByPlaceholder(name, { exact: true }).fill(name);
    await remove.click();
    await expect(row).toHaveCount(0);
  });

  checkProblems();
});
