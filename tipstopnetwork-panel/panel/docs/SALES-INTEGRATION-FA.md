# قرارداد اتصال ربات/سایت فروش به پنل TipsTopNetwork (API فروش v1)

این سند قرارداد فنی بین **ربات/سایت فروش** و **پنل** است. پنل روی اکانت
کلودفلر فروشنده نصب است؛ ربات فروش با یک کلید API کاربر می‌سازد، تمدید
می‌کند و غیرفعال می‌کند. این سند را به چت/توسعه‌دهنده‌ی ربات بدهید؛
خودِ کلید را هرگز داخل سند، کد یا چت نگذارید.

## آدرس پایه و احراز هویت

```
Base URL:  https://<panel-host>/<SECURE_PATH>/api/v1
Auth:      Authorization: Bearer <API_KEY>
```

- `<panel-host>` دامنه Worker پنل فروشنده است (مثلاً
  `tipstopnetwork-panel.<account>.workers.dev` یا دامنه اختصاصی او).
- `<SECURE_PATH>` همان مسیر مخفی پنل است؛ جزئی از آدرس است، پس کل
  Base URL را مثل یک راز نگه دارید.
- کلید API با `ttn_` شروع می‌شود، در پنل (بخش «API فروش»، فقط مالک)
  ساخته می‌شود و **فقط یک بار** نشان داده می‌شود. در پنل فقط هش آن
  ذخیره است؛ اگر گم شد باید کلید جدید ساخته شود (کلید قبلی باطل
  می‌شود).
- کلید فقط و فقط در **Secretهای Worker ربات فروش** ذخیره شود
  (مثلاً `PANEL_API_KEY` و `PANEL_API_BASE`)؛ نه در کد، نه در D1، نه در
  پیام به مشتری یا ادمین.

## اندپوینت‌ها

| متد | مسیر | بدنه | پاسخ موفق |
|---|---|---|---|
| POST | `/users` | `{name, plan?, days?, quotaGB?, note?}` | `201 {success, user, links}` |
| GET | `/users` | — | `200 {success, users[]}` |
| GET | `/users/:id` | — | `200 {success, user}` |
| POST | `/users/:id/renew` | `{days}` | `200 {success, user, links}` |
| POST | `/users/:id/disable` | — | `200 {success, user}` |
| POST | `/users/:id/enable` | — | `200 {success, user}` |

- `plan` یکی از `"1m" | "3m" | "6m" | "12m"` است و روز/حجم را از پلن‌های
  ویرایش‌شده‌ی داخل پنل می‌گیرد. مقدار صریح `days` (۱ تا ۳۶۵۰) یا
  `quotaGB` (≥ ۰؛ صفر یعنی نامحدود) همیشه بر پلن اولویت دارد.
- `name` اجباری است (حداکثر ۱۰۰ نویسه)؛ `note` اختیاری (حداکثر ۲۰۰).
- آبجکت `user`: `{id, name, enabled, expiresAt, quotaGB, usedBytes}`
  — `expiresAt` میلی‌ثانیه epoch یا `null` (بدون انقضا)، `quotaGB`
  عدد یا `null` (نامحدود). UUID و رمز Trojan و توکن اشتراک عمداً در
  پاسخ API نیستند.
- آبجکت `links` (فقط در ساخت و تمدید): `{raw, normal, fragment}` —
  لینک‌های کامل اشتراک. برای تحویل به مشتری معمولاً **`links.raw`**
  کافی است؛ هر سه لینک به همان کاربر اشاره می‌کنند.
- تمدید از **پایان فعلی** حساب می‌شود اگر هنوز منقضی نشده باشد، وگرنه
  از همین حالا؛ کاربر غیرفعال هم با تمدید دوباره فعال می‌شود. لینک
  اشتراک در تمدید عوض نمی‌شود.
- حذف کاربر در API وجود ندارد (عمدی)؛ برای برگشت وجه و قطع دسترسی از
  `disable` استفاده کنید.

## خطاها

پاسخ خطا همیشه `{success:false, error:"..."}` است:

| کد | معنی | رفتار ربات |
|---|---|---|
| 400 | بدنه نامعتبر (پلن ناشناخته، روز خارج از بازه، نام خالی) | سفارش را نگه دارید و به ادمین خبر دهید؛ تکرار خودکار نزنید |
| 401 | کلید اشتباه/باطل/تنظیم‌نشده | به ادمین هشدار دهید (کلید عوض شده)؛ تحویل را متوقف کنید |
| 404 | کاربر یا مسیر پیدا نشد | شناسه ذخیره‌شده در D1 را بررسی کنید |
| 405 | متد اشتباه | باگ ربات است |
| 429 | سقف نرخ یا قفل تلاش ناموفق | به اندازه هدر `Retry-After` (ثانیه) صبر کنید |
| 500 | خطای داخلی پنل | با فاصله و حداکثر چند بار تلاش مجدد |

محدودیت نرخ: حداکثر **۱۲۰ درخواست در دقیقه از هر IP** و قفل ۱۵
دقیقه‌ای IP بعد از ۱۰ کلید اشتباه. ربات فروش معمولاً خیلی پایین‌تر از
این سقف است؛ اگر 429 گرفتید یعنی یا حلقه تکرار دارید یا کلید اشتباه
است.

## کد نمونه (Worker ربات فروش)

