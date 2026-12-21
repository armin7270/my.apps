// Generate single-file, fully-mocked previews (panel + login).
// Armin previews ONLY single self-contained HTML files; external assets
// do not load in his preview, and every fetch/navigation is mocked so
// scrolling/clicking/toggling produces zero errors.
import { readFileSync, writeFileSync } from 'fs';
import { join, dirname } from 'path';
import { fileURLToPath } from 'url';
import pkg from '../package.json' with { type: 'json' };
import { previewSettings, previewBody } from './preview-mock-data.js';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const icon = readFileSync(join(root, 'src/assets/favicon.ico')).toString('base64');

const badge = `<div id="ttn-preview-badge" role="note"><span>پیش‌نمایش Mock</span><button type="button" aria-label="بستن" onclick="this.parentElement.remove()">×</button></div>
<style>
#ttn-preview-badge{position:relative;z-index:5;width:fit-content;margin:10px auto 0;display:flex;align-items:center;gap:8px;
padding:6px 8px 6px 13px;border-radius:999px;background:rgba(10,24,44,.88);color:#EAF1F9;
border:1px solid rgba(124,192,248,.5);font:800 11.5px Vazirmatn,Rubik,system-ui,sans-serif;
box-shadow:0 12px 26px -12px rgba(0,0,0,.5);backdrop-filter:blur(14px) saturate(170%);-webkit-backdrop-filter:blur(14px) saturate(170%)}
#ttn-preview-badge button{width:22px;height:22px;border-radius:50%;border:1px solid rgba(255,255,255,.35);
background:rgba(255,255,255,.12);color:#fff;font-size:15px;line-height:1;cursor:pointer;padding:0}
</style>`;

