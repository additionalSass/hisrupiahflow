import React, { useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import {
  api,
  connect,
  ApiError,
  when,
  type Session,
  type Wallet,
  type Payment,
} from "./api";
import { Flow, Receipt } from "./Flows";
import { Notice, OtpForm } from "./Controls";
import { Admin, DataTable, type Row } from "./Admin";
import { rupiah } from "./money.mjs";
import "./style.css";
type Page =
  | "Overview"
  | "Send"
  | "Top up"
  | "Withdraw"
  | "Receive"
  | "Activity"
  | "My ledger"
  | "Operations"
  | "Receipt";
function Brand() {
  return (
    <div className="brand">
      <span aria-hidden="true">↗</span>HisRupiahFlow
    </div>
  );
}
function App() {
  const [session, setSession] = useState<Session | null>(null),
    [loaded, setLoaded] = useState(false),
    [error, setError] = useState("");
  async function loginState() {
    try {
      const s = await api<Session>("/session");
      connect(s);
      setSession(s);
      setError("");
    } catch (e) {
      if (!(e instanceof ApiError && e.status === 401))
        setError((e as Error).message);
    } finally {
      setLoaded(true);
    }
  }
  useEffect(() => {
    void loginState();
  }, []);
  if (!loaded)
    return (
      <main className="gate">
        <Brand />
        <p>Opening wallet…</p>
      </main>
    );
  if (!session || !session.verified)
    return (
      <main className="gate">
        <Brand />
        <div className="gatebox">
          <small className="eyebrow">IDR WALLET SIMULATOR</small>
          <h1>{session ? "One more step." : "Your rupiah,\nin one place."}</h1>
          {session ? (
            <OtpForm purpose="LOGIN" done={() => void loginState()} />
          ) : (
            <>
              <p>A toy project by Vander Gerald Sukandi to simulate the basics of a personal wallet.</p>
              <a className="button" href="/oauth2/authorization/keycloak">
                Sign in to wallet ↗
              </a>
            </>
          )}
          <Notice text={error} />
        </div>
      </main>
    );
  return <Dashboard session={session} />;
}
function Dashboard({ session }: { session: Session }) {
  const [page, setPage] = useState<Page>("Overview"),
    [wallet, setWallet] = useState<Wallet | null>(null),
    [rows, setRows] = useState<Payment[]>([]),
    [recent, setRecent] = useState<{ number: string; display_name: string }[]>(
      [],
    );
  const [lines, setLines] = useState<Row[]>([]),
    [msg, setMsg] = useState(""),
    [current, setCurrent] = useState(""),
    [preset, setPreset] = useState(""),
    [qrVersion, setQrVersion] = useState(0),
    [cursor, setCursor] = useState(""),
    [kind, setKind] = useState("");
  async function refresh() {
    try {
      const w = await api<Wallet>("/me/wallet");
      setWallet(w);
      return w;
    } catch (e) {
      setWallet(null);
      setMsg((e as Error).message);
      throw e;
    }
  }
  const [ledgerCursor,setLedgerCursor]=useState('');
  async function ledger(before='') {try{setLines(await api<Row[]>('/me/ledger-lines'+(before?'?before='+before:'')));setLedgerCursor(before);}catch(e){setMsg((e as Error).message)}}
  async function history(c = "", k = kind) {
    const params = new URLSearchParams();
    if (c) params.set("cursor", c);
    if (k && page === "Activity") params.set("kind", k);
    const r = await api<Payment[]>("/me/activity?" + params);
    setRows(r);
    setCursor(c);
  }
  useEffect(() => {
    const reload = () => {
      void refresh().catch(() => {});
    };
    reload();
    window.addEventListener("focus", reload);
    return () => window.removeEventListener("focus", reload);
  }, []);
  useEffect(() => {
    setMsg("");
    history().catch((e) => setMsg(e.message));
    api<typeof recent>("/me/recent-recipients")
      .then(setRecent)
      .catch((e) => setMsg(e.message));
    if (page === "My ledger") void ledger();
  }, [page, current, kind]);
  function receipt(id: string) {
    setCurrent(id);
    setPage("Receipt");
    void refresh().catch(() => {});
  }
  function navigate(p: Page) {
    setPreset("");
    setPage(p);
    setMsg("");
    void refresh().catch(() => {});
  }
  const nav: Page[] = [
    "Overview",
    "Send",
    "Top up",
    "Withdraw",
    "Receive",
    "Activity",
    "My ledger",
  ];
  if (session.user.is_admin) nav.push("Operations");
  function activity(items: Payment[]) {
    return items.length ? (
      <div className="list">
        {items.map((p) => (
          <button className="row" key={p.id} onClick={() => receipt(p.id)}>
            <i>
              {["TOPUP", "RETURN"].includes(p.kind) ||
              p.recipient_id === wallet?.id
                ? "↙"
                : "↗"}
            </i>
            <span>
              <strong>
                {p.kind === "P2P"
                  ? p.owner_id === wallet?.id
                    ? "To " + p.recipient
                    : "From " + p.sender
                  : {
                      TOPUP: "Wallet top-up",
                      PAYOUT: "Bank payout",
                      REFUND: "P2P refund",
                      RETURN: "Bank return",
                    }[p.kind] || p.kind}
              </strong>
              <small>{when(p.created_at)}</small>
            </span>
            <span className="right">
              <strong>{rupiah(p.amount)}</strong>
              <small>{p.state}</small>
            </span>
          </button>
        ))}
      </div>
    ) : (
      <p className="empty">Your first payment will appear here.</p>
    );
  }
  return (
    <div className="frame">
      <aside>
        <Brand />
        <nav>
          {nav.map((n) => (
            <button
              className={page === n ? "active" : ""}
              key={n}
              onClick={() => navigate(n)}
            >
              {n}
            </button>
          ))}
        </nav>
        <div className="person">
          <strong>{session.user.display_name}</strong>
          <small>
            {session.user.is_admin ? "Administrator" : "Personal wallet"}
          </small>
          <form method="post" action="/api/v1/session/logout">
            <input type="hidden" name="_csrf" value={session.csrf} />
            <button className="linkbtn" type="submit">
              Sign out
            </button>
          </form>
        </div>
      </aside>
      <main className="content">
        <header>
          <div>
            <small className="eyebrow">HISRUPIAHFLOW / WALLET</small>
            <h1>{page === "Overview" ? "Wallet overview" : page}</h1>
          </div>
          <span className="pill">Synthetic IDR</span>
        </header>
        <Notice text={msg} />
        {!wallet ? (
          <p>
            <button onClick={() => void refresh().catch(() => {})}>
              Refresh balance
            </button>
          </p>
        ) : (
          <>
            {page === "Overview" && (
              <>
                <div className="balance">
                  <span>Available balance</span>
                  <strong>{rupiah(wallet.available)}</strong>
                  <div>
                    <span>
                      Held <b>{rupiah(wallet.held)}</b>
                    </span>
                    <span>
                      Total <b>{rupiah(wallet.total)}</b>
                    </span>
                  </div>
                </div>
                <div className="quick">
                  {(["Send", "Top up", "Withdraw", "Receive"] as Page[]).map(
                    (t, i) => (
                      <button key={t} onClick={() => navigate(t)}>
                        <b>{["↗", "＋", "↘", "▦"][i]}</b>
                        {t}
                      </button>
                    ),
                  )}
                </div>
                <section className="panel">
                  <div className="titleline">
                    <h2>Recent activity</h2>
                    <button
                      className="ghost"
                      onClick={() => navigate("Activity")}
                    >
                      View all
                    </button>
                  </div>
                  {activity(rows.slice(0, 5))}
                </section>
                {recent.length > 0 && (
                  <section className="panel">
                    <h2>Send again</h2>
                    {recent.map((r) => (
                      <button
                        className="secondary"
                        key={r.number}
                        onClick={() => {
                          setPreset(r.number);
                          setPage("Send");
                        }}
                      >
                        {r.display_name}
                      </button>
                    ))}
                  </section>
                )}
              </>
            )}
            {["Send", "Top up", "Withdraw"].includes(page) && (
              <Flow
                key={page + preset}
                kind={
                  page === "Send"
                    ? "P2P"
                    : page === "Top up"
                      ? "TOPUP"
                      : "PAYOUT"
                }
                wallet={wallet}
                refresh={refresh}
                receipt={receipt}
                preset={preset}
              />
            )}
            {page === "Receipt" && (
              <Receipt
                key={current}
                id={current}
                wallet={wallet}
                refresh={refresh}
              />
            )}
            {page === "Receive" && (
              <section className="panel">
                <h2>Receive rupiah</h2>
                <p>{wallet.display_name}</p>
                <div className="accountno">{wallet.number}</div>
                <img
                  className="qr"
                  width="256"
                  height="256"
                  src={"/api/v1/me/receive-qr.png?v=" + qrVersion}
                  alt="Receive QR for this wallet"
                />
                <p>
                  Share this QR or account number with another simulator user.
                </p>
                <div className="actions">
                  <a
                    className="button"
                    href={"/api/v1/me/receive-qr.png?v=" + qrVersion}
                    download="hisrupiah-receive.png"
                  >
                    Download QR
                  </a>
                  <button
                    className="secondary"
                    onClick={() => {
                      if (
                        window.confirm(
                          "Replace this receive QR? Existing copies will stop working.",
                        )
                      )
                        api("/me/receive-qr/rotate", "POST", {})
                          .then(() => setQrVersion((v) => v + 1))
                          .catch((e) => setMsg(e.message));
                    }}
                  >
                    Replace QR
                  </button>
                </div>
              </section>
            )}
            {page === "Activity" && (
              <section className="panel">
                <label>
                  Payment type
                  <select
                    value={kind}
                    onChange={(e) => setKind(e.target.value)}
                  >
                    {["", "P2P", "TOPUP", "PAYOUT", "REFUND", "RETURN"].map(
                      (k) => (
                        <option key={k} value={k}>
                          {k || "All payments"}
                        </option>
                      ),
                    )}
                  </select>
                </label>
                {activity(rows)}
                <div className="actions">
                  {cursor && (
                    <button
                      className="secondary"
                      onClick={() => history().catch((e) => setMsg(e.message))}
                    >
                      First page
                    </button>
                  )}
                  {rows.length === 50 && (
                    <button
                      onClick={() => {
                        const last = rows[49];
                        history(last.created_at + "~" + last.id).catch((e) =>
                          setMsg(e.message),
                        );
                      }}
                    >
                      Next page
                    </button>
                  )}
                </div>
              </section>
            )}
            {page === "My ledger" && (
              <section className="panel">
                <h2>My wallet entries</h2>
                <DataTable
                  rows={lines}
                  fields={["effect", "purpose", "side", "amount", "at"]}
                  open={(r) => receipt(String(r.payment_id))}
                />
                <div className="actions">{ledgerCursor&&<button className="secondary" onClick={()=>ledger()}>First page</button>}{new Set(lines.map(l=>l.journal_id)).size===100&&<button onClick={()=>ledger(String(lines[lines.length-1].journal_id))}>Older entries</button>}</div>
              </section>
            )}
            {page === "Operations" && session.user.is_admin && <Admin />}
          </>
        )}
      </main>
    </div>
  );
}
createRoot(document.getElementById("root")!).render(<App />);
