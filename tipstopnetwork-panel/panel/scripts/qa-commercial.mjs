// Commercial QA for TipsTopNetwork Panel v1.0 — runs the BUILT dist/worker.js
// locally in Node with a mocked KV + env. No network, no real account.
// Usage: npm run build && node scripts/qa-commercial.mjs
// Exit code 0 = all checks passed; prints "QA: X/Y passed".
import { readFileSync, writeFileSync, unlinkSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');

// dist imports cloudflare:sockets (Workers-only). Swap that one specifier for
// a stub so Node can load the exact built bundle; QA never opens sockets.
const stub = 'data:text/javascript,export function connect(){throw new Error("sockets disabled in QA")}';
const code = readFileSync(join(root, 'dist/worker.js'), 'utf8')
    .replaceAll('"cloudflare:sockets"', JSON.stringify(stub));
const tmpFile = join(root, '.qa-worker.tmp.mjs');
writeFileSync(tmpFile, code);
let worker;
try {
    worker = (await import(tmpFile)).default;
} finally {
    unlinkSync(tmpFile);
}
// QA is offline by design: any outbound fetch the worker attempts
// (custom subs, WARP registration, ...) fails fast instead of hanging.
globalThis.fetch = async (url) => {
    const u = String(url?.url ?? url);
    if (u.includes('cloudflare-dns.com/dns-query')) {
        const type = u.includes('type=AAAA') ? 28 : 1;
        return new Response(JSON.stringify({
            Answer: [{ name: 'panel.qa.example', type, TTL: 300, data: type === 28 ? '2001:db8::10' : '203.0.113.10' }]
        }), { headers: { 'Content-Type': 'application/dns-json' } });
    }
    throw new Error('network disabled in QA');
};

// --- Mock KV + env -----------------------------------------------------------
const store = new Map();
const kv = {
    async get(key, opts) {
        const v = store.has(key) ? store.get(key) : null;
        if (v === null) return null;
        return opts?.type === 'json' ? JSON.parse(v) : v;
    },
    async put(key, value) { store.set(key, String(value)); },
    async delete(key) { store.delete(key); }
};
const SECURE = 'qa-secure-path';
const env = {
    kv,
    CF_PAGES: '',
    UUID: '11111111-2222-4333-8444-555555555555',
    TR_PASS: 'qa-trojan-pass',
    SECURE_PATH: SECURE,
    PANEL_EMAIL: 'owner@qa.local'
};
// Seed 2 dummy WARP accounts so settings load never tries the network.
store.set('warpAccounts', JSON.stringify([{ id: 'w1' }, { id: 'w2' }]));

const ORIGIN = 'https://panel.qa.example';
let ipSeq = 0;
const freshIp = () => `10.0.${Math.floor(++ipSeq / 250)}.${ipSeq % 250 + 1}`;

async function call(path, { method = 'GET', body, cookie, bearer, ip } = {}) {
    const headers = { 'CF-Connecting-IP': ip ?? freshIp() };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (cookie) headers.Cookie = cookie;
    if (bearer !== undefined) headers.Authorization = `Bearer ${bearer}`;
    const res = await worker.fetch(new Request(ORIGIN + path, {
        method, headers, body: body !== undefined ? JSON.stringify(body) : undefined
    }), env);
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch { /* html/text */ }
    return { status: res.status, headers: res.headers, text, json };
}
const panel = (rest, opts) => call(`/${SECURE}/panel/${rest}`, opts);
const api = (rest, opts) => call(`/${SECURE}/api/v1/${rest}`, opts);
const cookieOf = res => (res.headers.get('set-cookie') ?? '').split(';')[0];

// --- Tiny test harness -------------------------------------------------------
let passed = 0, failed = 0;
function check(name, cond, extra = '') {
    if (cond) { passed++; console.log(`  ok   ${name}`); }
    else { failed++; console.log(`  FAIL ${name} ${extra}`); }
}
const DAY = 86400000;

// --- Auth / login ------------------------------------------------------------
console.log('auth/login');
let r = await call(`/${SECURE}/login`);
check('login page 200', r.status === 200, `got ${r.status}`);
check('login security headers', r.headers.get('x-frame-options') === 'DENY'
    && r.headers.get('x-content-type-options') === 'nosniff'
    && (r.headers.get('content-security-policy') ?? '').includes("frame-ancestors 'none'")
    && r.headers.get('cache-control') === 'no-store');

r = await panel('reset-password', { method: 'POST', body: { username: 'owner@qa.local', password: 'QaOwnerPass1' } });
check('first-run set owner password', r.status === 200, r.text.slice(0, 120));
check('password stored hashed only', (store.get('pwd') ?? '').startsWith('pbkdf2$'));
r = await call(`/${SECURE}/panel`);
check('panel without session redirects to login', r.status === 302);

r = await call(`/${SECURE}/login/authenticate`, { method: 'POST', body: { username: 'owner@qa.local', password: 'wrong-password' } });
check('wrong login 401', r.status === 401);
r = await call(`/${SECURE}/login/authenticate`, { method: 'POST', body: { username: 'owner@qa.local', password: 'QaOwnerPass1' } });
check('owner login 200', r.status === 200, r.text.slice(0, 120));
const setCookie = r.headers.get('set-cookie') ?? '';
check('session cookie HttpOnly+Secure+SameSite=Strict',
    setCookie.includes('HttpOnly') && setCookie.includes('Secure') && setCookie.includes('SameSite=Strict'));
const owner = cookieOf(r);

r = await call(`/${SECURE}/panel`, { cookie: owner });
check('panel page 200 + security headers', r.status === 200
    && r.headers.get('x-frame-options') === 'DENY'
    && r.headers.get('x-content-type-options') === 'nosniff');
check('panel HTML has Sales API section', r.text.includes('Sales API') && r.text.includes('API فروش'));

r = await panel('settings', { cookie: owner });
check('owner settings role=owner', r.status === 200 && r.json?.body?.role === 'owner', r.text.slice(0, 160));
check('settings no-store + nosniff', (r.headers.get('cache-control') ?? '').includes('no-store')
    && r.headers.get('x-content-type-options') === 'nosniff');

// login rate limit: 5 failures from one IP -> 429
const lockIp = freshIp();
let lastStatus = 0;
for (let i = 0; i < 5; i++) {
    lastStatus = (await call(`/${SECURE}/login/authenticate`, {
        method: 'POST', ip: lockIp, body: { username: 'owner@qa.local', password: 'bad' }
    })).status;
}
check('login rate limit 429 after 5 failures', lastStatus === 429, `got ${lastStatus}`);

// --- Manager role ------------------------------------------------------------
console.log('manager role');
r = await panel('admins', { method: 'POST', cookie: owner, body: { username: 'manager1', password: 'QaManager1', role: 'manager' } });
check('owner creates manager', r.status === 200, r.text.slice(0, 120));
r = await call(`/${SECURE}/login/authenticate`, { method: 'POST', body: { username: 'manager1', password: 'QaManager1' } });
check('manager login 200', r.status === 200);
const manager = cookieOf(r);

r = await panel('settings', { cookie: manager });
check('manager settings role=manager, main creds blanked',
    r.json?.body?.role === 'manager' && r.json?.body?.proxySettings?.vlUUID === ''
    && r.json?.body?.telegramSettings?.telegramBotToken === '');
for (const [name, rest, method, body] of [
    ['api-key GET', 'api-key', 'GET'],
    ['api-key POST', 'api-key', 'POST'],
    ['plans PUT', 'plans', 'PUT', { plans: [] }],
    ['backup GET', 'backup', 'GET'],
    ['backup POST', 'backup', 'POST', { users: [] }],
    ['admins GET', 'admins', 'GET'],
    ['update-settings PUT', 'update-settings', 'PUT', {}]
]) {
    r = await panel(rest, { method, cookie: manager, body });
    check(`manager 403 on ${name}`, r.status === 403, `got ${r.status}`);
}
r = await panel('plans', { cookie: manager });
check('manager can read plans (4 presets)', r.status === 200 && r.json?.body?.plans?.length === 4);
r = await panel('users', { cookie: owner }); // no-cookie check below instead
r = await panel('users');
check('no session users 401', r.status === 401);

// --- Plans -------------------------------------------------------------------
console.log('plans');
r = await panel('plans', { cookie: owner });
const defaults = r.json?.body?.plans ?? [];
check('default plans 1m/3m/6m/12m', defaults.map(p => p.id).join(',') === '1m,3m,6m,12m'
    && defaults[0].days === 30 && defaults[0].quotaGB === 50 && defaults[3].days === 365);
const edited = defaults.map(p => p.id === '1m' ? { ...p, days: 31, quotaGB: 51 } : p);
r = await panel('plans', { method: 'PUT', cookie: owner, body: { plans: edited } });
check('owner edits plan 1m -> 31d/51GB', r.status === 200 && r.json?.body?.plans?.[0]?.days === 31);
r = await panel('plans', { method: 'PUT', cookie: owner, body: { plans: edited.map(p => ({ ...p, days: 0 })) } });
check('invalid plans PUT 400', r.status === 400);

// --- API key lifecycle -------------------------------------------------------
console.log('api key');
r = await panel('api-key', { cookie: owner });
check('api-key status: none yet', r.status === 200 && r.json?.body?.hasKey === false);
r = await api('users');
check('API without key 401', r.status === 401);
r = await panel('api-key', { method: 'POST', cookie: owner });
const apiKey = r.json?.body?.apiKey ?? '';
check('generate key ttn_ + 48 hex, shown once', /^ttn_[0-9a-f]{48}$/.test(apiKey), apiKey.slice(0, 8));
check('KV stores hash only, never plaintext',
    !(store.get('apiKey') ?? '').includes(apiKey) && (store.get('apiKey') ?? '').includes('pbkdf2$'));
r = await panel('api-key', { cookie: owner });
check('api-key status active, no key/hash leaked',
    r.json?.body?.hasKey === true && !r.text.includes(apiKey) && !r.text.includes('pbkdf2$'));
r = await api('users', { bearer: 'ttn_' + '0'.repeat(48) });
check('API wrong key 401', r.status === 401);
r = await api('nope', { bearer: apiKey });
check('API unknown path 404', r.status === 404);

// --- Provisioning API: users -------------------------------------------------
console.log('provisioning api');
const before = Date.now();
r = await api('users', { method: 'POST', bearer: apiKey, body: { name: 'مشتری تست', plan: '1m' } });
check('create user from edited plan 201', r.status === 201, r.text.slice(0, 160));
const u1 = r.json?.user ?? {};
const links = r.json?.links ?? {};
check('plan applied: ~31 days, 51GB', Math.abs(u1.expiresAt - (before + 31 * DAY)) < 60000 && u1.quotaGB === 51,
    JSON.stringify(u1));
check('api user leaks no uuid/trojan/subToken',
    !('uuid' in u1) && !('trojanPassword' in u1) && !('subToken' in u1));
const linkRe = new RegExp(`^${ORIGIN}/${SECURE}/sub/(raw|normal|fragment)\\?app=xray&u=[0-9a-f]{36}$`);
check('sub links shape raw/normal/fragment',
    linkRe.test(links.raw ?? '') && linkRe.test(links.normal ?? '') && linkRe.test(links.fragment ?? ''),
    JSON.stringify(links));
const subToken = new URL(links.raw).searchParams.get('u');

r = await api('users', { method: 'POST', bearer: apiKey, body: { name: 'Explicit', plan: '1m', days: 7, quotaGB: 5 } });
check('explicit days/quota override plan', r.status === 201 && r.json?.user?.quotaGB === 5
    && Math.abs(r.json.user.expiresAt - (Date.now() + 7 * DAY)) < 60000);
const u2 = r.json.user;
r = await api('users', { method: 'POST', bearer: apiKey, body: { plan: '1m' } });
check('create without name 400', r.status === 400);
r = await api('users', { method: 'POST', bearer: apiKey, body: { name: 'X', plan: '9m' } });
check('unknown plan 400', r.status === 400);
r = await api('users', { method: 'POST', bearer: apiKey, body: { name: 'X', days: 99999 } });
check('invalid days 400', r.status === 400);

r = await api('users', { bearer: apiKey });
check('list users', r.status === 200 && r.json?.users?.length === 2);
r = await api(`users/${u1.id}`, { bearer: apiKey });
check('get user by id', r.status === 200 && r.json?.user?.id === u1.id);
r = await api('users/does-not-exist', { bearer: apiKey });
check('get missing user 404', r.status === 404);
r = await api(`users/${u1.id}`, { method: 'DELETE', bearer: apiKey });
check('DELETE user 405 (not in contract)', r.status === 405);

const expBefore = u1.expiresAt;
r = await api(`users/${u1.id}/renew`, { method: 'POST', bearer: apiKey, body: { days: 30 } });
check('renew extends from current expiry + links',
    r.status === 200 && r.json?.user?.expiresAt === expBefore + 30 * DAY && linkRe.test(r.json?.links?.raw ?? ''));
r = await api(`users/${u1.id}/renew`, { method: 'POST', bearer: apiKey, body: {} });
check('renew without days 400', r.status === 400);

r = await api(`users/${u1.id}/disable`, { method: 'POST', bearer: apiKey });
check('disable user', r.status === 200 && r.json?.user?.enabled === false);
r = await call(`/${SECURE}/sub/raw?app=xray&u=${subToken}`);
check('disabled user sub 403', r.status === 403, `got ${r.status} ${r.text.slice(0, 80)}`);
r = await api(`users/${u1.id}/enable`, { method: 'POST', bearer: apiKey });
check('enable user', r.status === 200 && r.json?.user?.enabled === true);

// expiry + quota blocking (tamper KV like time/traffic would)
const tamper = fn => {
    const users = JSON.parse(store.get('users'));
    fn(users.find(u => u.id === u1.id));
    store.set('users', JSON.stringify(users));
};
tamper(u => { u.expiresAt = Date.now() - DAY; });
r = await call(`/${SECURE}/sub/raw?app=xray&u=${subToken}`);
check('expired user sub 403', r.status === 403 && r.text.includes('expired'), r.text.slice(0, 80));
tamper(u => { u.expiresAt = Date.now() + 30 * DAY; u.usedBytes = u.quotaBytes; });
r = await call(`/${SECURE}/sub/raw?app=xray&u=${subToken}`);
check('over-quota user sub 403', r.status === 403 && r.text.includes('quota'), r.text.slice(0, 80));
tamper(u => { u.usedBytes = 0; });
r = await call(`/${SECURE}/sub/raw?app=xray&u=${subToken}`);
check('healthy user sub 200 with configs', r.status === 200 && r.text.length > 50,
    `got ${r.status} len=${r.text.length} ${r.text.slice(0, 80)}`);
r = await call(`/${SECURE}/sub/raw?app=xray&u=${'f'.repeat(36)}`);
check('unknown sub token 404', r.status === 404);

// --- Panel user CRUD (manager allowed) ---------------------------------------
console.log('panel user crud');
r = await panel('users', { method: 'POST', cookie: manager, body: { name: 'Panel User', plan: '3m' } });
check('manager creates user from plan', r.status === 200 && r.json?.body?.user?.quotaBytes === 150 * 1024 ** 3,
    r.text.slice(0, 140));
const pu = r.json.body.user;
r = await panel(`users/${pu.id}`, { method: 'PUT', cookie: manager, body: { renewDays: 10 } });
check('manager renews panel user', r.status === 200 && r.json?.body?.user?.expiresAt > pu.expiresAt);
r = await panel(`users/${pu.id}`, { method: 'DELETE', cookie: manager });
check('manager deletes panel user', r.status === 200);
r = await panel('users', { cookie: owner });
check('panel user list after delete', r.json?.body?.users?.length === 2);

// --- Backup round-trip -------------------------------------------------------
console.log('backup');
r = await panel('backup', { cookie: owner });
check('backup export 200 + attachment', r.status === 200
    && (r.headers.get('content-disposition') ?? '').includes('tipstopnetwork-panel-backup-'));
const backup = r.json;
check('backup has users+plans, no secrets',
    backup?.users?.length === 2 && backup?.plans?.length === 4
    && !r.text.includes(apiKey) && !r.text.includes('pbkdf2$')
    && !('apiKey' in backup) && !JSON.stringify(backup.settings).includes(SECURE));
store.set('users', '[]');
store.delete('plans');
r = await panel('backup', { method: 'POST', cookie: owner, body: backup });
check('backup import restores', r.status === 200 && r.json?.body?.users === 2, r.text.slice(0, 120));
r = await api('users', { bearer: apiKey });
check('users back after import', r.json?.users?.length === 2);
r = await panel('plans', { cookie: owner });
check('edited plan back after import', r.json?.body?.plans?.[0]?.days === 31);
r = await panel('backup', { method: 'POST', cookie: owner, body: { users: [{ id: 'x' }] } });
check('invalid backup import 400', r.status === 400);
r = await api('users', { bearer: apiKey });
check('users unchanged after invalid import', r.json?.users?.length === 2);

// --- Revoke / regenerate -----------------------------------------------------
console.log('key revoke/regenerate');
r = await panel('api-key', { method: 'DELETE', cookie: owner });
check('revoke key', r.status === 200);
r = await api('users', { bearer: apiKey });
check('revoked key 401', r.status === 401);
r = await panel('api-key', { method: 'POST', cookie: owner });
const apiKey2 = r.json?.body?.apiKey ?? '';
check('regenerate gives different key', /^ttn_[0-9a-f]{48}$/.test(apiKey2) && apiKey2 !== apiKey);
r = await api('users', { bearer: apiKey2 });
check('new key works', r.status === 200);
r = await api('users', { bearer: apiKey });
check('old key stays dead', r.status === 401);

// --- API rate limits ---------------------------------------------------------
console.log('rate limits');
const badIp = freshIp();
let statuses = [];
for (let i = 0; i < 10; i++) {
    statuses.push((await api('users', { bearer: 'ttn_' + '1'.repeat(48), ip: badIp })).status);
}
check('10 bad API keys -> 429 lock', statuses[9] === 429 && statuses[0] === 401, statuses.join(','));
r = await api('users', { bearer: apiKey2, ip: badIp });
check('locked IP 429 even with valid key + Retry-After',
    r.status === 429 && Number(r.headers.get('retry-after')) > 0);

const floodIp = freshIp();
let floodLast = 0, floodOk = 0;
for (let i = 0; i < 121; i++) {
    floodLast = (await api('users', { bearer: apiKey2, ip: floodIp })).status;
    if (floodLast === 200) floodOk++;
}
check('API request cap 120/min/IP -> 429', floodOk === 120 && floodLast === 429,
    `ok=${floodOk} last=${floodLast}`);

console.log(`\nQA: ${passed}/${passed + failed} passed`);
process.exit(failed ? 1 : 0);
