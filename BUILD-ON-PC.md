<div dir="rtl">

# راهنمای ساخت TipsTopNetwork روی کامپیوتر شخصی

این راهنما برای ساخت (بیلد) پروژه روی کامپیوتر خودتان (آرمین) نوشته شده است.
ترتیب مراحل مهم است؛ از بالا به پایین انجام دهید.

## ۱) نصب JDK 17

- JDK نسخه **17** را نصب کنید (مثلاً Temurin 17 از Adoptium یا همان JDK داخلی Android Studio).
- در ترمینال بررسی کنید:

```bash
java -version   # باید 17.x باشد
```

## ۲) نصب Android Studio و SDK

1. Android Studio را نصب و یک بار اجرا کنید.
2. از **Settings → Languages & Frameworks → Android SDK** این موارد را نصب کنید:
   - **SDK Platform 35** (Android 15)
   - **Build-Tools 35.0.0**
   - **NDK (Side by side) نسخه `26.3.11579264`** — دقیقاً همین نسخه؛ از تب SDK Tools تیک «Show Package Details» را بزنید تا بتوانید نسخه دقیق را انتخاب کنید.
   - CMake 3.22.1 (از SDK Tools).
3. فایل `local.properties` در ریشه پروژه باید مسیر SDK را داشته باشد (Android Studio معمولاً خودش می‌سازد):

```properties
sdk.dir=C:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
```

## ۳) نصب Rust

هسته‌های بومی `core/aether` و `core/direct` با Rust ساخته می‌شوند:

```bash
# از https://rustup.rs نصب کنید، بعد:
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
```

## ۴) باز کردن پروژه

- پوشه پروژه (`tipstopnetwork-app`) را روی کامپیوتر کپی کنید.
- در Android Studio گزینه **Open** را بزنید و ریشه پروژه (جایی که `settings.gradle.kts` هست) را انتخاب کنید.
- صبر کنید Gradle Sync تمام شود.

## ۵) ساخت کی‌استور و signing.properties (فقط برای Release)

> نکته: در این نسخه از پروژه فایل `signing.properties.example` وجود ندارد؛ فایل را دستی بسازید.

```bash
keytool -genkeypair -v -keystore tipstopnetwork.keystore -alias tipstopnetwork ^
  -keyalg RSA -keysize 2048 -validity 10000
```

بعد فایل `signing.properties` را در **ریشه پروژه** بسازید (این فایل و کی‌استور را هرگز در گیت عمومی منتشر نکنید):

```properties
storeFile=tipstopnetwork.keystore
storePassword=<رمز کی‌استور>
keyAlias=tipstopnetwork
keyPassword=<رمز کلید>
```

`storeFile` نسبت به پوشه‌ای که `signing.properties` در آن است resolve می‌شود.

## ۶) ⚠️ بازسازی دو کتابخانه بومی آماده (قبل از Release الزامی)

دو فایل `.so` آماده هنوز مسیر پکیج قدیمی (`com/uacspoofer/mobile`) را داخل خودشان دارند و با پکیج جدید `com.tipstopnetwork.app` در زمان اجرا خطای class-not-found می‌دهند:

- `libhev-socks5-tunnel.so` — رله TUN برای Tor و PoW
- `libzeptun-jni.so` — بک‌اند آزمایشی Zeptun

سورس‌ها و اسکریپت‌هایشان در فاز برندینگ به‌روز شده‌اند؛ قبل از انتشار باید دوباره ساخته شوند:

- hev: اسکریپت `scripts/vendor-hev-socks5-tunnel.ps1` (ویندوز، با NDK)
- zeptun: دستورالعمل ساخت در `core/zeptun/README.md`
- هسته‌های Aether و Direct (JNI آن‌ها از سورس کامپایل می‌شود و مشکلی ندارند): `core/build-android.ps1` یا `core/build-android.sh`

برای بیلد Debug روزمره و تست اولیه، می‌توانید اول بدون این مرحله جلو بروید، ولی **Tor/PoW و Zeptun تا بازسازی این دو فایل کار نمی‌کنند**.

## ۷) اولین بیلد

ویندوز:

```bat
gradlew.bat :app:assembleDebug
```

لینوکس/مک:

```bash
./gradlew :app:assembleDebug
```

خروجی در `app/build/outputs/apk/debug/` ساخته می‌شود.
برای Release:

```bash
./gradlew :app:assembleRelease
# خروجی: app/build/outputs/apk/release/TipsTopNetwork-1.0.0-<abi>.apk
```

## ۸) نصب روی گوشی

```bash
adb install -r app/build/outputs/apk/debug/TipsTopNetwork-1.0.0-arm64-v8a-debug.apk
```

(نام دقیق فایل را از پوشه خروجی بردارید؛ یا APK را مستقیم روی گوشی کپی و نصب کنید.)

## ۹) کارهای باقی‌مانده بعد از اولین بیلد موفق

- [ ] بازسازی `libhev-socks5-tunnel.so` و `libzeptun-jni.so` (مرحله ۶) و تست Tor/PoW
- [ ] ساخت ریپوی گیت‌هاب خودتان (`TipsTopNetwork/TipsTopNetwork`)، بعد در
      `app/src/main/java/com/tipstopnetwork/app/update/AppUpdateManager.kt`
      ثابت `UPDATE_CHECK_ENABLED` را `true` کنید تا آپدیتر داخل برنامه فعال شود
      (تا آن موقع آپدیتر عمداً خاموش است و به ریپوی سازنده اصلی وصل نمی‌شود).
- [ ] تست کنتراست آیکون‌های نوار وضعیت (Status Bar) در حالت روشن روی گوشی واقعی
      (منطق آن در `MainActivity.applySystemBarStyle` پیاده شده و نیاز به تأیید بصری دارد).
- [ ] نقشه راه اشتراک: مدل فعلی کانفیگ (`ProxyProfile`) فیلد انقضا و حجم اشتراک ندارد؛
      کارت اشتراک فعلاً نام + وضعیت را نشان می‌دهد. برای نمایش «روزهای باقی‌مانده» و
      «نوار پیشرفت مصرف» باید اول هدر `subscription-userinfo` هنگام ایمپورت اشتراک
      ذخیره شود و به مدل اضافه گردد.
- [ ] تأیید نهایی آیکون لانچر روی گوشی (آیکون نهایی در `app/src/main/res/mipmap-*` قرار گرفته است).

</div>
