<div align="center">

# TipsTopNetwork — اندروید

**کلاینت اندرویدی TipsTopNetwork: سه موتور اتصال در یک برنامه دوزبانه — Xray با کانفیگ خودکار، Tor با پل‌های WebTunnel و UAC PoW (سایفون روی WARP)**

![Android](https://img.shields.io/badge/Android-7.0%2B-green?style=flat-square&logo=android&logoColor=white)
![targetSdk](https://img.shields.io/badge/targetSdk-35-blue?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-Compose-purple?style=flat-square&logo=kotlin)
![License](https://img.shields.io/badge/License-AGPLv3-blue?style=flat-square)

**فارسی** · [English](./README.en.md)

</div>

---

<div dir="rtl">

## معرفی

TipsTopNetwork یک کلاینت متن‌باز اندروید است که از `VpnService` و پردازش بومی TUN استفاده می‌کند و بر پایه پروژه متن‌باز **UAC SNI Spoofer** ساخته شده است (به بخش «مجوز و اعتبار» در پایین مراجعه کنید).

| | موتور ۱ — `Xray` | موتور ۲ — `Tor` | موتور ۳ — `UAC PoW` |
|---|---|---|---|
| هسته | `Xray` (‏VLESS / VMess / Trojan) | `Tor` + پل‌های `WebTunnel` | `Aether` (‏Rust، ‏WARP MASQUE h2) + `Psiphon` |
| نیاز به کانفیگ | ندارد (حالت خودکار)؛ کانفیگ خودتان هم کار می‌کند | ندارد | ندارد |
| مناسب برای | سریع‌ترین استفاده روزمره | وقتی مسیرهای دیگر بسته‌اند | خطوطی که کانفیگ‌ها مدام از کار می‌افتند |

## امکانات

- **سه موتور اتصال** با انتخاب‌گر متحرک در صفحه خانه و جایگزینی خودکار مسیر در صورت قطعی
- **کانفیگ خودکار یک‌لمسی در Xray:** تشخیص اپراتور، دریافت لیست کانفیگ، تست و رتبه‌بندی آی‌پی تمیز، پشتیبانی ECH
- **کانفیگ‌های شخصی** (VLESS / VMess / Trojan) از فایل، متن، کلیپ‌بورد، QR یا لینک اشتراک
- **رابط کاملاً دوزبانه فارسی/انگلیسی** با چیدمان راست‌به‌چپ و چپ‌به‌راست و تغییر زبان فوری از کشوی کناری (FA/EN)
- **تم روشن و تیره** (تیره / روشن / سیستم) با پالت آبی برند TipsTopNetwork و طراحی شیشه‌ای Liquid Glass
- **تونل جداگانه (Split tunneling)**، حالت تونل یا پروکسی SOCKS محلی، سایت‌های ایرانی مستقیم
- **کارت خلاصه اشتراک** در صفحه کانفیگ‌ها با نام و وضعیت پروفایل انتخاب‌شده
- نمایش زنده پینگ، ترافیک، آی‌پی و کشور خروجی؛ کاشی تنظیمات سریع اندروید

## پیش‌نیازهای ساخت

| مورد | نسخه |
|---|---|
| اندروید (اجرا) | 7.0 به بالا (API 24) |
| JDK | 17 |
| Android SDK / NDK | 35 / `26.3.11579264` |
| Rust | برای ساخت `core/aether` و `core/direct` |

## ساخت از سورس

```bash
./gradlew :app:assembleDebug
# خروجی: app/build/outputs/apk/debug/
```

ساخت نسخه Release به فایل `signing.properties` در ریشه پروژه نیاز دارد با کلیدهای
`storeFile` ،`storePassword` ،`keyAlias` و `keyPassword` که به کی‌استور خودتان اشاره کنند.
راهنمای گام‌به‌گام کامل ساخت روی کامپیوتر شخصی در [BUILD-ON-PC.md](./BUILD-ON-PC.md) آمده است.

## مجوز و اعتبار (License & Attribution)

این پروژه تحت مجوز **GNU AGPLv3** منتشر شده است. متن کامل مجوز در فایل [LICENSE](./LICENSE) است.

**این برنامه بر پایه پروژه متن‌باز [UAC SNI Spoofer](https://github.com/Floxu1/UAC-SNI-Spoofer-Android) ساختهٔ [Floxu1](https://github.com/Floxu1) توسعه یافته است.** استفاده، تغییر و انتشار مجدد این کد فقط طبق شرایط AGPLv3 مجاز است؛ هنگام توزیع نسخه‌های تغییریافته، ارائه سورس متناظر و حفظ اطلاعیه‌های کپی‌رایت الزامی است.

مجوز کتابخانه‌ها و موتورهای جانبی (Xray، Psiphon، Tor و…) در [THIRD_PARTY_NOTICES.md](./THIRD_PARTY_NOTICES.md) درج شده است.

</div>

---

## English

**TipsTopNetwork** is an open-source Android client with three connection engines in one bilingual app: **Xray** with one-tap automatic configuration, **Tor** over WebTunnel bridges, and **UAC PoW** (Psiphon over WARP). It features a full Persian/English interface with RTL/LTR layouts, light/dark themes with the TipsTopNetwork blue Liquid Glass design, split tunneling, and live connection stats.

Build: `./gradlew :app:assembleDebug` (JDK 17, Android SDK 35, NDK `26.3.11579264`, Rust for the native cores). See [BUILD-ON-PC.md](./BUILD-ON-PC.md) for the full step-by-step guide.

### License & attribution

Licensed under the **GNU AGPLv3** — see [LICENSE](./LICENSE).

**Based on the open-source project [UAC SNI Spoofer](https://github.com/Floxu1/UAC-SNI-Spoofer-Android) by [Floxu1](https://github.com/Floxu1).** Redistribution of modified versions must comply with AGPLv3, including publishing the corresponding source and preserving copyright notices. Third-party licenses are listed in [THIRD_PARTY_NOTICES.md](./THIRD_PARTY_NOTICES.md).
