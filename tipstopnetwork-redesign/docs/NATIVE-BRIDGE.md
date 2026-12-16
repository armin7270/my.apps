# قرارداد پل بومی TipsTopNetwork — NATIVE-BRIDGE

وضعیت: اسکلت قرارداد، ۱۶ دسامبر ۲۰۲۶. هیچ هسته‌ای هنوز وصل نشده و هیچ
بیلدی در این محیط گرفته نشده (Java/Flutter SDK نیست). هر فراخوانی فاز
برای موتور وصل‌نشده خطای صادقانه `NOT_IMPLEMENTED` با دلیل واقعی
برمی‌گرداند؛ موفقیت ساختگی وجود ندارد.

منبع قرارداد سمت Dart: `lib/core/engine_contract.dart` و
`lib/core/orchestrator.dart`. این سند قرارداد روی سیم (wire) بین Dart و
لایه بومی Android/Windows است؛ هر دو پلتفرم دقیقاً یک قرارداد دارند.

## کانال و موتورها

- نام کانال در هر دو پلتفرم: `tipstopnetwork/engine`
  (Android: `MethodChannel` در `MainActivity.kt`؛ Windows: همان نام در
  `windows/runner/main.cpp` + `engine_channel_handler.*`).
- شناسه موتورها: `tip_direct` (TIP Direct / MASQUE-WARP)، `xray`، `pow`
  (TIP PoW)، `tor` (Tor+WebTunnel)، `geph`، `panel` (TIP Panel)،
  `ssh` (TIP SSH). `auto` موتور بومی نیست؛ مسابقه در ارکستریتور Dart
  است. Clean IP / GameDNS / اشتراک‌ها لایه‌اند، نه موتور.
- موتورهای حذف‌شده برنمی‌گردند: Foxy، Falcon، WireGuard مستقل،
  TIP SNI، TIP Serverless.

## ترتیب فازها (بدون استثنا، بدون میان‌بر)

```
scan ← start ← probeTraffic ← proveExit ← startTun ← connected
```

- «متصل» را فقط ارکستریتور Dart بعد از موفقیت همه فازها اعلام می‌کند؛
  لایه بومی هرگز خودش connected گزارش نمی‌کند.
- اسکن IP/کانفیگ تمیز برای همه موتورها، همه شبکه‌ها و همه اپراتورها
  اجباری و قابل مشاهده است؛ حتی وقتی خروجی یادگرفته‌شده موتور
  network-decided (Direct/WARP) با قفل کشور ناسازگار است، اسکن اجرا
  می‌شود ولی start/TUN انجام نمی‌شود.
- موتوری که صادقانه کشور قفل‌شده را نمی‌دهد، پیش از start و به‌صورت
  قابل مشاهده رد می‌شود (پیش‌فیلتر ارکستریتور).
- هیچ fast-path سریالی وجود ندارد؛ Direct در Auto با قفل کشور دیگر
  پیش‌بررسی را دور نمی‌زند.

## متدها

همه فراخوانی‌ها یک Map آرگومان می‌گیرند. فیلدهای مشترک:

| فیلد | نوع | توضیح |
|---|---|---|
| `engine` | String | شناسه موتور (اجباری) |
| `timeoutMs` | int | مهلت فاز؛ پیش‌فرض 60000، سقف 300000 |
| `requestId` | String | باید با قالب `engine:phase:unique` باشد تا لغو با stop پیدا شود |

### `scan`
- آرگومان اضافه: `lock` (String?، کد کشور قفل، مثل `US`).
- پاسخ: `{checked: int, total: int, accepted: int, selected: String?}`.
- `accepted == 0` نتیجه عادی است، نه خطا؛ ارکستریتور با دلیل
  «no clean candidate» رد می‌کند.
- اسکن موازی واقعی است (نه سریالی نمایشی) و پیشرفت آن برای UI قابل
  مشاهده می‌ماند.

### `start`
- آرگومان اضافه: `selected` (String?، کاندیدای انتخاب‌شده اسکن).
- پاسخ: `{started: true}` — فقط یعنی هسته بالا آمده، نه «متصل».

### `probeTraffic`
- درخواست واقعی از داخل تونل همین موتور. پاسخ: `{pingMs: int}`
  (پینگ اندازه‌گیری‌شده). اگر ترافیک رد نشود، خطا با دلیل واقعی.

### `proveExit`
- پاسخ: `{ip: String?, country: String?}`.
- **اثبات فقط از مسیر خود موتور**: درخواست خروجی IP/کشور باید از
  SOCKS/مسیر همین موتور برود، هرگز از SOCKS موتور دیگر (باگ
  ۱۶ دسامبر ۲۰۲۶ که خروجی Direct/Panel/SSH/Geph از Xray SOCKS سنجیده
  می‌شد). هر موتور پورت/مسیر خودش را دارد و اثبات به همان بسته است.
