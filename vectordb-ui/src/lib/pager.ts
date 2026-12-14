// Keyset paging for the Records page: the service returns `next`, the `after` value of the next
// page (ADR-0009). To go back, the page keeps the `after` value of each page it has shown.

/** The `after` values of the shown pages; the first page has none (null). */
export type Cursors = readonly (string | null)[];

export const FIRST_PAGE: Cursors = [null];

/** The cursors after a move to the next page, which starts after `next`. */
export function forward(cursors: Cursors, next: string): Cursors {
  return [...cursors, next];
}

/** The cursors after a move to the previous page; the first page stays the first page. */
export function back(cursors: Cursors): Cursors {
  return cursors.length > 1 ? cursors.slice(0, -1) : FIRST_PAGE;
}

/** The `after` value of the current page, or undefined for the first page. */
export function currentAfter(cursors: Cursors): string | undefined {
  return cursors[cursors.length - 1] ?? undefined;
}

/** The page number, from 1. */
export function pageNumber(cursors: Cursors): number {
  return cursors.length;
}
