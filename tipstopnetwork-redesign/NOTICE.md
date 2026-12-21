# NOTICE — لایسنس‌ها و انتساب‌ها

وضعیت: بازطراحی، ۱۶ دسامبر ۲۰۲۶. بخش Android مربوط به TIP Direct
در کد وصل شده است (پل JNI و forwarding مربوط به TUN) ولی هیچ باینری
خارجی کپی یا اجرا نشده و فایل‌های ‎.so‎ هنوز بسته‌بندی نشده‌اند.
این فایل وضعیت شناخته‌شده لایسنس‌ها و شکاف‌های NOTICE را ثبت می‌کند؛
جای متن کامل لایسنس‌ها را نمی‌گیرد. پیش از هر انتشار، متن کامل هر
لایسنس و NOTICE هر جزء بسته‌بندی‌شده باید کنار باینری/سورس بیاید.

## TipsTopNetwork

- **Android: AGPLv3** — پایه از پروژه‌های UAC اثر Floxu1 با AGPLv3
  فورک شده است. انتشار باینری اندروید باید با سورس متناظر و متن
  AGPLv3 همراه باشد و انتساب Floxu1 حفظ شود.
- **Windows: GPL-3.0** — نسخه ویندوز تحت GPL-3.0 است؛ همان الزام
  سورس متناظر و حفظ انتساب‌ها برقرار است.
- بازطراحی Flutter این دو را یکی نمی‌کند: هر پلتفرم لایسنس خودش را
  نگه می‌دارد و کد مشترک Dart باید با هر دو سازگار بماند. پیش از
  انتشار یکپارچه، سازگاری AGPLv3/GPL-3.0 کد مشترک بررسی حقوقی شود.

## هسته‌ها

- **هسته WARP/MASQUE (TIP Direct): AGPL-3.0-only.** هسته Rust
  ‏(cdylib، ‎libDirect.so‎) و پل JNI ‏(‎libdirect_jni.so‎ از
  ‎core/direct/android/jni.cpp‎) از پروژه UAC اثر Floxu1
  ‏(behroozuac) می‌آیند؛ شرایط اضافی بخش‌های 7(b) و 7(c) لایسنس
  AGPL-3.0 طبق ‎core/direct/NOTICE.md‎ در ریپوی فعلی برقرار است:
  حفظ انتساب Floxu1 و پروژه اصلی، و علامت‌گذاری نسخه اصلاح‌شده.
  کلاس پل در بازطراحی همان
  ‎com.tipstopnetwork.app.engine.direct.DirectNative‎ است و هدر
  لایسنس/انتساب و یادداشت اصلاح ۱۶ دسامبر ۲۰۲۶ را دارد. نام
  «Aether» و «WhiteAesther» در رابط کاربری هرگز نمی‌آید (قانون
  محصول)؛ انتساب لایسنس در همین NOTICE و متن لایسنس حفظ می‌شود.
  ادغام WhiteAesther پروژه جداگانه‌ای است و در بیلد 368 انجام نشده.
  باینری‌ها در سورس بازطراحی نیستند؛ CI آن‌ها را در
  ‎android/app/src/main/jniLibs/<abi>/‎ می‌گذارد و متن کامل AGPL-3.0
  و NOTICE هسته باید همراهشان در APK بیاید (قدم بسته‌بندی در
  ‎android/app/src/main/jniLibs/README.md‎).
