# NOTICE — Attribution & License

**TipsTopNetwork Installer Wizard v0.1**

This wizard's installation logic (Cloudflare API shapes, KV creation, Worker
script upload, embedded-settings script building) is adapted from:

- **BPB Wizard** — https://github.com/bia-pain-bache/BPB-Wizard (v3.0.2)
- **BPB Panel (BPB-Worker-Panel)** — https://github.com/bia-pain-bache/BPB-Worker-Panel (v5.1.1)

by **bia-pain-bache**, licensed under the **GNU General Public License v3.0**.
Upstream credit chain noted by BPB itself includes EDtunnel (3Kmfi6HP) and
yonggekkk's scripts for the underlying VLESS/Trojan-over-WebSocket approach.

This wizard is therefore distributed under **GPL-3.0** as well: the full
license text is in `LICENSE` in this folder and at
https://www.gnu.org/licenses/gpl-3.0.txt — the corresponding upstream source
is publicly available at the repositories above.

Deliberate deviations from upstream (documented in `../WIZARD-DESIGN.md`):
client-side-only processing (no backend ever receives the user's token),
no Private Link feature, and no random padding code in the built script.
