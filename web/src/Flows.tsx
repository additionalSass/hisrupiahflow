import { useEffect, useState } from "react";
import { api, command, type Payment, type Wallet } from "./api";
import { Amount, Notice, OtpForm, Scanner } from "./Controls";
import { maximum, rupiah, validAmount } from "./money.mjs";
type Intent = { id: string; state: string };
type Props = {
  wallet: Wallet;
  refresh: () => Promise<Wallet>;
  receipt: (id: string) => void;
  kind: "P2P" | "PAYOUT" | "TOPUP";
  preset?: string;
};
export function Flow({ wallet, refresh, receipt, kind, preset = "" }: Props) {
  const [number, setNumber] = useState(preset),
    [amount, setAmount] = useState(""),
    [mode, setMode] = useState("number");
  const [dest, setDest] = useState<{
    handle: string;
    display_name: string;
    suffix: string;
  } | null>(null);
  const [intent, setIntent] = useState<Intent | null>(null),
    [approved, setApproved] = useState(false),
    [msg, setMsg] = useState(""),
    [busy, lock] = useState(false);
  const [scenario, setScenario] = useState("NORMAL"),
    [token, setToken] = useState(""),
    [bank, setBank] = useState("");
  const cap = kind === "TOPUP" ? 10000000n : maximum(wallet);
  const path =
    kind === "P2P"
      ? "/transfer-intents"
      : kind === "PAYOUT"
        ? "/payout-intents"
        : "/top-ups";
  const step =
    kind === "PAYOUT" ||
    (kind === "P2P" && validAmount(amount, cap) && BigInt(amount) >= 2000000n);
  useEffect(() => {
    if (kind === "TOPUP")
      api<{ balance: string }>("/demo/bank-account")
        .then((v) => setBank(v.balance))
        .catch((e) => setMsg(e.message));
  }, [kind]);
  useEffect(() => {
    if (!intent || kind !== "TOPUP") return;
    let active = true;
    const t = setInterval(async () => {
      try {
        const p = await api<Payment>("/transactions/" + intent.id);
        if (!active) return;
        if (p.state !== "PENDING") {
          clearInterval(t);
          await refresh();
          if (active) receipt(p.id);
          return;
        }
        const q = await api<{ payload: string }>(
          "/top-ups/" + intent.id + "/qr",
        );
        if (active) setToken(q.payload);
      } catch {
        /* QR registration may still be pending. */
      }
    }, 800);
    return () => {
      active = false;
      clearInterval(t);
    };
  }, [intent?.id, kind]);
  async function resolve(q?: string) {
    lock(true);
    setMsg("");
    try {
      setDest(
        await api("/recipients/resolve", "POST", q ? { qr: q } : { number }),
      );
    } catch (e) {
      setMsg((e as Error).message);
    } finally {
      lock(false);
    }
  }
  async function prepare() {
    lock(true);
    setMsg("");
    try {
      const fresh = await refresh();
      if (!validAmount(amount, kind === "TOPUP" ? 10000000n : maximum(fresh)))
        throw Error("Amount exceeds your current maximum.");
      const fields: Record<string, unknown> = { currency: "IDR", amount };
      if (kind === "P2P") fields.handle = dest?.handle;
      else {
        fields.scenario = scenario;
        if (kind === "PAYOUT") fields.beneficiary = "OWN-MOCK-IDR";
      }
      setIntent(await command<Intent>(path, fields));
    } catch (e) {
      setMsg((e as Error).message);
    } finally {
      lock(false);
    }
  }
  async function confirm() {
    if (!intent) return;
    lock(true);
    setMsg("");
    try {
      const fresh = await refresh();
      if (!validAmount(amount, maximum(fresh)))
        throw Error("Balance changed. Start a new payment.");
      const p = await command<Intent>(path + "/" + intent.id + "/confirm");
      await refresh();
      receipt(p.id);
    } catch (e) {
      setMsg((e as Error).message);
    } finally {
      lock(false);
    }
  }
  async function bankPay(q: string) {
    lock(true);
    setMsg("");
    try {
      await command("/demo/bank-payments", { qr: q });
      setMsg("Mock Bank accepted the request. Waiting for settlement.");
    } catch (e) {
      setMsg((e as Error).message);
    } finally {
      lock(false);
    }
  }
  return (
    <section className="panel">
      <h2>
        {kind === "P2P"
          ? "Send money"
          : kind === "PAYOUT"
            ? "Withdraw to Mock Bank"
            : "Top up your wallet"}
      </h2>
      {kind === "TOPUP" && bank && (
        <p>
          Mock Bank balance <strong>{rupiah(bank)}</strong>
        </p>
      )}
      {kind === "P2P" && !dest && (
        <>
          <div className="switch">
            <button
              className={mode === "number" ? "active" : ""}
              onClick={() => setMode("number")}
            >
              Account number
            </button>
            <button
              className={mode === "qr" ? "active" : ""}
              onClick={() => setMode("qr")}
            >
              Scan QR
            </button>
          </div>
          {mode === "number" ? (
            <>
              <label>
                Recipient account number
                <input
                  inputMode="numeric"
                  value={number}
                  onChange={(e) => setNumber(e.target.value)}
                />
              </label>
              <button
                disabled={busy || !/^71\d{10}$/.test(number)}
                onClick={() => resolve()}
              >
                Find recipient
              </button>
            </>
          ) : (
            <Scanner onRead={(q) => void resolve(q)} />
          )}
        </>
      )}
      {(kind !== "P2P" || dest) && !intent && (
        <>
          {dest && (
            <p>
              To <strong>{dest.display_name}</strong> · ending {dest.suffix}
            </p>
          )}
          {kind === "PAYOUT" && (
            <p>
              Beneficiary <strong>My Mock Bank account</strong>
            </p>
          )}
          <Amount value={amount} onChange={setAmount} cap={cap} />
          {kind !== "P2P" && (
            <label>
              Bank scenario
              <select
                value={scenario}
                onChange={(e) => setScenario(e.target.value)}
              >
                {(kind === "TOPUP"
                  ? ["NORMAL", "DUPLICATE", "LATE_PENDING", "FAIL"]
                  : ["NORMAL", "FAIL", "DELAY", "DUPLICATE"]
                ).map((x) => (
                  <option key={x}>{x}</option>
                ))}
              </select>
            </label>
          )}
          <button
            disabled={busy || !validAmount(amount, cap)}
            onClick={prepare}
          >
            {kind === "TOPUP" ? "Create top-up QR" : "Review payment"}
          </button>
        </>
      )}
      {intent && kind !== "TOPUP" && (
        <>
          <div className="review">
            <small>Payment review</small>
            <strong>{rupiah(amount)}</strong>
            <span>To {dest?.display_name || "My Mock Bank account"}</span>
          </div>
          {step && !approved && (
            <OtpForm
              purpose="ACTION"
              intent={intent.id}
              done={() => setApproved(true)}
            />
          )}
          <div className="actions">
            <button
              disabled={
                busy || (step && !approved) || !validAmount(amount, cap)
              }
              onClick={confirm}
            >
              Confirm payment
            </button>
            <button
              className="secondary"
              onClick={() => {
                setIntent(null);
                setApproved(false);
              }}
            >
              Start again
            </button>
          </div>
        </>
      )}
      {intent && kind === "TOPUP" && (
        <>
          {token ? (
            <>
              <img
                width="200"
                height="200"
                alt="Mock Bank top-up QR"
                src={"/api/v1/top-ups/" + intent.id + "/qr.png"}
              />
              <p>{rupiah(amount)} · fixed-amount bank order</p>
              <button disabled={busy} onClick={() => bankPay(token)}>
                Pay in Mock Bank
              </button>
              <details>
                <summary>Scan a saved or live top-up QR</summary>
                <Scanner onRead={(v) => void bankPay(v)} />
              </details>
            </>
          ) : (
            <p>Registering the bank order…</p>
          )}
          <button className="secondary" onClick={() => receipt(intent.id)}>
            View pending receipt
          </button>
        </>
      )}
      <Notice text={msg} />
    </section>
  );
}
export function Receipt({
  id,
  wallet,
  refresh,
}: {
  id: string;
  wallet: Wallet;
  refresh: () => Promise<Wallet>;
}) {
  const [p, setP] = useState<Payment | null>(null),
    [msg, setMsg] = useState(""),
    [refund, setRefund] = useState(""),
    [approved, approve] = useState(false),
    [reason, setReason] = useState(""),
    [busy, lock] = useState(false);
  async function load() {
    try {
      setP(await api<Payment>("/transactions/" + id + "/receipt"));
    } catch (e) {
      setMsg((e as Error).message);
    }
  }
  useEffect(() => {
    void load();
    const t = setInterval(load, 1800);
    return () => clearInterval(t);
  }, [id]);
  async function act(f: () => Promise<void>) {
    lock(true);
    setMsg("");
    try {
      await f();
      await load();
      await refresh();
    } catch (e) {
      setMsg((e as Error).message);
    } finally {
      lock(false);
    }
  }
  if (!p)
    return (
      <div className="panel">
        Loading receipt…
        <Notice text={msg} />
      </div>
    );
  return (
    <section className="panel">
      <h2>Transaction receipt</h2>
      <div className="review">
        <small>
          {p.kind} · {p.method}
        </small>
        <strong>{rupiah(p.amount)}</strong>
        <b className="pill">{p.state}</b>
      </div>
      <dl>
        <dt>Reference</dt>
        <dd>{p.id}</dd>
        <dt>Wallet owner</dt>
        <dd>
          {p.sender} · {p.sender_suffix}
        </dd>
        {p.recipient && (
          <>
            <dt>Recipient</dt>
            <dd>
              {p.recipient} · {p.recipient_suffix}
            </dd>
          </>
        )}
      </dl>
      <h3>Timeline</h3>
      {p.events?.map((e, i) => (
        <p key={i}>
          {e.state}{" "}
          <small>
            {new Date(e.at).toLocaleString("id-ID", {
              timeZone: "Asia/Jakarta",
            })}{" "}
            WIB
          </small>
        </p>
      ))}
      {p.linked?.map((l) => (
        <p key={l.id}>
          Linked {l.kind.toLowerCase()} · {l.id} · {l.state}
        </p>
      ))}
      {p.kind === "PAYOUT" && p.state === "HELD" && (
        <button
          disabled={busy}
          onClick={() =>
            act(async () => {
              await command("/payouts/" + id + "/cancel");
            })
          }
        >
          Cancel payout
        </button>
      )}
      {p.kind === "P2P" &&
        p.recipient_id === wallet.id &&
        p.state === "POSTED" &&
        !p.linked?.some((l) => l.kind === "REFUND" && l.state === "POSTED") && (
          <div>
            {!refund ? (
              <button
                className="secondary"
                disabled={busy || !validAmount(p.amount, maximum(wallet))}
                onClick={() =>
                  act(async () => {
                    const v = await command<Intent>(
                      "/transfers/" + id + "/refund-intents",
                    );
                    setRefund(v.id);
                  })
                }
              >
                Prepare full refund
              </button>
            ) : (
              <>
                {!approved && (
                  <OtpForm
                    purpose="ACTION"
                    intent={refund}
                    done={() => approve(true)}
                  />
                )}
                <button
                  disabled={
                    !approved || busy || !validAmount(p.amount, maximum(wallet))
                  }
                  onClick={() =>
                    act(async () => {
                      const w = await refresh();
                      if (!validAmount(p.amount, maximum(w)))
                        throw Error("Insufficient balance");
                      await command("/refund-intents/" + refund + "/confirm");
                      setRefund("");
                    })
                  }
                >
                  Confirm full refund
                </button>
              </>
            )}
          </div>
        )}
      <details>
        <summary>Report an issue</summary>
        <label>
          Reason
          <input value={reason} onChange={(e) => setReason(e.target.value)} />
        </label>
        <button
          disabled={busy || !reason.trim()}
          onClick={() =>
            act(async () => {
              await api("/transactions/" + id + "/disputes", "POST", {
                reason,
              });
              setReason("");
              setMsg("Case opened for review.");
            })
          }
        >
          Open dispute
        </button>
      </details>
      <Notice text={msg} />
    </section>
  );
}
