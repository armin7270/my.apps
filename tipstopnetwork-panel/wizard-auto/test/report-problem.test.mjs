import test from 'node:test';
import assert from 'node:assert';
import { readFileSync } from 'node:fs';

const surfaces = [
  ['wizard', new URL('../src/index.html', import.meta.url)],
  ['panel', new URL('../../panel/src/assets/panel/script.js', import.meta.url)]
];

function loadReport(url) {
  const source = readFileSync(url, 'utf8');
  const start = source.indexOf('/* TC_REPORT_PROBLEM_START */');
  const end = source.indexOf('/* TC_REPORT_PROBLEM_END */');
  assert.ok(start >= 0 && end > start, 'report block markers exist');
  const block = source.slice(start, end);
  return new Function(block + '; return { tcMaskProblemReport, tcBuildProblemReport };')();
}

const secrets = [
  'hunter2-secret',
  'cf-token-value-1234567890',
  'api-key-value-1234567890',
  'bearer-token-value',
  'session-cookie-value',
  '11111111-2222-4333-8444-555555555555',
  'user@example.com',
  '+98 912 345 6789',
  '09123456789',
  '203.0.113.77',
  'AbCdEfGh12345678',
  'trojan-password-value'
];
const dirtyLog = [
  'password=hunter2-secret token: cf-token-value-1234567890 api_key=api-key-value-1234567890',
  'Authorization: Bearer bearer-token-value',
  'Cookie: session=session-cookie-value; theme=dark',
  'uuid 11111111-2222-4333-8444-555555555555 email user@example.com phone +98 912 345 6789 mobile 09123456789 ip 203.0.113.77',
  'panel https://private-panel.example.workers.dev/AbCdEfGh12345678/panel',
  'sub https://example.com/AbCdEfGh12345678/sub/raw?token=cf-token-value-1234567890',
  'generic https://example.com/path?token=cf-token-value-1234567890&ok=1',
  'vless://11111111-2222-4333-8444-555555555555@203.0.113.77:443?security=tls#DE%20Clean%20IP',
  'trojan://trojan-password-value@example.com:443?security=tls#FR'
].join('\n');

for (const [name, url] of surfaces) {
  test(name + ' problem report masks every secret category', () => {
    const { tcMaskProblemReport, tcBuildProblemReport } = loadReport(url);
    const masked = tcMaskProblemReport(dirtyLog);
    for (const secret of secrets) assert.ok(!masked.includes(secret), name + ' leaked ' + secret);
    assert.match(masked, /\*\*\*/);
    assert.match(masked, /vless:\/\/\*\*\* #DE Clean IP/);
    assert.match(masked, /trojan:\/\/\*\*\* #FR/);
    assert.match(masked, /https:\/\/example\.com\/path\?token=\*\*\*&ok=1/);

    const report = tcBuildProblemReport({
      app: 'TipCloud ' + name + ' وب',
      version: '1.2.4',
      device: 'Test Phone / Android 15 · Chrome',
      network: 'Wi-Fi',
      status: 'پنل باز است؛ اتصال کانفیگ بررسی نشده',
      time: '2027-01-01T10:00:00+03:30 (Asia/Tehran)',
      log: dirtyLog
    });
    assert.match(report, /^TipsTopNetwork — گزارش مشکل\nاپ: /);
    assert.match(report, /--- لاگ \(ماسک‌شده، حداکثر ۳۰۰ خط آخر\) ---/);
    assert.match(report, /--- پایان گزارش ---$/);
    for (const secret of secrets) assert.ok(!report.includes(secret), name + ' report leaked ' + secret);
  });

  test(name + ' problem report caps log at 300 lines and names empty log', () => {
    const { tcBuildProblemReport } = loadReport(url);
    const log = Array.from({ length: 305 }, (_, i) => 'line-' + (i + 1)).join('\n');
    const report = tcBuildProblemReport({ app: 'TipCloud', version: '1', device: 'x', network: 'Wi-Fi', status: 'قطع', log });
    assert.ok(!report.includes('line-5\n'));
    assert.ok(report.includes('line-6\n'));
    assert.ok(report.includes('line-305'));
    const empty = tcBuildProblemReport({ app: 'TipCloud', version: '1', device: 'x', network: 'Wi-Fi', status: 'قطع', log: '' });
    assert.match(empty, /--- لاگ \(ماسک‌شده، حداکثر ۳۰۰ خط آخر\) ---\nلاگی ثبت نشده\n--- پایان گزارش ---/);
  });
}
