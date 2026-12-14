import http from "node:http";
import crypto from "node:crypto";
import { WebSocketServer, WebSocket } from "ws";

const PORT = Number(process.env.PORT || 8787);
const HOST = process.env.HOST || "0.0.0.0";
const AGENT_TOKEN = process.env.RELAY_AGENT_TOKEN || "";
const REQUEST_TIMEOUT_MS = Number(process.env.REQUEST_TIMEOUT_MS || 30000);
const MAX_BODY_BYTES = Number(process.env.MAX_BODY_BYTES || 5 * 1024 * 1024);
const agents = new Map();
const pending = new Map();

const json = (res, status, value) => {
  const body = Buffer.from(JSON.stringify(value));
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": body.length,
    "cache-control": "no-store"
  });
  res.end(body);
};

const safeSiteId = value => /^[a-zA-Z0-9_-]{1,64}$/.test(value);
const constantTimeEqual = (a, b) => {
  const left = Buffer.from(String(a));
  const right = Buffer.from(String(b));
  return left.length === right.length && crypto.timingSafeEqual(left, right);
};

function rejectUpgrade(socket, status, message) {
  socket.write(`HTTP/1.1 ${status} ${message}\r\nConnection: close\r\n\r\n`);
  socket.destroy();
}

function removeAgent(siteId, socket) {
  if (agents.get(siteId) === socket) agents.delete(siteId);
  for (const [id, entry] of pending) {
    if (entry.siteId === siteId) {
      clearTimeout(entry.timer);
      pending.delete(id);
      entry.reject(new Error("Phone agent disconnected"));
    }
  }
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    let exceeded = false;
    req.on("data", chunk => {
      if (exceeded) return;
      size += chunk.length;
      if (size > MAX_BODY_BYTES) {
        exceeded = true;
        reject(Object.assign(new Error("Request body too large"), { statusCode: 413 }));
        req.resume();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => resolve(Buffer.concat(chunks)));
    req.on("error", reject);
  });
}

function relayRequest(siteId, req, body) {
  const socket = agents.get(siteId);
  if (!socket || socket.readyState !== WebSocket.OPEN) {
    return Promise.reject(Object.assign(new Error("Phone host is offline"), { statusCode: 503 }));
  }
  const id = crypto.randomUUID();
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      pending.delete(id);
      reject(Object.assign(new Error("Phone host request timed out"), { statusCode: 504 }));
    }, REQUEST_TIMEOUT_MS);
    pending.set(id, { siteId, resolve, reject, timer });
    const headers = { ...req.headers };
    delete headers.host;
    delete headers.connection;
    delete headers["content-length"];
    delete headers["transfer-encoding"];
    socket.send(JSON.stringify({
      type: "request",
      id,
      method: req.method,
      path: req.url,
      headers,
      body: body.toString("base64")
    }), error => {
      if (error) {
        clearTimeout(timer);
        pending.delete(id);
        reject(Object.assign(new Error("Could not forward request to phone"), { statusCode: 502 }));
      }
    });
  });
}

const server = http.createServer(async (req, res) => {
  if (req.url === "/health" && req.method === "GET") {
    return json(res, 200, { ok: true, service: "nullarchost-relay", connectedHosts: agents.size });
  }
  const match = req.url.match(/^\/s\/([a-zA-Z0-9_-]{1,64})(\/.*)?$/);
  if (!match) return json(res, 404, { error: "Use /s/<site-id>/<path>" });
  const siteId = match[1];
  let body;
  try {
    body = await readBody(req);
    const forwardedRequest = Object.create(req);
    forwardedRequest.url = match[2] || "/";
    const response = await relayRequest(siteId, forwardedRequest, body);
    const responseBody = Buffer.from(response.body || "", "base64");
    const headers = response.headers || {};
    const safeHeaders = {};
    for (const [key, value] of Object.entries(headers)) {
      if (!["connection", "transfer-encoding", "content-length", "keep-alive"].includes(key.toLowerCase())) {
        safeHeaders[key] = value;
      }
    }
    safeHeaders["content-length"] = responseBody.length;
    safeHeaders["cache-control"] ??= "no-store";
    res.writeHead(Number(response.status) || 502, safeHeaders);
    res.end(responseBody);
  } catch (error) {
    if (res.headersSent || res.destroyed) return;
    json(res, error.statusCode || 502, { error: error.message || "Relay failure" });
  }
});

const wss = new WebSocketServer({ noServer: true, maxPayload: 12 * 1024 * 1024 });
server.on("upgrade", (req, socket, head) => {
  const match = req.url.match(/^\/agent\/([a-zA-Z0-9_-]{1,64})$/);
  if (!match || !AGENT_TOKEN || !constantTimeEqual(req.headers.authorization?.replace(/^Bearer\s+/i, ""), AGENT_TOKEN)) {
    return rejectUpgrade(socket, "401", "Unauthorized");
  }
  const siteId = match[1];
  wss.handleUpgrade(req, socket, head, ws => {
    const previous = agents.get(siteId);
    if (previous && previous.readyState === WebSocket.OPEN) previous.close(4001, "Replaced by newer connection");
    agents.set(siteId, ws);
    ws.on("message", raw => {
      let message;
      try { message = JSON.parse(raw.toString()); } catch { ws.close(1003, "Invalid JSON"); return; }
      if (message.type !== "response" || typeof message.id !== "string") return;
      const entry = pending.get(message.id);
      if (!entry || entry.siteId !== siteId) return;
      clearTimeout(entry.timer);
      pending.delete(message.id);
      entry.resolve(message);
    });
    ws.on("close", () => removeAgent(siteId, ws));
    ws.on("error", () => removeAgent(siteId, ws));
  });
});

server.listen(PORT, HOST, () => {
  console.log(`NullarcHost Relay listening on ${HOST}:${PORT}`);
});

function shutdown() {
  for (const ws of agents.values()) ws.close(1001, "Relay shutting down");
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(1), 5000).unref();
}
process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
