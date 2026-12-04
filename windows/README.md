# TipsTopNetwork — Windows desktop client (v1)

نسخه ویندوز TipsTopNetwork، داخل همان ریپوی `armin7270/my.apps` در پوشه
`windows/` — یک بیلد Gradle **کاملاً مستقل** است (settings.gradle.kts جدا)
و بیلد اندروید را اصلاً لمس نمی‌کند. سند طراحی کامل: `DESIGN.md` در همین پوشه
— انتخاب تکنولوژی: Kotlin + Compose Desktop، خروجی EXE با jpackage.

## v1 چه کار می‌کند

- صفحه اصلی با تم برند (سرمه‌ای ‎#0A1633 / آبی ‎#2196F3)، دکمه اتصال شیشه‌ای
  گرد، عنوان TIPSTOPNETWORK، تایمر اتصال و لیست موتورها با اسم جدا.
- سوییچ Dark/Light از یک State مرکزی — کل UI همان لحظه عوض می‌شود.
- **موتور Xray واقعاً وصل می‌شود** (حالت System Proxy):
  - کانفیگ را پیست کن: لینک `vless://` / `vmess://` / `trojan://` یا JSON کامل.
  - برنامه کانفیگ xray می‌سازد (SOCKS روی ‎127.0.0.1:10808)، ‏`xray.exe` را
    اجرا می‌کند و پروکسی سیستم ویندوز را روی آن می‌گذارد؛ موقع قطع یا
    بستن برنامه، پروکسی قبلی دقیقاً برگردانده می‌شود.
  - ‏`xray.exe` باید در پوشه `engines/` کنار برنامه باشد (ورک‌فلو موقع بیلد
    آن را دانلود و بسته‌بندی می‌کند؛ برای اجرای دستی هم می‌توانی آن را در
    ‎`%APPDATA%/TipsTopNetwork/engines` بگذاری).
- بقیه موتورها (WireGuard / Geph / Foxy / Tor) در لیست هستند با برچسب
  «v1.1» — اسلات رانر هرکدام در کد آماده است. UAC PoW و UAC Direct خاکستری
  و «فقط اندروید» نمایش داده می‌شوند.
- تنظیمات در ‎`%APPDATA%/TipsTopNetwork/settings.properties` ذخیره می‌شود.

## بیلد

- ابری: ورک‌فلوی `build-windows.yml` (باید دستی در
  `.github/workflows/build-windows.yml` آپلود شود) روی `windows-latest`
  اجرا می‌شود و EXE را در Release با تگ `windows-latest` منتشر می‌کند.
- محلی روی ویندوز: ‎`gradle :desktop:packageReleaseExe` (Gradle 8.9 + JDK 17)
  یا `:desktop:run` برای اجرا در حالت توسعه.

نکته: EXE بدون امضای دیجیتال ساخته می‌شود؛ ویندوز موقع نصب هشدار
SmartScreen («ناشر ناشناس») نشان می‌دهد — برای تست شخصی مشکلی نیست.