- **hev-socks5-tunnel: MIT، اثر heiher**
  ‏(https://github.com/heiher/hev-socks5-tunnel). forwarding مربوط
  به TUN در Android با ‎libhev-socks5-tunnel.so‎ انجام می‌شود و کلاس
  پل دقیقاً ‎com.uacspoofer.mobile.engine.tor.HevSocks5Tunnel‎ است
  ‏(ثبت JNI_OnLoad به همین نام بسته است) با انتساب MIT در هدرش.
  باینری در سورس نیست و CI آن را در همان jniLibs می‌گذارد؛ متن کامل
  MIT باید همراه APK بیاید.
- **Nova (IRNova/Nova-Client): فقط الهام معماری، بدون کپی کد.**
  لایسنس اعلامی Nova متناقض است (MIT/GPL) و sing-box زیر آن GPL است؛
  به همین دلیل هیچ کدی از Nova کپی نمی‌شود و بازنویسی مستقل با الهام
  از معماری (ProxyController، config-builder متمرکز، اسکنر دومرحله‌ای)
  مسیر انتخاب‌شده است.
- **هلپر TIP Direct ویندوز (`uac-direct.exe`): باینری خارجی، وندور نشده.**
  رنر بازطراحی آن را کنار exe خودش پیدا می‌کند، قرارداد
  `--direct-contract` ‏(`direct-config/1 <sha256>`) را بررسی می‌کند و با
  `--config … --control-stdin` اجراش می‌کند؛ خود باینری در این ریپو نیست.
  بسته‌بندی انتشار باید آن را همراه متن لایسنس و سورس متناظرش کنار رنر
  بگذارد؛ بدون آن Start صادقانه `START_FAILED` با مسیر مورد انتظار می‌دهد.
- **Wintun: وندور نشده است.** اسکلت پروتکل TUN helper هست ولی آداپتور/
  forwarding نیست و `startTun` با `NOT_IMPLEMENTED` رد می‌شود. هنگام
  افزودن Wintun (درایور امضاشده + `wintun.dll`) لایسنس و NOTICE خودش
  باید همان‌جا اضافه شود؛ پیش از آن ادعای TUN ویندوز وجود ندارد.
- **sing-box: GPL — کپی/بسته‌بندی نشده است** و در این بازطراحی وارد
  نمی‌شود مگر با تصمیم صریح و رعایت کامل GPL (سورس متناظر + NOTICE).

## فونت‌ها

- **Vazirmatn UI FD: SIL Open Font License 1.1** — چهار وزن
  (regular/medium/semibold/bold) از ریپوی فعلی اپ
  (`app/src/main/res/font/`) به `assets/fonts/` بازطراحی کپی و در
  `pubspec.yaml` ثبت شد؛ آپ‌استریم:
  https://github.com/rastikerdar/vazirmatn — متن کامل OFL در ریپوی
  مبدأ (`third_party/vazirmatn-OFL.txt` طبق THIRD_PARTY_NOTICES)
  در نسخه محلی موجود نبود؛ پیش از انتشار متن کامل لایسنس باید
  کنار فونت‌ها بیاید (شکاف NOTICE).
- **Rubik: بسته‌بندی نشده.** فایل معتبر محلی/ریپو پیدا نشد و دانلود
  خارجی انجام نشد؛ فقط `fontFamily: Rubik` در کد اعلام شده و تا
  وقتی فایل + لایسنس OFL آن اضافه نشود، متن لاتین با فونت جایگزین
  رندر می‌شود.

## شکاف‌های NOTICE (باید پیش از انتشار تکمیل شوند)

این اجزا در محصول فعلی/برنامه مهاجرت هستند ولی NOTICE کاملشان هنوز
جمع نشده؛ تا تکمیل، ادعای انطباق کامل لایسنس نمی‌شود:

- **PySide6** — لایسنس Qt/PySide6 در نسخه ویندوز فعلی (LGPL و الزام
  جایگزین‌پذیری/لینک)؛ با مهاجرت به Flutter ممکن است حذف شود، ولی تا
  وقتی در باینری هست NOTICE لازم دارد.
- **paramiko** — لایسنس و وابستگی‌هایش (TIP SSH) و NOTICE متناظر.
- همچنین در ممیزی مرحله صفر شکاف NOTICE برای Blackdey ثبت شده بود؛
  موتور Geph در 3.0.20 از هسته رسمی خودش ساخته می‌شود (بخش زیر)؛
  Foxy/WireGuard حذف شده‌اند و برنمی‌گردند.

## قاعده جاری

هر هسته/کتابخانه‌ای که به اسکلت وصل می‌شود، همان‌جا سه چیز همراهش
می‌آید: متن کامل لایسنس، انتساب در این فایل، و ثبت محل اتصال در
`docs/NATIVE-BRIDGE.md`. باینری بدون لایسنس وندور نمی‌شود.
- **Psiphon tunnel-core (TIP PoW): GNU GPL v3**، اثر Psiphon Labs
  (https://github.com/Psiphon-Labs/psiphon-tunnel-core). در اندروید
  همان AAR پین‌شده نسخه فعلی (`psiphontunnel-2.0.44.aar`، با
  SHA-256 بررسی‌شده در CI) با اسکریپت `scripts/isolate_psiphon_aar.py`
  ایزوله می‌شود (`libgojni.so` ← `libgopsi.so`) و در پروسس `:uacpow`
  اجرا می‌شود؛ در ویندوز هلپر `uac-psiphon.exe` از سورس
  `winfork/pow_helper` در CI ساخته می‌شود. فهرست سرورها
  (`server_entries.txt`) از دارایی خود ریپو می‌آید. متن NOTICE
  شخص ثالث ریپو (`THIRD_PARTY_NOTICES.md`) همراه بسته می‌آید.

## Tor + WebTunnel (3.0.15)

- **Tor daemon: BSD-3-Clause**, اثر The Tor Project
  (https://www.torproject.org). در اندروید `libtor.so` + `libwebtunnel.so`
  از jniLibs خود ریپو و پل‌ها/geoip از assets خود ریپو بسته‌بندی می‌شوند؛
  در ویندوز Tor Expert Bundle نسخه پین‌شده 16.0.4 از dist رسمی Tor
  (`dist.torproject.org`) در CI گرفته می‌شود و `tor.exe`/`lyrebird.exe`/
  DLLها/geoip کنار رانر قرار می‌گیرند. متن کامل لایسنس:
  `docs/licenses/tor-BSD-3-Clause.txt` و داخل هر دو بسته.
- منطق هماهنگ‌کننده Tor (اسکن پل، fragment fallback، حافظه پل سالم،
  DomesticDirect/SocksSplit) از برنامه اصلی TipsTopNetwork/UAC
  (AGPLv3، Floxu1) اقتباس شده است.
- Xray در ۱۸ دسامبر ۲۰۲۶ حذف شده بود و ۲۰ دسامبر ۲۰۲۶ با دستور
  صریح آرمین («آره برگردون») به TipFree اندروید برگشت؛ بخش زیر.

## Geph (3.0.20)

- **geph5-client: MPL-2.0**، اثر Geph (https://github.com/geph-official/geph5).
  باینری از سورس رسمی با تگ `geph5-client-v0.5.5` و کامیت پین‌شده
  `cf2d90fbbd933b145c6fe1e426b4c908cdb9ca35` در CI ساخته می‌شود
  (`libgeph.so` برای هر سه ABI اندروید و `geph5-client.exe` ویندوز)؛
  هیچ باینری ناشناخته‌ای دانلود نمی‌شود و در سورس هیچ تغییری داده
  نشده است. `binaries/geph5-client/Cargo.toml` آپ‌استریم
  `license = "MPL-2.0"` اعلام می‌کند و README آپ‌استریم می‌گوید کد
  عموماً MPL-2.0 است و بعضی کتابخانه‌های سطح پایین ISC هستند.
  متن کامل MPL-2.0 در هر دو بسته می‌آید:
  `assets/licenses/geph-MPL-2.0.txt` در APK و
  `licenses/geph-MPL-2.0.txt` در بسته ویندوز؛ CI وجود و معتبربودنش
  را چک می‌کند. سورس متناظر همان ریپوی رسمی با کامیت بالاست.
- جدول broker و کلیدهای عمومی آن از `geph5-app/default-config.yaml`
  همان تگ آپ‌استریم عیناً گرفته شده‌اند؛ سرور/کانفیگ ساختگی وجود
  ندارد و حساب رایگان از خود شبکه Geph با اثبات کار ساخته می‌شود.

## Xray و بازگشت موتورهای کامل (3.0.25، ۲۰ دسامبر ۲۰۲۶)

- تصمیم «نسخه تمیز» لغو شد: Xray و TIP Direct و Clean IP و
  GameDNS و ابزارهای برنامه اصلی (اسکنر SNI، اسکن گسترده MASQUE،
  تشخیص اپراتور، مراحل شفاف اتصال، تنظیمات موتور و پشتیبانی) به
  TipFree اندروید برگشتند. نام برنامه اصلی به مشتری نشان داده
  نمی‌شود؛ انتساب در کد و همین فایل حفظ می‌شود.
- **Xray-core: MPL-2.0** (https://github.com/XTLS/Xray-core)؛
  باینری `libxray.so` و AAR ‏`libv2ray-native-tun.aar` از دارایی
  خود همین ریپو بسته‌بندی می‌شوند و متن کامل MPL-2.0 در
  `assets/licenses/xray-MPL-2.0.txt` داخل APK می‌آید؛ CI وجودش
  را چک می‌کند.
- منطق موتورها و اسکنرها از برنامه اصلی TipsTopNetwork/UAC
  (AGPL-3.0، اثر Floxu1،
  https://github.com/Floxu1/UAC-SNI-Spoofer-Android) اقتباس شده
  و سورس متناظر همین ریپو است.

## امکانات 3.0.25 (۲۰ دسامبر ۲۰۲۶)

- **ZXing core 3.5.3: Apache-2.0** (https://github.com/zxing/zxing)
  برای اسکن و ساخت QR کانفیگ Xray؛ تنها وابستگی تازه این مرحله.
  متن کامل Apache-2.0 باید همراه APK بیاید (قدم بسته‌بندی CI).
- لیست کانفیگ خودکار از مخزن عمومی patterniha/Free-Configs
  (MIT) فقط در زمان اجرا توسط کاربر دریافت می‌شود و داخل برنامه
  بسته‌بندی نشده است.
