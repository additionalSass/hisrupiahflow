import { useEffect, useState } from "react";
import { api } from "./api";
import { Notice } from "./Controls";
export type Row = Record<string, unknown>;
export function DataTable({
  rows,
  fields,
  open,
}: {
  rows: Row[];
  fields: string[];
  open?: (r: Row) => void;
}) {
  if (!rows.length) return <p className="empty">No records yet.</p>;
  return (
    <div className="scroll">
      <table>
        <thead>
          <tr>
            {fields.map((k) => (
              <th key={k}>{k.replaceAll("_", " ")}</th>
            ))}
            {open && <th />}
          </tr>
        </thead>
        <tbody>
          {rows.map((r, i) => (
            <tr key={String(r.id ?? r.journal_id ?? i) + "-" + i}>
              {fields.map((k) => (
                <td key={k}>{String(r[k] ?? "—")}</td>
              ))}
              {open && (
                <td>
                  <button className="ghost" onClick={() => open(r)}>
                    Open
                  </button>
                </td>
              )}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
export function Admin() {
  const [tab, setTab] = useState("transactions"),
    [rows, setRows] = useState<Row[]>([]),
    [detail, setDetail] = useState<Row | null>(null),
    [msg, setMsg] = useState(""),
    [reason, setReason] = useState("");
  const [day, setDay] = useState(() =>
      new Intl.DateTimeFormat("en-CA", {
        timeZone: "Asia/Jakarta",
        year: "numeric",
        month: "2-digit",
        day: "2-digit",
      }).format(new Date()),
    ),
    [raw, setRaw] = useState(""),
    [cursor, setCursor] = useState("");
  async function load(t = tab, c = "") {
    setMsg("");
    try {
      const v = await api<Row[]>("/admin/" + t + c);
      setRows(v);
      setDetail(null);
      setCursor(c);
    } catch (e) {
      setMsg((e as Error).message);
    }
  }
  useEffect(() => {
    void load(tab);
  }, [tab]);
  async function act(work: () => Promise<unknown>) {
    try {
      setMsg("");
      const v = await work();
      setDetail(v as Row);
    } catch (e) {
      setMsg((e as Error).message);
    }
  }
  return (
    <section className="panel">
      <h2>Operations</h2>
      <div className="tabs">
        {[
          "transactions",
          "journals",
          "reconciliation-runs",
          "findings",
          "disputes",
        ].map((t) => (
          <button
            key={t}
            className={t === tab ? "active" : ""}
            onClick={() => setTab(t)}
          >
            {t.replaceAll("-", " ")}
          </button>
        ))}
      </div>
      {tab === "reconciliation-runs" && (
        <>
          <label>
            Jakarta business day
            <input
              type="date"
              value={day}
              onChange={(e) => setDay(e.target.value)}
            />
          </label>
          <div className="actions">
            <button
              onClick={() =>
                act(async () => {
                  const v = await api("/admin/reconciliation-runs", "POST", {
                    day,
                  });
                  await load();
                  return v;
                })
              }
            >
              Reconcile day
            </button>
            <button
              className="secondary"
              onClick={() =>
                act(async () => {
                  const v = await api("/admin/statements/" + day);
                  setRaw(JSON.stringify({ ...(v as object), day }, null, 2));
                  return v;
                })
              }
            >
              Load bank statement
            </button>
          </div>
          <details>
            <summary>Import statement CSV and manifest</summary>
            <label>
              Statement envelope (JSON)
              <textarea
                rows={7}
                value={raw}
                onChange={(e) => setRaw(e.target.value)}
              />
            </label>
            <button
              disabled={!raw}
              onClick={() =>
                act(async () => {
                  const v = await api(
                    "/admin/statements",
                    "POST",
                    JSON.parse(raw),
                  );
                  await load();
                  return v;
                })
              }
            >
              Import and reconcile
            </button>
          </details>
        </>
      )}
      <DataTable
        rows={rows}
        fields={
          tab === "transactions"
            ? ["kind", "state", "amount", "sender", "recipient"]
            : tab === "journals"
              ? ["effect", "payment_id", "at"]
              : tab === "findings"
                ? ["kind", "reference", "expected", "actual", "status"]
                : tab === "disputes"
                  ? ["reason", "status", "payment_id"]
                  : ["day", "source", "revision"]
        }
        open={(r) =>
          act(async () => {
            if (tab === "journals")
              return {
                journal: r,
                lines: await api("/admin/journals/" + r.id),
              };
            if (tab === "transactions" || tab === "reconciliation-runs")
              return api("/admin/" + tab + "/" + r.id);
            return r;
          })
        }
      />
      {["transactions", "journals"].includes(tab) && (
        <div className="actions">
          {cursor && (
            <button className="ghost" onClick={() => load(tab)}>
              First page
            </button>
          )}
          {rows.length === (tab === "journals" ? 100 : 50) && (
            <button
              className="ghost"
              onClick={() => {
                const last = rows[rows.length - 1];
                void load(
                  tab,
                  tab === "journals"
                    ? "?before=" + last.id
                    : "?cursor=" +
                        encodeURIComponent(last.created_at + "~" + last.id),
                );
              }}
            >
              Next page
            </button>
          )}
        </div>
      )}
      {detail && (
        <div className="inset">
          <h3>Record detail</h3>
          <pre>{JSON.stringify(detail, null, 2)}</pre>
          {["findings", "disputes", "transactions"].includes(tab) &&
            detail.id !== undefined && (
              <>
                <label>
                  Review reason
                  <input
                    value={reason}
                    onChange={(e) => setReason(e.target.value)}
                  />
                </label>
                {["findings", "disputes"].includes(tab) ? (
                  <button
                    disabled={!reason.trim()}
                    onClick={() =>
                      act(async () => {
                        const v = await api(
                          "/admin/" + tab + "/" + detail.id + "/review",
                          "POST",
                          { reason, status: "RESOLVED" },
                        );
                        await load();
                        return v;
                      })
                    }
                  >
                    Resolve case
                  </button>
                ) : (
                  ["TOPUP", "PAYOUT"].includes(String(detail.kind)) && (
                    <div className="actions">
                      <button
                        disabled={!reason.trim()}
                        onClick={() =>
                          act(() =>
                            api(
                              "/admin/provider-orders/" +
                                detail.id +
                                "/refresh",
                              "POST",
                              { reason },
                            ),
                          )
                        }
                      >
                        Refresh bank status
                      </button>
                      {detail.kind === "PAYOUT" && detail.state === "PAID" && (
                        <button
                          className="secondary"
                          disabled={!reason.trim()}
                          onClick={() =>
                            act(() =>
                              api(
                                "/admin/provider-orders/" +
                                  detail.id +
                                  "/return",
                                "POST",
                                { reason },
                              ),
                            )
                          }
                        >
                          Simulate bank return
                        </button>
                      )}
                    </div>
                  )
                )}
              </>
            )}
        </div>
      )}
      <Notice text={msg} />
    </section>
  );
}
