import { describe, expect, it } from "vitest";
import { back, currentAfter, FIRST_PAGE, forward, pageNumber } from "./pager";

describe("pager", () => {
  it("starts on page 1 with no after value", () => {
    expect(pageNumber(FIRST_PAGE)).toBe(1);
    expect(currentAfter(FIRST_PAGE)).toBeUndefined();
  });

  it("goes forward with the next value and back to the earlier page", () => {
    const two = forward(FIRST_PAGE, "id-20");
    const three = forward(two, "id-40");
    expect(currentAfter(three)).toBe("id-40");
    expect(pageNumber(three)).toBe(3);
    expect(currentAfter(back(three))).toBe("id-20");
    expect(currentAfter(back(two))).toBeUndefined();
  });

  it("stays on the first page when it goes back from it", () => {
    expect(back(FIRST_PAGE)).toEqual(FIRST_PAGE);
  });
});
