import test from "node:test";
import assert from "node:assert/strict";
import { spawn } from "node:child_process";

test("relay exposes health and rejects unknown routes", async t => {
  const port = 19000 + Math.floor(Math.random() * 1000);
  const child = spawn(process.execPath, ["server.mjs"], {
    cwd: new URL(".", import.meta.url),
    env: { ...process.env, PORT: String(port), HOST: "127.0.0.1", RELAY_AGENT_TOKEN: "test-secret" },
    stdio: "ignore"
  });
  t.after(() => child.kill("SIGTERM"));
  let ready = false;
  for (let i = 0; i < 40; i++) {
    try {
      const response = await fetch(`http://127.0.0.1:${port}/health`);
      if (response.ok) { ready = true; break; }
    } catch {}
    await new Promise(resolve => setTimeout(resolve, 100));
  }
  assert.equal(ready, true, "relay should start");
  const health = await fetch(`http://127.0.0.1:${port}/health`).then(r => r.json());
  assert.equal(health.service, "nullarchost-relay");
  assert.equal(health.connectedHosts, 0);
  const missing = await fetch(`http://127.0.0.1:${port}/invalid`);
  assert.equal(missing.status, 404);
  const offline = await fetch(`http://127.0.0.1:${port}/s/demo/`);
  assert.equal(offline.status, 503);
});
