# خلاصه ممیزی Nova (شاخه source، کامیت 909d487)

- Nova معماری تمیز Flutter + sing-box تک‌هسته دارد: ProxyController، config-builder متمرکز، parser اشتراک/لینک (VLESS/Trojan/SS/VMess/Hysteria2/TUIC)، اسکنر دومرحله‌ای Radar، routing واقعی.
- اما از قانون‌های TipsTop عقب‌تر است: «connected» پیش از اثبات ترافیک، بدون قفل کشور/رد خروجی اشتباه، اسکن جزئی از هر اتصال نیست، لغو عملیات یکدست نیست.
- ریسک امنیتی جدی Cloudflare: عبور اعتبارنامه از پروکسی واسط novaproxy.online/cf، ذخیره plaintext توکن، client عمومی Wrangler، deploy کد mutable بدون hash. هیچ‌کدام وارد TipsTop نمی‌شود.
- لایسنس متناقض: LICENSE می‌گوید MIT، README و sing-box/libbox به GPL-3.0 اشاره می‌کنند؛ Karing fork. کپی مستقیم بدون تفکیک منشأ و notice انجام نمی‌شود؛ الهام معماری و بازنویسی مستقل مسیر امن است.
- باینری‌های دسکتاپ sing-box حدود ۴۹–۵۲MB؛ Flutter محصول را ذاتاً سبک نمی‌کند.
- تصمیم: Flutter برای پوسته/مدل/parser/config-builder/scanner/state-machine مشترک؛ موتورهای TipsTop و اثبات سخت‌گیرانه حفظ شوند؛ sing-box فقط یک engine احتمالی آینده، نه جایگزین همه. Android به Kotlin/VpnService و Windows به لایه بومی TUN/process نیاز دارد.