const panelMock = `<script>
/* PREVIEW MOCK — intercepts EVERY fetch; no real network, account or credentials. */
(function () {
  var settings = ${JSON.stringify(previewSettings)};
  var body = ${JSON.stringify(previewBody)};
  settings.panelVersion = '${pkg.version}';
  var seg = window.location.pathname.split('/')[1] || '';
  settings.securePath = /\\/panel\\/?$/.test(window.location.pathname) && seg ? decodeURIComponent(seg) : 'preview';
  body.proxySettings = settings;
  body.role = 'owner';
  body.username = 'owner@preview.local';
  var now = Date.now(), GB = 1024 * 1024 * 1024;
  var mockUsers = [
    { id: 'u1', name: 'علی رضایی', uuid: '11111111-1111-4111-8111-111111111111', trojanPassword: 'preview1', subToken: 'preview-token-1', enabled: true, expiresAt: now + 23 * 86400000, createdAt: now - 7 * 86400000, note: 'پلن یک‌ماهه', quotaBytes: 50 * GB, usedBytes: 12.4 * GB },
    { id: 'u2', name: 'Sara', uuid: '22222222-2222-4222-8222-222222222222', trojanPassword: 'preview2', subToken: 'preview-token-2', enabled: true, expiresAt: now + 3 * 86400000, createdAt: now - 27 * 86400000, note: '', quotaBytes: 20 * GB, usedBytes: 18.9 * GB },
    { id: 'u3', name: 'مشتری قدیمی', uuid: '33333333-3333-4333-8333-333333333333', trojanPassword: 'preview3', subToken: 'preview-token-3', enabled: true, expiresAt: now - 2 * 86400000, createdAt: now - 32 * 86400000, note: '', quotaBytes: null, usedBytes: 3.1 * GB }
  ];
  var mockPlans = [
    { id: '1m', label: '۱ ماهه', days: 30, quotaGB: 50 },
    { id: '3m', label: '۳ ماهه', days: 90, quotaGB: 150 },
    { id: '6m', label: '۶ ماهه', days: 180, quotaGB: 300 },
    { id: '12m', label: '۱۲ ماهه', days: 365, quotaGB: 600 }
  ];
  var mockApiKey = { hasKey: true, createdAt: now - 2 * 86400000, lastUsedAt: now - 3600000 };
  var mockAdmins = [
    { username: 'owner@preview.local', role: 'owner', createdAt: now - 30 * 86400000 },
    { username: 'manager1', role: 'manager', createdAt: now - 5 * 86400000 }
  ];
  window.__TTN_PREVIEW_SETTINGS__ = settings;
  function json(obj) { return new Response(JSON.stringify(obj), { headers: { 'Content-Type': 'application/json' } }); }
  function ok(b, message) { return json({ success: true, status: 200, message: message || 'Preview mock — nothing was sent', body: b === undefined ? null : b }); }
  function qrSvg() {
    var cells = '';
    for (var y = 0; y < 21; y++) for (var x = 0; x < 21; x++) {
      var corner = (x < 7 && y < 7) || (x > 13 && y < 7) || (x < 7 && y > 13);
      var on = corner ? (x % 6 !== 0 && y % 6 !== 0) : ((x * 7 + y * 13 + x * y) % 3 === 0);
      if (on) cells += '<rect x="' + x * 10 + '" y="' + y * 10 + '" width="10" height="10"/>';
    }
    return '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 210 210"><rect width="210" height="210" fill="#fff"/><g fill="#0B1D31">' + cells + '</g></svg>';
  }
  window.fetch = async function (url, opts) {
    var u = String(url && url.url ? url.url : url);
    var method = (opts && opts.method) || 'GET';
    if (u.includes('panel/settings')) return ok(body, 'preview');
    if (u.includes('panel/users')) {
      var uid = u.split('panel/users/')[1];
      if (method === 'GET') return ok({ users: mockUsers });
      if (method === 'POST') {
        var f = {}; try { f = JSON.parse((opts && opts.body) || '{}'); } catch (e) { }
        var nu = { id: 'u' + Date.now(), name: f.name || 'User', uuid: '44444444-4444-4444-8444-444444444444', trojanPassword: 'preview', subToken: 'preview-token-' + Date.now(), enabled: true, expiresAt: f.days ? Date.now() + f.days * 86400000 : null, createdAt: Date.now(), note: f.note || '', quotaBytes: f.quotaGB ? f.quotaGB * GB : null, usedBytes: 0 };
        mockUsers.push(nu); return ok({ user: nu });
      }
      var target = mockUsers.find(function (x) { return x.id === uid; });
      if (method === 'DELETE') { mockUsers = mockUsers.filter(function (x) { return x.id !== uid; }); return ok(null); }
      if (method === 'PUT' && target) {
        var d = {}; try { d = JSON.parse((opts && opts.body) || '{}'); } catch (e) { }
        if (d.renewDays) { target.expiresAt = Math.max(Date.now(), target.expiresAt || 0) + d.renewDays * 86400000; target.enabled = true; }
        if (typeof d.enabled === 'boolean') target.enabled = d.enabled;
        if (d.resetUsage) target.usedBytes = 0;
        return ok({ user: target });
      }
      return ok({ users: mockUsers });
    }
    if (u.includes('panel/admins')) {
      var aname = decodeURIComponent(u.split('panel/admins/')[1] || '');
      if (method === 'GET') return ok({ admins: mockAdmins });
      if (method === 'POST') {
        var af = {}; try { af = JSON.parse((opts && opts.body) || '{}'); } catch (e) { }
        mockAdmins.push({ username: af.username || 'manager', role: af.role || 'manager', createdAt: Date.now() });
        return ok({ admins: mockAdmins });
      }
      if (method === 'DELETE') { mockAdmins = mockAdmins.filter(function (x) { return x.username !== aname; }); return ok({ admins: mockAdmins }); }
      return ok({ admins: mockAdmins });
    }
    if (u.includes('panel/plans')) {
      if (method === 'PUT') {
        var pf = {}; try { pf = JSON.parse((opts && opts.body) || '{}'); } catch (e) { }
        if (Array.isArray(pf.plans) && pf.plans.length) mockPlans = pf.plans;
        return ok({ plans: mockPlans });
      }
      return ok({ plans: mockPlans });
    }
    if (u.includes('panel/api-key')) {
      if (method === 'POST') {
        mockApiKey = { hasKey: true, createdAt: Date.now(), lastUsedAt: null };
        return ok({ apiKey: 'PREVIEW-MOCK-KEY-not-a-real-key', createdAt: mockApiKey.createdAt });
      }
      if (method === 'DELETE') { mockApiKey = { hasKey: false, createdAt: null, lastUsedAt: null }; return ok(null); }
      return ok(mockApiKey);
    }
    if (u.includes('panel/backup')) {
      if (method === 'POST') return ok({ users: mockUsers.length, plans: mockPlans.length });
      return new Response(JSON.stringify({ version: 'preview', exportedAt: new Date().toISOString(), users: mockUsers, plans: mockPlans, settings: {} }, null, 2),
        { headers: { 'Content-Type': 'application/json' } });
    }
    if (u.includes('panel/live-connections')) return ok({ online: 2, now: Date.now(), connections: [
      { ip: '185.51.200.14', country: 'IR', city: 'Urmia', colo: 'FRA', protocol: 'VLESS', firstSeen: Date.now() - 3600000, lastSeen: Date.now() - 20000, count: 12 },
      { ip: '91.98.44.201', country: 'IR', city: 'Tehran', colo: 'AMS', protocol: 'Trojan', firstSeen: Date.now() - 7200000, lastSeen: Date.now() - 300000, count: 4 }
    ] }, 'preview');
    if (u.includes('panel/logs/clear')) return ok({ cleared: true });
    if (u.includes('panel/logs/client')) return ok({ logged: true });
    if (u.includes('panel/logs')) return ok({ entries: [
      { ts: Date.now()-60000, level:'info', msg:'panel started · v${pkg.version} Superset' },
      { ts: Date.now()-30000, level:'ok', msg:'settings loaded from KV' },
      { ts: Date.now()-5000, level:'info', msg:'clean-IP scan applied · countries=DE,FR,US' }
    ]});
    if (u.includes('panel/update-check')) return ok({ current:'${pkg.version}', latest:'${pkg.version}', updateAvailable:false, notes:'preview', wizardVersion:'1.2.1' });
    if (u.includes('panel/update-panel')) return ok({ updated:true, version:'${pkg.version}' });
    if (u.includes('panel/usage')) return ok({ total: 12345, worker: 6789 }, 'preview');
    if (u.includes('panel/my-ip')) return ok({ country: 'Iran', countryCode: 'IR', city: 'Urmia', isp: 'Preview ISP' }, 'preview');
    if (u.includes('geojs.io')) return json({ ip: '203.0.113.10' });
    if (u.includes('icanhazip.com')) return new Response('203.0.113.11\\n', { headers: { 'Content-Type': 'text/plain' } });
    if (u.includes('raw.githubusercontent.com')) return json({ version: '${pkg.version}' });
    if (u.includes('/qrcode') || u.includes('qrcode?')) return new Response(qrSvg(), { headers: { 'Content-Type': 'image/svg+xml' } });
    if (u.includes('panel/reset-settings')) return ok(settings);
    if (u.includes('panel/update-settings')) return ok([]);
    if (u.includes('telegram/setup')) {
      var form = {};
      try { form = JSON.parse((opts && opts.body) || '{}'); } catch (e) { }
      return ok({ telegramUserId: form.telegramUserId || '', telegramBotToken: form.telegramBotToken || '' });
    }
    if (u.includes('telegram/remove')) return ok({ telegramUserId: '', telegramBotToken: '' });
    if (u.includes('panel/') || u.includes('telegram/') || u.includes('login/authenticate')) return ok(null);
    if (u.includes('sub/share-settings')) return new Response(btoa(JSON.stringify(settings)), { headers: { 'Content-Type': 'text/plain' } });
    /* Any other (remote-settings import etc.): return base64 mock settings, never real network. */
    return new Response(btoa(JSON.stringify(settings)), { headers: { 'Content-Type': 'text/plain' } });
  };
})();
</script>`;