- کشور نامشخص یا `T1` همان‌طور برگردانده می‌شود؛ تحت قفل کشور هرگز
  قبول نیست. ارکستریتور تا `maxExitRetries` بار دوباره می‌پرسد و
  پیاده‌سازی باید بین تلاش‌ها مدار/مسیر جدید بگیرد (Tor: مدار جدید؛
  بررسی مجدد بعد از هر مدار اجباری است — قبول T1 بدون بررسی مجدد
  ممنوع).
- Direct/WARP خروجی network-decided دارد: قفل کشور فقط با اثبات
  یادگرفته‌شده روی همان شبکه یا اثبات زنده همین اجرا ارضا می‌شود، نه
  با start سریالی و امید.

### `startTun`
- آرگومان اضافه: `mtu` (int، پیش‌فرض 1500)، `dns` (List<String>،
  پیش‌فرض `1.1.1.1` و `8.8.8.8`).
- پاسخ: `{tunStarted: true}`. فقط بعد از اثبات ترافیک و خروجی صدا
  زده می‌شود. Android: `TipsVpnService` با رضایت `VpnService.prepare()`؛
  بدون رضایت `PERMISSION_DENIED`. Windows: helper process (پایین).
- تا وقتی forwarding به مسیر موتور وصل نشده، `startTun` با
  `NOT_IMPLEMENTED` رد می‌شود و هیچ TUN سیاه‌چاله‌ای ساخته نمی‌شود.

### `stop`
- لغو + تمیزکاری ایدمپوتنت. پاسخ: `{stopped: true, wasRunning: bool}`.
- اول همه فازهای در حال اجرای همان موتور لغو می‌شوند، بعد cleanup.
- توقف موتور هرگز شروع‌نشده/وصل‌نشده موفقیت no-op صادقانه است
  (`wasRunning: false`)؛ این تنها استثنای `NOT_IMPLEMENTED` است، چون
  قرارداد cleanup همین است. دوبار stop هم بی‌خطر است.
- شکست cleanup با `CLEANUP_FAILED` و دلیل واقعی گزارش می‌شود، پنهان
  نمی‌شود.

## کدهای خطا

| کد | معنی |
|---|---|
| `NOT_IMPLEMENTED` | هسته/forwarding هنوز وصل نشده (با دلیل؛ جزئیات: engine/phase) |
| `INVALID_ARGUMENT` | آرگومان گمشده/نامعتبر (مثل نبود `engine`) |
| `TIMEOUT` | فاز از `timeoutMs` گذشت؛ لغو + cleanup انجام شده |
| `CANCELLED` | با stop/لغو کاربر یا باختن مسابقه قطع شد |
| `PERMISSION_DENIED` | رضایت VPN (Android) یا elevation (Windows) نیست |
| `SCAN_FAILED` / `START_FAILED` | اسکن/شروع هسته با دلیل واقعی شکست خورد |
| `TRAFFIC_FAILED` | ترافیک واقعی از تونل رد نشد |
| `EXIT_UNVERIFIABLE` | خروجی قابل اثبات نیست (کشور null/`T1`) |
| `TUN_FAILED` | ساخت TUN/روت/DNS شکست خورد |
| `ALREADY_RUNNING` | helper با پارامتر متفاوت در حال اجراست |
| `CLEANUP_FAILED` | تمیزکاری شکست خورد (دلیل واقعی همراهش است) |
| `INTERNAL` | خطای پیش‌بینی‌نشده با نام کلاس و پیام واقعی |

خطا همیشه کد پایدار + دلیل واقعی دارد؛ IP/کشور/پینگ جایگزین یا
placeholder هرگز برگردانده نمی‌شود.

## Timeout و لغو

- مهلت پیشنهادی هر فاز (Dart صریح می‌فرستد): scan ‏45000، start
  ‏30000، probeTraffic ‏15000، proveExit ‏20000، startTun ‏15000،
  stop ‏10000 میلی‌ثانیه. هندلر مقدار را بین 1000 تا 300000 نگه می‌دارد.
- با timeout: پرچم لغو ست، نخ/پروسه قطع، `stop()` موتور برای cleanup
  صدا زده و `TIMEOUT` برگردانده می‌شود؛ موفقیت دیررس هرگز قبول نیست.
- لغو از سمت Dart با `stop` همان موتور است (بازنده‌های مسابقه و لغو
  کاربر). فازهای طولانی (scan/start/probe) باید پرچم لغو/وقفه نخ را
  مرتب چک کنند و سریع با `CANCELLED` بیرون بیایند.
