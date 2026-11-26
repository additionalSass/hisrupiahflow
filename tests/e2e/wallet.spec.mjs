import {
  test,
  expect,
  chromium,
} from "../../web/node_modules/@playwright/test/index.mjs";
import { writeFileSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createHash } from "node:crypto";
import {login,get,post,ok,step,balance,nav,payout,uiCode,origin} from "./support.mjs";
test("two wallets, both transfer methods, independent bank settlement and scoped journals", async ({
  browser,
}) => {
  const johnny = await login(browser, "johnny");
  const sari = await login(browser, "sari");
  await balance(johnny, "0");
  const sw = await get(sari, "/me/wallet");
  const jw = await get(johnny, "/me/wallet");
  await nav(johnny, "Top up");
  await johnny.getByLabel("Amount (IDR)", { exact: true }).fill("10000000");
  await johnny.getByLabel("Bank scenario").selectOption("DUPLICATE");
  await johnny.getByRole("button", { name: "Create top-up QR" }).click();
  await johnny.getByRole("button", { name: "Pay in Mock Bank" }).click();
  await balance(johnny, "10000000");
  await nav(johnny, "Send");
  await johnny.getByLabel("Recipient account number").fill(sw.number);
  await johnny.getByRole("button", { name: "Find recipient" }).click();
  await johnny.getByLabel("Amount (IDR)", { exact: true }).fill("1250000");
  await johnny.getByRole("button", { name: "Review payment" }).click();
  await johnny.getByRole("button", { name: "Confirm payment" }).click();
  await balance(sari, "1250000");
  const first = (await get(sari, "/me/activity")).find(
    (x) => x.kind === "P2P",
  ).id;
  const qr = await sari.request.get(origin + "/api/v1/me/receive-qr.png");
  await expect(qr).toBeOK();
  expect(qr.headers()["content-type"]).toContain("image/png");
  const image = await qr.body();
  expect(image.subarray(0, 8).toString("hex"), "PNG signature").toBe("89504e470d0a1a0a");
  johnny.on("console", (message) => {
    if (message.text().startsWith("Saved QR upload failed:")) {
      console.error(message.text());
    }
  });
  await nav(johnny, "Send");
  await johnny.getByRole("button", { name: "Scan QR", exact: true }).click();
  await johnny
    .getByLabel("QR image")
    .setInputFiles({
      name: "sari-qr.png",
      mimeType: "image/png",
      buffer: image,
    });
  const sendForm = johnny.getByRole("main");
  const recipient = sendForm.getByText("Sari Putri", { exact: true });
  const uploadError = sendForm.getByRole("alert");
  await expect(recipient.or(uploadError).first()).toBeVisible({ timeout: 10000 });
  if (await uploadError.isVisible()) {
    throw new Error("Saved QR upload: " + (await uploadError.innerText()));
  }
  await expect(recipient).toBeVisible();
  await johnny.getByLabel("Amount (IDR)", { exact: true }).fill("2000000");
  await johnny.getByRole("button", { name: "Review payment" }).click();
  await uiCode(johnny, "johnny");
  await johnny.getByRole("button", { name: "Confirm payment" }).click();
  await balance(johnny, "6750000");
  await balance(sari, "3250000");
  await nav(sari, "Send");
  await sari.getByLabel("Recipient account number").fill(jw.number);
  await sari.getByRole("button", { name: "Find recipient" }).click();
  await sari.getByLabel("Amount (IDR)", { exact: true }).fill("3250001");
  await expect(
    sari.getByRole("button", { name: "Review payment" }),
  ).toBeDisabled();
  const resolution = await ok(sari, "/recipients/resolve", {
    number: jw.number,
  });
  const tooMuch = await ok(sari, "/transfer-intents", {
    handle: resolution.handle,
    amount: "3250001",
    currency: "IDR",
  });
  expect(
    (await post(sari, "/transfer-intents/" + tooMuch.id + "/confirm")).status(),
  ).toBe(409);
  const failed = await payout(johnny, "2500000", "FAIL");
  await expect
    .poll(async () => (await get(johnny, "/transactions/" + failed)).state)
    .toBe("RELEASED");
  await balance(johnny, "6750000");
  const paid = await payout(johnny, "1500000", "DELAY");
  await balance(johnny, "5250000", "1500000");
  await expect
    .poll(async () => (await get(johnny, "/transactions/" + paid)).state, {
      timeout: 30000,
    })
    .toBe("PAID");
  const refund = await ok(sari, "/transfers/" + first + "/refund-intents");
  await step(sari, "sari", refund.id);
  await ok(sari, "/refund-intents/" + refund.id + "/confirm");
  await balance(johnny, "6500000");
  await balance(sari, "2000000");
  const budi = await login(browser, "budi");
  expect(
    (
      await budi.request.get(
        origin + "/api/v1/transactions/" + first + "/receipt",
      )
    ).status(),
  ).toBe(404);
  expect(
    (await budi.request.get(origin + "/api/v1/admin/journals")).status(),
  ).toBe(403);
  expect((await get(budi, "/me/activity")).length).toBe(0);
  const normalLines = await get(johnny, "/me/ledger-lines");
  expect(normalLines.every((l) => l.wallet_id === jw.id)).toBeTruthy();
  const admin = await login(browser, "admin");
  const journals = await get(admin, "/admin/journals?payment=" + first);
  const lines = await get(admin, "/admin/journals/" + journals[0].id);
  expect(lines.map((l) => l.side).sort()).toEqual(["C", "D"]);
  const day = new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Jakarta",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(new Date());
  const clean = await ok(admin, "/admin/reconciliation-runs", { day });
  expect(clean.findings).toEqual([]);
  expect(clean.manifest.closing).toBe("8500000");
  expect((await ok(admin, "/admin/reconciliation-runs", { day })).id).toBe(
    clean.id,
  );
  const statement = await get(admin, "/admin/statements/" + day);
  statement.day = day;
  statement.csv = statement.csv.replace(
    "PAYOUT,IDR,1500000.00",
    "PAYOUT,IDR,1499999.00",
  );
  statement.manifest.hash = createHash("sha256")
    .update(statement.csv)
    .digest("hex");
  statement.manifest.revision = "demo-amount-difference";
  const dirty = await ok(admin, "/admin/statements", statement);
  expect(dirty.findings.some((f) => f.kind === "AMOUNT_MISMATCH")).toBeTruthy();
  await balance(johnny, "6500000");
  await nav(admin, "Operations");
  await expect(
    admin.getByRole("heading", { name: "Operations" }).first(),
  ).toBeVisible();
  await ok(admin, "/admin/provider-orders/" + paid + "/return", {
    reason: "Demo independent bank return",
  });
  await balance(johnny, "8000000");
  await johnny.getByRole("button", { name: "Sign out" }).click();
  await expect
    .poll(async () =>
      (await johnny.request.get(origin + "/api/v1/me/wallet")).status(),
    )
    .toBe(401);
  for (const p of [johnny, sari, budi, admin]) await p.context().close();
});

