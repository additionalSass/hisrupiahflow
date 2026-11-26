import test from "node:test";
import assert from "node:assert/strict";
import { maximum, rupiah, validAmount } from "../src/money.mjs";
test("caps use available and remaining allowance", () => {
  assert.equal(
    maximum({ available: "3250000", remaining_daily: "9000000" }),
    3250000n,
  );
  assert.equal(
    maximum({ available: "10000000", remaining_daily: "250" }),
    250n,
  );
});
test("one rupiah over, decimals, zero and exponents are rejected", () => {
  for (const x of ["0", "-1", "1.01", "01", "1e3", "1001", "1,000"])
    assert.equal(validAmount(x, 1000n), false);
  assert.equal(validAmount("1000", 1000n), true);
});
test("format exact integers above JS Number precision", () =>
  assert.equal(rupiah("9007199254740993"), "Rp9.007.199.254.740.993"));
