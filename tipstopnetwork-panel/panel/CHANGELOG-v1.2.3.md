# TipCloud Panel 1.2.3 / Wizard 1.3.4

- Fix every VLESS/Trojan config failing with HTTP 500 at the
  WebSocket handshake on a fresh install (2026-12-30: panel opened,
  user created, subscription imported, all 16 configs rejected with
  "unexpected HTTP response status: 500" while direct was healthy).
  Root cause: the main worker forwarded `Upgrade: websocket`
  requests to the separate ws-app worker through a service binding;
  panel/subscription traffic over the same bindings worked, the
  upgrade hop did not. WebSocket proxy upgrades are now handled in
  the main worker itself; the ws chunk is a dynamic import parsed
  only on upgrade requests, so panel/login page loads stay light.
  The ws-app worker is still deployed for compatibility.
- Wizard health check now also probes the proxy WebSocket upgrade
  (`/vl/healthcheck`, no credentials) and requires HTTP 101, so an
  install whose configs cannot connect is no longer reported as
  healthy just because the panel page and subscription answer.