test("live video scan resolves the intended wallet without moving money", async ({
  browser,
}) => {
  const sari = await login(browser, "sari");
  const sq = await (
    await sari.request.get(origin + "/api/v1/me/receive-qr.png")
  ).body();
  const frame = await sari.evaluate(async (data) => {
    const img = new Image();
    img.src = "data:image/png;base64," + data;
    await img.decode();
    const canvas = document.createElement("canvas");
    canvas.width = 640;
    canvas.height = 480;
    const ctx = canvas.getContext("2d");
    ctx.fillStyle = "white";
    ctx.fillRect(0, 0, 640, 480);
    ctx.drawImage(img, 128, 48, 384, 384);
    const pixels = ctx.getImageData(0, 0, 640, 480).data;
    const y = new Uint8Array(640 * 480);
    for (let i = 0; i < y.length; i++)
      y[i] = Math.round(16 + (pixels[i * 4] * 219) / 255);
    let text = "";
    for (let i = 0; i < y.length; i += 8192)
      text += String.fromCharCode(...y.slice(i, i + 8192));
    return btoa(text);
  }, sq.toString("base64"));
  await sari.context().close();
  const dir = mkdtempSync(join(tmpdir(), "hrf-camera-"));
  const path = join(dir, "receive.y4m");
  writeFileSync(
    path,
    Buffer.concat([
      Buffer.from("YUV4MPEG2 W640 H480 F10:1 Ip A1:1 C420jpeg\nFRAME\n"),
      Buffer.from(frame, "base64"),
      Buffer.alloc((640 * 480) / 2, 128),
    ]),
  );
  const cam = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH || undefined,
    args: [
      "--no-sandbox",
      "--disable-dev-shm-usage",
      "--use-fake-device-for-media-stream",
      "--use-fake-ui-for-media-stream",
      "--use-file-for-fake-video-capture=" + path,
    ],
  });
  try {
    const johnny = await login(cam, "johnny");
    await johnny.context().grantPermissions(["camera"], { origin });
    const before = await get(johnny, "/me/wallet");
    await nav(johnny, "Send");
    await johnny.getByRole("button", { name: "Scan QR", exact: true }).click();
    await johnny.getByRole("button", { name: "Use live camera" }).click();
    await expect(johnny.getByText("Sari Putri", { exact: true })).toBeVisible({
      timeout: 20000,
    });
    expect((await get(johnny, "/me/wallet")).available).toBe(before.available);
  } finally {
    await cam.close();
    rmSync(dir, { recursive: true, force: true });
  }
});
