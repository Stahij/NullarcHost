import test from "node:test";
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { request } from "node:http";
import WebSocket from "ws";

async function startRelay(t) {
  const port = 20000 + Math.floor(Math.random() * 20000);
  const token = "integration-test-token-with-sufficient-entropy";
  const child = spawn(process.execPath, ["server.mjs"], {
    cwd: new URL(".", import.meta.url),
    env: { ...process.env, PORT: String(port), HOST: "127.0.0.1", RELAY_AGENT_TOKEN: token, REQUEST_TIMEOUT_MS: "3000", MAX_BODY_BYTES: "1024" },
    stdio: "ignore"
  });
  t.after(() => child.kill("SIGTERM"));
  let ready = false;
  for (let i = 0; i < 50; i++) {
    try {
      const response = await fetch(`http://127.0.0.1:${port}/health`);
      if (response.ok) { ready = true; break; }
    } catch {}
    await new Promise(resolve => setTimeout(resolve, 100));
  }
  assert.equal(ready, true, "relay should start");
  return { port, token };
}

test("health, invalid routes and offline hosts are handled", async t => {
  const { port } = await startRelay(t);
  const health = await fetch(`http://127.0.0.1:${port}/health`).then(r => r.json());
  assert.equal(health.service, "nullarchost-relay");
  assert.equal(health.connectedHosts, 0);
  assert.equal((await fetch(`http://127.0.0.1:${port}/invalid`)).status, 404);
  assert.equal((await fetch(`http://127.0.0.1:${port}/s/demo/`)).status, 503);
});

test("rejects unauthenticated agent WebSocket connections", async t => {
  const { port } = await startRelay(t);
  const response = await new Promise((resolve, reject) => {
    const req = request({
      hostname: "127.0.0.1",
      port,
      path: "/agent/demo",
      method: "GET",
      headers: {
        Connection: "Upgrade",
        Upgrade: "websocket",
        "Sec-WebSocket-Version": "13",
        "Sec-WebSocket-Key": "dGhlIHNhbXBsZSBub25jZQ=="
      }
    }, resolve);
    req.once("error", reject);
    req.end();
  });
  assert.equal(response.statusCode, 401);
  response.resume();
  await once(response, "end");
});

test("forwards HTTP requests to a connected phone agent", async t => {
  const { port, token } = await startRelay(t);
  const agent = new WebSocket(`ws://127.0.0.1:${port}/agent/shop_1`, { headers: { Authorization: `Bearer ${token}` } });
  await once(agent, "open");
  t.after(() => agent.close());
  const responsePromise = fetch(`http://127.0.0.1:${port}/s/shop_1/products?id=7`, {
    method: "POST",
    headers: { "content-type": "application/json", "x-request-source": "test" },
    body: JSON.stringify({ item: "phone-hosted" })
  });
  const [raw] = await once(agent, "message");
  const request = JSON.parse(raw.toString());
  assert.equal(request.type, "request");
  assert.equal(request.method, "POST");
  assert.equal(request.path, "/products?id=7");
  assert.equal(request.headers["x-request-source"], "test");
  assert.deepEqual(JSON.parse(Buffer.from(request.body, "base64").toString()), { item: "phone-hosted" });
  agent.send(JSON.stringify({
    type: "response", id: request.id, status: 201,
    headers: { "content-type": "application/json", "x-origin": "android" },
    body: Buffer.from(JSON.stringify({ ok: true, host: "android" })).toString("base64")
  }));
  const response = await responsePromise;
  assert.equal(response.status, 201);
  assert.equal(response.headers.get("x-origin"), "android");
  assert.deepEqual(await response.json(), { ok: true, host: "android" });
});

test("rejects request bodies above configured limit", async t => {
  const { port } = await startRelay(t);
  const response = await fetch(`http://127.0.0.1:${port}/s/demo/upload`, { method: "POST", body: "x".repeat(2048) });
  assert.equal(response.status, 413);
});
