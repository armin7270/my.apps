# TipCloud Panel v1.2.5 / Wizard v1.3.6

- Fix fresh-install Error 1101 on first panel open (2027-01-01): panel/login pages and assets are now rendered directly in the main worker via a dynamic import of the light page chunk, instead of forwarding through the PAGE_APP service binding. Both workers already caught handler exceptions, so the 1101 came from the runtime-level extra isolate hop — the third service-binding-hop failure after the lost gzip header and the WebSocket-upgrade 500 (both 2026-12-30). The page-app worker is still uploaded and bound for compatibility, but nothing routes to it.
- Page rendering retries once on failure (cold isolate) and then serves a friendly self-refreshing retry page instead of a raw Cloudflare error page.
- Wizard health check now also opens the panel the way a browser does (gzip/br accepted, HTML accept header) and opens the login page, so green means the browser path works, not only the identity-encoding probe.
- Wizard no longer shows the panel/subscription links until the health check finishes, so the owner cannot open the panel while its workers are still propagating.
- Includes panel 1.2.4 one-tap masked problem report and wizard 1.3.5.
