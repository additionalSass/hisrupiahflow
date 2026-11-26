import {expect} from "../../web/node_modules/@playwright/test/index.mjs";
import {readFileSync} from "node:fs";
import {randomUUID} from "node:crypto";
const env = Object.fromEntries(
  readFileSync(new URL("../../.env", import.meta.url), "utf8")
    .trim()
    .split(/\r?\n/)
    .map((l) => [l.slice(0, l.indexOf("=")), l.slice(l.indexOf("=") + 1)]),
);
const origin = env.PUBLIC_ORIGIN,
  mail = process.env.MAILPIT_URL || "http://localhost:8025";
async function get(p, path) {
  const r = await p.request.get(origin + "/api/v1" + path);
  if (!r.ok()) throw Error(path + " " + r.status() + " " + (await r.text()));
  return r.json();
}
async function post(p, path, data = {}, key = randomUUID()) {
  const s = await get(p, "/session");
  return p.request.post(origin + "/api/v1" + path, {
    data,
    headers: { "X-CSRF-TOKEN": s.csrf, "Idempotency-Key": key },
  });
}
async function ok(p, path, data = {}, key) {
  const r = await post(p, path, data, key);
  if (!r.ok()) throw Error(path + " " + r.status() + " " + (await r.text()));
  return r.json();
}
async function code(page, who, id) {
  let found = "";
  await expect
    .poll(
      async () => {
        const list = await (
          await page.request.get(mail + "/api/v1/search", {
            params: { query: "to:" + who + "@example.test" },
          })
        ).json();
        for (const m of list.messages.slice(0, 12)) {
          const d = await (
            await page.request.get(mail + "/api/v1/message/" + m.ID)
          ).json();
          if (d.Text.includes(id)) {
            found = d.Text.match(/code is (\d{8})/)[1];
            return true;
          }
        }
        return false;
      },
      { timeout: 15000 },
    )
    .toBe(true);
  return found;
}
async function uiCode(page, who) {
  const received = page.waitForResponse(
    (r) =>
      r.url().endsWith("/mfa/challenges") && r.request().method() === "POST",
  );
  await page.getByRole("button", { name: "Send code", exact: true }).click();
  const res = await received;
  expect(res.ok(), await res.text()).toBeTruthy();
  const { id } = await res.json();
  await page.getByLabel("Verification code").fill(await code(page, who, id));
  await page.getByRole("button", { name: "Verify code", exact: true }).click();
}
async function login(browser, who) {
  const ctx = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await ctx.newPage();
  await page.goto(origin);
  await page.getByRole("link", { name: /Sign in to wallet/ }).click();
  await page.locator("#username").fill(who);
  await page.locator("#password").fill(env.DEMO_PASSWORD);
  await page.locator("#kc-login").click();
  await uiCode(page, who);
  await expect(
    page.getByRole("heading", { name: "Wallet overview" }),
  ).toBeVisible();
  return page;
}
async function step(p, who, id) {
  const challenge = await ok(p, "/mfa/challenges", {
    purpose: "ACTION",
    intent: id,
  });
  await ok(p, "/mfa/challenges/" + challenge.id + "/verify", {
    code: await code(p, who, challenge.id),
  });
}
async function balance(p, val, held = "0") {
  await expect
    .poll(
      async () => {
        const w = await get(p, "/me/wallet");
        return [w.available, w.held];
      },
      { timeout: 25000 },
    )
    .toEqual([val, held]);
}
async function nav(p, name) {
  await p.locator("nav").getByRole("button", { name, exact: true }).click();
}
async function payout(p, value, scenario) {
  const v = await ok(p, "/payout-intents", {
    amount: value,
    currency: "IDR",
    beneficiary: "OWN-MOCK-IDR",
    scenario,
  });
  await step(p, "johnny", v.id);
  await ok(p, "/payout-intents/" + v.id + "/confirm");
  return v.id;
}

export {login,get,post,ok,step,balance,nav,payout,uiCode,origin};
