export interface User {
  id: string;
  handle: string;
  display_name: string;
  email: string;
  is_admin: boolean;
}
export interface Session {
  user: User;
  verified: boolean;
  csrf: string;
}
export interface Wallet {
  id: string;
  number: string;
  display_name: string;
  available: string;
  held: string;
  total: string;
  remaining_daily: string;
}
export interface Payment {
  id: string;
  kind: string;
  state: string;
  amount: string;
  method: string;
  owner_id: string;
  recipient_id: string | null;
  sender: string;
  recipient: string | null;
  recipient_suffix: string | null;
  sender_suffix: string;
  created_at: string;
  events?: { state: string; at: string }[];
  linked?: { id: string; kind: string; state: string }[];
}
export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
  ) {
    super(message);
  }
}
let csrf = "";
let actor = "";
export function connect(session: Session) {
  csrf = session.csrf;
  actor = session.user.id;
}
export async function api<T>(
  path: string,
  method = "GET",
  body?: unknown,
  key?: string,
): Promise<T> {
  const headers: Record<string, string> = { Accept: "application/json" };
  if (method !== "GET") {
    headers["X-CSRF-TOKEN"] = csrf;
    headers["Content-Type"] = "application/json";
  }
  if (key) headers["Idempotency-Key"] = key;
  const res = await fetch("/api/v1" + path, {
    method,
    headers,
    credentials: "same-origin",
    cache: "no-store",
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  if (!res.ok) {
    const p = await res.json().catch(() => ({}));
    throw new ApiError(
      res.status,
      p.code || "REQUEST_FAILED",
      p.detail || "Request failed (" + res.status + ").",
    );
  }
  return res.json();
}
export async function command<T>(
  path: string,
  fields: Record<string, unknown> = {},
): Promise<T> {
  const slot = "hrf:" + actor + ":" + path + ":" + JSON.stringify(fields);
  let key = sessionStorage.getItem(slot);
  if (!key) {
    key = crypto.randomUUID();
    sessionStorage.setItem(slot, key);
  }
  try {
    const result = await api<T>(path, "POST", fields, key);
    sessionStorage.removeItem(slot);
    return result;
  } catch (e) {
    if (
      e instanceof ApiError &&
      e.status < 500 &&
      e.code !== "STEP_UP_REQUIRED"
    )
      sessionStorage.removeItem(slot);
    throw e;
  }
}
export function when(value: string) {
  return (
    new Intl.DateTimeFormat("id-ID", {
      dateStyle: "medium",
      timeStyle: "short",
      timeZone: "Asia/Jakarta",
    }).format(new Date(value)) + " WIB"
  );
}
