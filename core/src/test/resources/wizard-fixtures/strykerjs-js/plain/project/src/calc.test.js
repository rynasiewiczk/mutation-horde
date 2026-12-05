import { expect, test } from "vitest";
import { add, isPositive } from "./calc.js";

test("add", () => {
  expect(add(1, 2)).toBe(3);
});

test("isPositive", () => {
  expect(isPositive(1)).toBe(true);
});
