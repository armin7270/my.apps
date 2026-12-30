# TipCloud Panel 1.2.2 / Wizard 1.3.3

- Fix raw-gzip panel/login pages: the light page worker served
  pre-gzipped bytes with a hand-set `Content-Encoding: gzip` header
  that did not survive to the browser, so the panel rendered as
  garbled characters and the wizard health check failed with
  "Panel page check failed (HTTP 200)" on a healthy install
  (2026-12-30). Pages and assets are now decompressed once per
  isolate, cached, and served as plain text; the Cloudflare edge
  applies gzip itself.
- Wizard health check asks for `Accept-Encoding: identity` and
  decompresses a gzipped panel page/asset before looking for its
  marker, so it no longer false-fails on an encoded response.
