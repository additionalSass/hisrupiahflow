import http from "k6/http";
import { check, fail } from "k6";
import { Rate } from "k6/metrics";
const businessFailures = new Rate("business_failures");
const users = JSON.parse(open(__ENV.SESSIONS_FILE));
const origin = __ENV.ORIGIN || "https://localhost:8443";
export const options = {
  insecureSkipTLSVerify: true,
  scenarios: {
    confirms: {
      executor: "constant-arrival-rate",
      rate: 20,
      timeUnit: "1s",
      duration: __ENV.DURATION || "5m",
      preAllocatedVUs: 20,
      maxVUs: 80,
    },
    history: {
      executor: "constant-arrival-rate",
      exec: "readHistory",
      rate: 5,
      timeUnit: "1s",
      duration: __ENV.DURATION || "5m",
      preAllocatedVUs: 5,
    },
  },
  thresholds: {
    "http_req_duration{op:confirm}": ["p(95)<300"],
    "http_req_duration{op:history}": ["p(95)<200"],
    business_failures: ["rate==0"],
    dropped_iterations: ["count==0"],
  },
};
function user() {
  return users[(__VU - 1) % users.length];
}
function headers(u, key) {
  return {
    "Content-Type": "application/json",
    Cookie: u.cookie,
    "X-CSRF-TOKEN": u.csrf,
    "Idempotency-Key": key,
  };
}
function post(u, path, body, key, op) {
  return http.post(origin + "/api/v1" + path, JSON.stringify(body), {
    headers: headers(u, key),
    tags: { op },
  });
}
let handle;
let resolvedAt=0;
export default function () {
  const u = user(),
    key = "bench-" + __VU + "-" + __ITER + "-" + Date.now();
  if(!handle||Date.now()-resolvedAt>480000){
    const target = post(
    u,
    "/recipients/resolve",
    { number: u.recipient },
    key + "-r",
    "resolve",
  );
  if (target.status !== 200) {
    businessFailures.add(true);
    fail("recipient lookup failed");
  }
    handle=target.json("handle");resolvedAt=Date.now();
  }
  const draft = post(
    u,
    "/transfer-intents",
    { handle, currency: "IDR", amount: "1" },
    key + "-d",
    "prepare",
  );
  if (draft.status !== 201) {
    businessFailures.add(true);
    fail("intent failed");
  }
  const res = post(
    u,
    "/transfer-intents/" + draft.json("id") + "/confirm",
    {},
    key + "-c",
    "confirm",
  );
  const ok = check(res, {
    posted: (r) => r.status === 200 && r.json("state") === "POSTED",
  });
  businessFailures.add(!ok);
}
export function readHistory() {
  const r = http.get(origin + "/api/v1/me/activity", {
    headers: headers(user(), ""),
    tags: { op: "history" },
  });
  check(r, { "history available": (v) => v.status === 200 });
}
