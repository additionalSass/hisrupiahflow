// HTTPS edge for native development. The Compose deployment uses Nginx.
import https from "node:https";
import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const origin = new URL(process.env.PUBLIC_ORIGIN ?? "https://localhost:8443");
const dist = path.join(root, "web", "dist");
const types = {
  ".html": "text/html; charset=utf-8",
  ".js": "application/javascript",
  ".css": "text/css",
  ".svg": "image/svg+xml",
  ".png": "image/png",
};
const server = https.createServer(
  {
    cert: fs.readFileSync(path.join(root, ".runtime/edge/edge.crt")),
    key: fs.readFileSync(path.join(root, ".runtime/edge/edge.key")),
  },
  (req, res) => {
    const url = new URL(req.url, origin);
    const route = url.pathname;
    const id = route === "/id" || route.startsWith("/id/");
    if (
      id ||
      ["/api/", "/oauth2/", "/login/", "/actuator/"].some((prefix) =>
        route.startsWith(prefix),
      )
    ) {
      const headers = {
        ...req.headers,
        host: origin.host,
        "x-forwarded-proto": "https",
        "x-forwarded-host": origin.host,
        "x-forwarded-port": origin.port || "443",
        "x-forwarded-for": req.socket.remoteAddress,
      };
      const proxy = http.request(
        {
          host: "127.0.0.1",
          port: id ? 8180 : Number(process.env.WALLET_PORT || 8080),
          path: req.url,
          method: req.method,
          headers,
        },
        (up) => {
          res.writeHead(up.statusCode, up.headers);
          up.pipe(res);
        },
      );
      proxy.on("error", () => {
        if (!res.headersSent) res.writeHead(502);
        res.end("Service starting");
      });
      req.pipe(proxy);
      return;
    }
    if (!["GET", "HEAD"].includes(req.method)) {
      res.writeHead(405);
      res.end();
      return;
    }
    let file = path.resolve(dist, "." + route);
    if (
      !file.startsWith(dist + path.sep) ||
      !fs.existsSync(file) ||
      !fs.statSync(file).isFile()
    )
      file = path.join(dist, "index.html");
    if (!fs.existsSync(file)) {
      res.writeHead(503);
      res.end("Build the frontend with npm run build.");
      return;
    }
    res.writeHead(200, {
      "Content-Type": types[path.extname(file)] || "application/octet-stream",
      "X-Content-Type-Options": "nosniff",
    });
    if (req.method === "HEAD") res.end();
    else fs.createReadStream(file).pipe(res);
  },
);
server.listen(Number(origin.port || 443), process.env.EDGE_BIND || "127.0.0.1");
