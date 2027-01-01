# TipCloud Panel v1.2.4 / Wizard v1.3.5

- One-tap «گزارش مشکل» / “Report a problem” in the wizard install log and the panel live-log card.
- Fixed Persian report template: app, version, device/OS/browser, network type without public IP or Wi-Fi name, honest status (never “connected” without real traffic), ISO time with timezone, and at most the last 300 masked log lines.
- Preview first, then user-chosen Copy report or Share; Web Share falls back to copy. Nothing is sent automatically.
- Mandatory masking before preview/copy/share and before panel log storage: passwords, tokens, API keys, Authorization/Bearer, cookies, subscription/panel links, secret URL query values, full proxy configs, UUIDs, emails, mobile numbers and public IPs become `***`.
- Empty logs are reported explicitly as «لاگی ثبت نشده».