const panelOverrides = `<script>
/* PREVIEW ONLY: simulate navigations/downloads instead of leaving the file. */
(function () {
  function previewNote(title, lines) {
    if (typeof notify === 'function') notify('info', title, lines);
  }
  window.dlUrl = async function (subUrl) {
    previewNote('Preview mock', ['Download simulated in preview — nothing was downloaded.', String(subUrl)]);
  };
  window.exportFileSettings = async function () {
    var data = btoa(JSON.stringify(window.__TTN_PREVIEW_SETTINGS__ || {}));
    var a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([data], { type: 'text/plain' }));
    a.download = 'tipstopnetwork-settings-preview.txt';
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(function () { URL.revokeObjectURL(a.href); }, 2000);
    previewNote('Preview mock', ['Settings export simulated with mock data.']);
  };
  window.shareSettings = function () {
    copyToClipboard(window.location.href.split('#')[0] + '#preview-share-settings');
  };
  window.logout = function (event) {
    if (event) event.preventDefault();
    previewNote('Preview mock', ['Logout simulated in preview — you stay on this page.']);
  };
  window.updatePanel = async function () {
    previewNote('Preview mock', ['Panel update simulated in preview — nothing was changed.']);
  };
  window.resetPassword = function (event) {
    event.preventDefault();
    var usernameBox = document.getElementById('usernameContainer');
    var firstRun = usernameBox.style.display !== 'none';
    var username = document.getElementById('username').value.trim().toLowerCase();
    var password = document.getElementById('newPassword').value;
    var confirm = document.getElementById('confirmPassword').value;
    if (firstRun && !/^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$/.test(username)) {
      setPasswordFeedback('Enter a valid email address.', false); return false;
    }
    if (password !== confirm) { setPasswordFeedback('Passwords do not match.', false); return false; }
    if (!/^(?=.*[A-Z])(?=.*\\d).{8,}$/.test(password)) {
      setPasswordFeedback('Password must be at least 8 characters and contain a capital letter and a number.', false);
      return false;
    }
    setPasswordFeedback('Password set successfully. Please log in with your email and password.', true);
    previewNote('Preview mock', ['Password change simulated in preview — nothing was changed.']);
    return false;
  };
  document.addEventListener('click', function (event) {
    var a = event.target.closest && event.target.closest('a[href^="./"], a[href^="../"]');
    if (!a) return;
    event.preventDefault();
    previewNote('Preview mock', ['This link is simulated in preview: ' + a.getAttribute('href')]);
  });
})();
</script>`;

