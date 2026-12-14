# NullarcHost Relay Gateway

Small self-hosted public ingress for NullarcHost. The Android phone remains the application host: project files, runtimes, databases, and application execution stay on the device. This gateway only forwards HTTP requests over an outbound authenticated WebSocket connection.

## Runtime

- Node.js 20+
- One public TCP port (default 8787)
- TLS should terminate at a trusted reverse proxy or load balancer in front of this service.
- No site content or project database is stored by the gateway.

## Configure

```sh
npm install
RELAY_AGENT_TOKEN="$(openssl rand -hex 32)" PORT=8787 npm start
```

Keep `RELAY_AGENT_TOKEN` secret. Do not put it in source control or a public APK. Configure a DNS name and HTTPS reverse proxy before exposing the gateway to the public internet.

Health check: `GET /health`.

Public site route: `https://relay.example.com/s/<site-id>/<path>`.

The phone agent connects to `wss://relay.example.com/agent/<site-id>` with an `Authorization: Bearer <token>` header. Only one active agent connection per site ID is accepted; a newer connection replaces the previous one.

## Wire protocol

The gateway sends JSON messages to the phone:

```json
{
  "type": "request",
  "id": "request UUID",
  "method": "GET",
  "path": "/",
  "headers": {},
  "body": "base64"
}
```

The phone responds with:

```json
{
  "type": "response",
  "id": "same request UUID",
  "status": 200,
  "headers": { "content-type": "text/html" },
  "body": "base64"
}
```

Bodies are buffered and limited to 5 MiB by default. Requests time out after 30 seconds. This first protocol version is intended for ordinary websites and APIs; streaming, WebSocket upgrade proxying, large uploads, per-site credentials, and rate limiting are not yet implemented.

## Security notes

- Use HTTPS/WSS only on the public endpoint.
- Use a high-entropy token and rotate it if exposed.
- Restrict gateway access at the firewall where possible.
- Do not expose the gateway's management interface; it has no management API.
- The gateway is a transport relay, not a replacement for application authentication, authorization, or input validation.

## Tests

```sh
npm test
```