```js
// env.PANEL_API_BASE = "https://<panel-host>/<SECURE_PATH>/api/v1"  (secret)
// env.PANEL_API_KEY  = "ttn_..."                                     (secret)

async function panelApi(env, method, path, body) {
  const res = await fetch(`${env.PANEL_API_BASE}${path}`, {
    method,
    headers: {
      Authorization: `Bearer ${env.PANEL_API_KEY}`,
      ...(body ? { 'Content-Type': 'application/json' } : {})
    },
    body: body ? JSON.stringify(body) : undefined
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok || !data.success) {
    const err = new Error(`panel ${method} ${path} -> ${res.status}: ${data.error || ''}`);
    err.status = res.status;
    err.retryAfter = Number(res.headers.get('Retry-After') || 0);
    throw err;
  }
  return data;
}

// ۱) بعد از تأیید پرداخت: ساخت کاربر و تحویل لینک
async function deliverNewOrder(env, order) {
  // order: { id, customerName, plan: '1m'|'3m'|'6m'|'12m' }
  const { user, links } = await panelApi(env, 'POST', '/users', {
    name: order.customerName,
    plan: order.plan,
    note: `order:${order.id}`
  });
  // شناسه کاربر پنل را روی همان سفارش ذخیره کنید (برای تمدید/قطع/وضعیت)
  await env.DB.prepare('UPDATE orders SET panel_user_id = ? WHERE id = ?')
    .bind(user.id, order.id).run();
  return links.raw; // همین را به مشتری بفرستید
}

// ۲) تمدید سفارش موجود
async function renewOrder(env, order, days) {
  const { user, links } = await panelApi(
    env, 'POST', `/users/${order.panel_user_id}/renew`, { days });
  return { expiresAt: user.expiresAt, link: links.raw }; // لینک همان قبلی است
}

// ۳) برگشت وجه / قطع دسترسی
async function disableOrder(env, order) {
  await panelApi(env, 'POST', `/users/${order.panel_user_id}/disable`);
}

// ۴) بررسی وضعیت (مثلاً برای دکمه «وضعیت اشتراک من»)
async function orderStatus(env, order) {
  const { user } = await panelApi(env, 'GET', `/users/${order.panel_user_id}`);
  const active = user.enabled
    && (user.expiresAt === null || user.expiresAt > Date.now());
  return { active, expiresAt: user.expiresAt, quotaGB: user.quotaGB, usedBytes: user.usedBytes };
}
```

## جریان پیشنهادی سفارش (polling و تحویل)

1. مشتری سفارش می‌دهد و رسید/پرداخت ثبت می‌شود؛ سفارش در D1 با وضعیت
   `pending` می‌ماند و **هنوز کاربری در پنل ساخته نمی‌شود**.
2. ادمین پرداخت را تأیید می‌کند (یا درگاه، موفقیت را اعلام می‌کند)؛
   فقط در همین لحظه ربات `POST /users` می‌زند.
3. پاسخ موفق ⇒ `panel_user_id` و لینک تحویلی روی سفارش ذخیره و برای
   مشتری ارسال می‌شود؛ وضعیت سفارش `delivered`.
4. اگر ساخت کاربر خطا داد (شبکه/429/500)، سفارش `paid` ولی تحویل‌نشده
   می‌ماند و یک کار دوره‌ای (cron/polling هر چند دقیقه) فقط سفارش‌های
   `paid` بدون `panel_user_id` را دوباره تلاش می‌کند؛ بعد از چند تلاش
   ناموفق به ادمین خبر می‌دهد. مشتری نباید برای خطای پنل دوباره پول
   بدهد.
5. یادآوری انقضا و وضعیت را از `GET /users/:id` بگیرید، نه از حدس
   ربات؛ منبع حقیقت پنل است.

## نکته حیاتی: تکرارناپذیری (Idempotency)

API ساخت کاربر **idempotent نیست**: هر `POST /users` موفق یک کاربر تازه
می‌سازد. پس:

- قبل از ساخت، روی سفارش قفل/وضعیت بگذارید تا دو تأیید هم‌زمان دو
  کاربر نسازند.
- بلافاصله بعد از پاسخ موفق، `user.id` را در D1 روی سفارش ذخیره کنید؛
  وجود `panel_user_id` یعنی «ساخته شده» و تلاش مجدد نباید دوباره
  بسازد.
- اگر پاسخ ساخت در شبکه گم شد (timeout بعد از ارسال)، اول
  `GET /users` بگیرید و دنبال کاربری با همان `note` سفارش
  (`order:<id>`) بگردید؛ فقط اگر نبود دوباره بسازید.
- تمدید هم با تکرار، روز اضافه می‌کند؛ تمدید را فقط یک بار به ازای هر
  پرداخت اعمال کنید و روی سفارش علامت بزنید.

## امنیت اتصال

- کلید API و Base URL (شامل مسیر مخفی) فقط در Secretهای Worker ربات؛
  هرگز در کد منبع، D1، لاگ، پیام تلگرام یا اسکرین‌شات.
- اگر کلید لو رفت: مالک در پنل کلید را باطل/جدید می‌کند و Secret ربات
  به‌روز می‌شود؛ کلید قبلی همان لحظه از کار می‌افتد.
- لینک اشتراک مشتری حکم رمز اوست؛ فقط برای خودش بفرستید.
- ربات هیچ‌وقت نباید کلید یا مسیر مخفی را در پاسخ به مشتری یا در
  endpoint عمومی خودش برگرداند.