const loginMock = `<script>
/* PREVIEW MOCK — no real login, account or credentials. */
(function () {
  window.fetch = async function () {
    return new Response(JSON.stringify({ success: true, status: 200, message: 'Preview mock', body: null }),
      { headers: { 'Content-Type': 'application/json' } });
  };
  document.addEventListener('submit', function (event) {
    if (!event.target || event.target.id !== 'loginForm') return;
    event.preventDefault();
    event.stopPropagation();
    var hint = document.getElementById('passwordError');
    if (hint) {
      hint.style.color = '#16A34A';
      hint.textContent = '✓ پیش‌نمایش: ورود شبیه‌سازی شد (داده واقعی ارسال نشد) · Preview login simulated';
    }
  }, true);
})();
</script>`;

function build(page, mock, overrides, outName) {
  const dir = join(root, 'src/assets', page);
  let html = readFileSync(join(dir, 'index.html'), 'utf8');
  const css = readFileSync(join(dir, 'style.css'), 'utf8');
  const js = readFileSync(join(dir, 'script.js'), 'utf8');
  html = html
    .replaceAll('__VERSION__', pkg.version)
    .replaceAll('__ICON__', icon)
    .replace('/* CSS_PLACEHOLDER */', () => css)
    .replace(/<script type="module">[\s\S]*?cdn\.skypack\.dev[\s\S]*?<\/script>/, '<!-- preview: external flag polyfill removed -->')
    .replace('<script>/* JS_PLACEHOLDER */</script>', () => mock + '\n<script>\n' + js + '\n</script>' + (overrides ? '\n' + overrides : ''))
    .replace('<body>', '<body>\n' + badge);
  if (html.includes('JS_PLACEHOLDER') || html.includes('CSS_PLACEHOLDER') || html.includes('__VERSION__') || html.includes('__ICON__')) {
    throw new Error(outName + ': unreplaced placeholder remains');
  }
  writeFileSync(join(root, outName), html, 'utf8');
  console.log(outName, Buffer.byteLength(html), 'bytes');
}

build('panel', panelMock, panelOverrides, 'preview-panel-v' + pkg.version.replace(/\.0$/, '') + '.html');
build('login', loginMock, '', 'preview-login-v' + pkg.version.replace(/\.0$/, '') + '.html');