- بعد از هر شکست، timeout یا لغو، cleanup کامل اجباری است: سوکت،
  پروسه فرزند، TUN fd/آداپتر، روت و DNS، فایل موقت. چیزی جا نمی‌ماند.

## Dedup bridge (Tor+WebTunnel)

- bridgeها پیش از نوشتن torrc بر اساس **آدرس (host:port)** deduplicate
  می‌شوند و **آخرین fingerprint** نگه داشته می‌شود
  (`dedupeBridges` در `engine_contract.dart`؛ همان قانون در لایه بومی
  هر دو پلتفرم). dedup روی متن خام کافی نیست و تعارض bridge تکراری
  (مثل لاگ Tor برای `192.0.2.82:443`) را حل نمی‌کند.
- Windows هم همین dedup و اسکن/batch را دارد؛ هر ۹۸ bridge بدون dedup
  وارد torrc نمی‌شود.

## بازسازی Windows 2.8.5 داخل معماری جدید

وضعیت واقعی: 2.8.5 در ریپو نیست (`peer_scan.py` نیست، `forced_peer`
هنوز هست)؛ در حساب قبلی فقط محلی آماده و تست محلی پاس شده بود، پوش/
بیلد نشد و پوشه‌اش منتقل نشده. پس در معماری جدید از ریپو **بازسازی**
می‌شود، نه اینکه موجود فرض شود:

1. **پیش‌اسکن Direct**: پیش از start، ‏۴۸ کاندیدای `198.x` اسکن
   می‌شوند؛ نتیجه در همان قالب `scan` برمی‌گردد
   (`checked/total/accepted/selected`) و برای UI قابل مشاهده است.
2. **حذف `forced_peer`**: هیچ peer اجباری/میان‌بری نیست؛ انتخاب فقط
   از نتیجه اسکن می‌آید و `selected` به `start` داده می‌شود.
3. همان قرارداد فازها، اثبات خروجی از مسیر خود Direct و رد صادقانه
   خروجی ناسازگار با قفل کشور؛ نسخه ویندوز دقیقاً هم‌قدم اندروید
   نسخه می‌خورد.

## محل دقیق اتصال هر هسته فعلی

هیچ‌کدام هنوز وصل نیستند؛ ثبت هر هسته فقط در این نقاط انجام می‌شود:

| هسته | Android | Windows |
|---|---|---|
| TIP Direct (MASQUE/WARP) | `EngineRegistry.register(DirectEngine) // tip_direct` با نام `direct`؛ سوکت‌های هسته `protect()` می‌شوند | ثبت `direct` در `EngineRegistry` رنر + پروسه helper؛ سوکت‌ها از TUN دور زده می‌شوند |
| Xray | ثبت `xray`؛ Panel/SSH با نام‌های `panel`/`ssh` روی هسته Xray ولی اسکن/اثبات/دلیل رد جدا | همان، در helper |
| TIP PoW (Psiphon) | ثبت `pow` | ثبت `pow` در helper |
| Tor+WebTunnel | ثبت `tor`؛ dedup bridge و مدار جدید بین تلاش‌های اثبات | ثبت `tor` در helper؛ همان dedup |
| Geph | ثبت `geph`؛ اسکن موازی واقعی | ثبت `geph` در helper |
| TUN | `TipsVpnService.startTun(mtu, dns)`؛ forwarding به SOCKS/مسیر موتور برنده | `windows/tun_helper/` با قرارداد JSON Lines |

قرارداد helper ویندوز: stdin/stdout، هر خط یک JSON، متدهای
`start`/`status`/`stop`، پاسخ `{id, ok, result|error}` و رویدادهای
بدون id — جزئیات در `windows/tun_helper/README.md`. helper با بسته‌شدن
stdin خودش cleanup و خروج می‌کند؛ ترتیب تمیزکاری: روت ← بازگردانی DNS
← حذف آداپتر ← خروج پروسه.

## موانع و ناتمام‌ها

- در این محیط Java/Flutter/Windows SDK نیست؛ اسکلت‌ها بیلد/تست نشده‌اند
  و ادعای بیلد وجود ندارد. فایل‌های runner ویندوز و نسخه‌های Gradle
  placeholder اسکلتی‌اند و با `flutter create` و CI نهایی می‌شوند.
- آداپتر Dart سمت `EngineAdapter` روی این کانال، رضایت VPN در UI، و
  forwarding TUN هنوز نوشته نشده‌اند.
- سرعت/پایداری/کشور خروجی فقط با لاگ دستگاه واقعی ثابت می‌شود.
