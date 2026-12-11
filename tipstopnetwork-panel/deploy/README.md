<p align="center"><img src="brand/lockup-dark.svg" alt="TipsTopNetwork" width="420"></p>

# TipsTopNetwork Panel — Deploy

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/armin7270/my.apps/tree/main/tipstopnetwork-panel/deploy)

Persian step-by-step guide + secret generator:
https://armin7270.github.io/my.apps/

Panel v1.0.0 (users, expiry, managers, approximate volume quota, editable
plan presets, sales/provisioning API with a Bearer key, owner backup
export/import) runs on
your own Cloudflare account. No API token is needed: identity comes
from Worker secrets `PANEL_EMAIL`, `SECURE_PATH`, `UUID`, `TR_PASS`
(prompted during deploy from `.dev.vars.example`), storage is the
auto-provisioned KV namespace bound as `kv`.

Based on BPB Panel by bia-pain-bache — GPL-3.0 (see LICENSE/NOTICE.md).

Install page (auto-generated secrets, copy buttons, panel-link builder):
https://armin7270.github.io/my.apps/
