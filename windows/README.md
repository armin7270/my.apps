# TipsTopNetwork — Windows (skeleton)

طرح و اسکلت اولیه نسخه ویندوز. اول **DESIGN.md** را بخوان.

- `settings.gradle.kts` / `build.gradle.kts` — پروژه Gradle با ماژول `:desktop`
- `desktop/` — اپ Compose Desktop؛ صفحه اصلی استاتیک با تم برند در
  `desktop/src/main/kotlin/com/tipstopnetwork/desktop/Main.kt`
- `build-windows.yml.draft` — پیش‌نویس ورک‌فلوی گیت‌هاب اکشن برای ساخت EXE
  (عمداً خارج از `.github/workflows` است تا فعال نشود)

اجرا روی ویندوز (وقتی ریپو ساخته شد):
`gradlew.bat :desktop:run` برای اجرا، و `:desktop:packageReleaseExe` برای خروجی نصبی.
