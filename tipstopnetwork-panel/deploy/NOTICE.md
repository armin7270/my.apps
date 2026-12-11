# NOTICE

TipsTopNetwork Panel is based on **BPB Panel** (BPB-Worker-Panel v5.1.1)
by **bia-pain-bache**:

- Upstream project: https://github.com/bia-pain-bache/BPB-Worker-Panel
- Upstream website: https://bia-pain-bache.github.io/BPB-Worker-Panel/
- Installer: BPB Wizard — https://github.com/bia-pain-bache/BPB-Wizard

## License

This project is licensed under the **GNU General Public License v3.0
(GPL-3.0)**, the same license as the upstream BPB Panel. See the
[LICENSE](LICENSE) file for the full text. Copyright notices of the
original authors are retained; this is a modified version and is not
endorsed by the upstream project.

## Modifications

Relative to upstream BPB-Worker-Panel v5.1.1, this fork changes:

1. **Rebrand** — project name changed to TipsTopNetwork
   (`_project_` / `_project_SM_` in `src/settings/settings.ts`), which
   flows into config remarks, profile titles, Telegram messages and
   download filenames. Upstream repo/website links are kept for
   attribution and help.
2. **Removed code padding** — the `paddCode()` random padding generator
   in `src/settings/main.ts` is removed, as is the account-email comment
   line previously emitted in the built worker header.
3. **No shared WARP accounts** — the hardcoded public fallback WARP
   accounts are removed. Each deployment registers its own WARP accounts;
   until registration succeeds, WARP/WARP-Pro subscriptions return
   `503` instead of using shared keys.
4. **Password hashing** — panel passwords are stored as
   PBKDF2-HMAC-SHA256 hashes (WebCrypto, 100,000 iterations, random
   16-byte salt) instead of plaintext in KV. Legacy plaintext passwords
   are migrated to a hash on first successful login. Password resets
   require at least 8 characters and reject reusing the old password.
5. **Login rate limiting** — 5 failed logins from one IP lock that IP
   for 15 minutes (`429` with `Retry-After`); a successful login clears
   the counter. (KV is eventually consistent, so this is best-effort.)
6. **CORS** — the share-settings endpoint no longer sends
   `Access-Control-Allow-Origin: *`; it is same-origin only.
7. **UI** — panel/login/error/proxy-ip pages re-skinned to the
   TipsTopNetwork design (see `src/assets/`).
