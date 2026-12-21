# TipCloud Panel 1.1.1 / Wizard 1.2.1 — urgent first-run fix

- Root cause: first-run Set Password required the typed email to equal
  `PANEL_EMAIL` (the Cloudflare account email from the wizard token).
  Any other email was rejected with a barely-visible "Wrong username",
  no password was saved, and the panel stayed locked.
- First run (no password, no admins in KV) now accepts ANY valid email
  as the owner login username and stores the owner admin record with
  that email + PBKDF2 password hash. Login works with that email; the
  legacy account-email path is unchanged. Authenticated owner reset
  ignores the username field. Email format and password rule
  (>= 8 chars, capital + digit, special chars allowed) are validated
  on client and server, with prominent FA/EN feedback in the modal,
  save disabled while pending, success message before redirect to login.
- Every password/secret field is masked by default (`type=password`,
  `autocomplete` new-password/off, no prefilled password values):
  login, set/reset password, manager password, update token, Telegram
  bot token, Trojan password, VLESS UUID, secure path, upstream/chain
  proxy, generated API key. Eye toggles reveal only on tap and re-mask
  when the modal opens/closes and on page show.
- Light theme: modal title/labels use theme text color (old hard-coded
  near-white title washed out); gray modal frame removed, clean radius
  and padding on mobile.
- My IP table scrolls inside its card on mobile; no page overflow.
