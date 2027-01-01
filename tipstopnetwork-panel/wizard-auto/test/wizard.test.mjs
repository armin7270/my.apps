import test from 'node:test';
import assert from 'node:assert';
import { gzipSync } from 'node:zlib';
import worker from '../src/worker.js';

// Regression 2026-12-30: panel page arrived as raw gzip bytes and the
// health check false-failed a healthy install. When set, the mock
// panel serves gzipped page/assets exactly like that.
let gzipPanel = false;
// Regression 2026-12-30 (2): panel/sub healthy but every config got
// HTTP 500 at WS handshake. When set, the mock proxy upgrade 500s.
let wsBroken = false;
// Regression 2027-01-01: identity-encoding health check passed while
// the owner's browser got Error 1101 on first panel open. When set,
// the browser-like panel fetch (gzip accepted) 1101s and the login
// page fails, exactly like that install.
let browserBroken = false;

const TOKEN = 'test_token_1234567890abcdef';
const ACCT = 'a'.repeat(32);
let uploads = [];
let calls = [];
globalThis.fetch = async (url, init = {}) => {
  const u = String(url);
  calls.push({ url: u, method: init.method || 'GET', init });
  const ok = result => new Response(JSON.stringify({ success: true, result }), { headers: { 'content-type': 'application/json' } });
  if (u.endsWith('/user/tokens/verify')) return ok({ status: 'active' });
  if (u.endsWith('/user')) return ok({ email: 'User@Example.com' });
  if (u.includes('/accounts?')) return ok([{ id: ACCT, name: 'My Account' }]);
  if (u.endsWith('/workers/subdomain') && !init.method) return ok({ subdomain: 'myname' });
  if (/\/workers\/scripts\/[^/]+\/settings$/.test(u)) return ok({ bindings: ['kv','PANEL_EMAIL','SECURE_PATH','UUID','TR_PASS','PANEL_APP','PAGE_APP','SUB_APP','WS_APP','MISC_APP'].map(name => ({ name })) });
  if (u.includes('/workers/scripts/') && !init.method) return new Response('{}', { status: 404 });
  if (u.endsWith('/storage/kv/namespaces')) return ok({ id: 'kv123' });
  if (/\/pages\/projects\/[^/]+\/deployments$/.test(u) && init.method === 'POST') { uploads.push(init); return ok({ id: 'dep123', environment: 'production' }); }
  if (/\/pages\/projects\/[^/]+$/.test(u) && init.method === 'PATCH') return ok({});
  if (u.endsWith('/pages/projects') && init.method === 'POST') { const name = JSON.parse(init.body).name; return ok({ name, subdomain: name + '.pages.dev' }); }
  if (u.includes('/workers/scripts/') && init.method === 'PUT') { uploads.push(init); return ok({}); }
  if (u.endsWith('/subdomain') && init.method === 'POST') return ok({});
  if (/tipstopnetwork-panel\/deploy\/(main|panel-app|page-app|sub-app|ws-app|misc-app)\/modules\.json/.test(u)) return new Response(JSON.stringify({main:'worker.js',modules:['worker.js','chunk-a.js']}));
  if (/tipstopnetwork-panel\/deploy\/(main|panel-app|page-app|sub-app|ws-app|misc-app)\/worker\.js/.test(u)) return new Response('x'.repeat(30001));
  if (/tipstopnetwork-panel\/deploy\/(main|panel-app|page-app|sub-app|ws-app|misc-app)\/chunk-a\.js/.test(u)) return new Response('y'.repeat(30001));
  if (u.includes('tipstopnetwork-panel/deploy/worker-single.js')) return new Response('x'.repeat(100001));
  if (/\/panel\/reset-password$/.test(new URL(u).pathname)) return new Response(JSON.stringify({success:false,status:400,message:'Enter a valid email address.',body:{code:'ERR_EMAIL'}}),{status:400,headers:{'content-type':'application/json'}});
  if (/\/panel-assets\/(style\.css|script\.js)$/.test(new URL(u).pathname)) return gzipPanel ? new Response(gzipSync('a'.repeat(2000)), { headers: { 'content-encoding': 'gzip' } }) : new Response('a'.repeat(2000));
  if (/\/login$/.test(new URL(u).pathname)) return browserBroken ? new Response('Error 1101', { status: 500 }) : new Response('<title>TipsTopNetwork Login</title>');
  if (/\/panel$/.test(new URL(u).pathname)) {
    const enc = init.headers?.['accept-encoding'] || '';
    if (browserBroken && enc.includes('gzip')) return new Response('Error 1101', { status: 500 });
    return gzipPanel ? new Response(gzipSync('<title>TipsTopNetwork Panel</title>'), { headers: { 'content-encoding': 'gzip' } }) : new Response('<title>TipsTopNetwork Panel</title>');
  }
  if (u.includes('/sub/raw?app=xray')) { const host = new URL(u).host; const configs = [`vless://11111111-2222-4333-8444-555555555555@${host}:443?encryption=none&host=${host}&type=ws&security=tls&path=%2Fvl%2Ftest&sni=${host}#VLESS`, `trojan://secret@${host}:443?host=${host}&type=ws&security=tls&path=%2Ftr%2Ftest&sni=${host}#Trojan`].join('\n'); return new Response(Buffer.from(configs).toString('base64')); }
  if (/\/vl\/healthcheck$/.test(new URL(u).pathname)) return wsBroken ? new Response('Panel error', { status: 500 }) : { status: 101, webSocket: { accept() {}, close() {} } };
  throw new Error('unexpected fetch ' + u);
};
const req = (path, body) => new Request('https://wizard.example' + path, { method: 'POST', headers: { 'content-type': 'application/json', origin: 'https://wizard.example' }, body: JSON.stringify(body) });

test('homepage renders branded wizard', async () => {
  const r = await worker.fetch(new Request('https://wizard.example/'));
  const t = await r.text();
  assert.equal(r.status, 200); assert.match(t, /TipsTop/); assert.match(t, /TipCloud/); assert.match(t, /ساخت خودکار توکن/); assert.match(t, /لاگ زنده نصب/); assert.match(t, /کپی لاگ امن/); assert.match(t, /گزارش مشکل/); assert.match(t, /Report a problem/); assert.match(t, /id="reportPreview"/); assert.match(t, /id="copyReport"/); assert.match(t, /id="shareReport"/); assert.match(t, /href="https:\/\/dash\.cloudflare\.com\/profile\/api-tokens\?/); assert.match(t, /id="target"/); assert.match(t, /<option value="workers" selected/); assert.match(t, /<option value="pages"/); assert.match(t, /TipCloud Wizard v1\.3\.6 · Panel v1\.2\.5/); const script=t.match(/<script>([\s\S]*)<\/script>/)[1]; assert.doesNotThrow(()=>new Function(script));
});
test('verify returns accounts, no token echo', async () => {
  const r = await worker.fetch(req('/api/verify', { token: TOKEN }));
  const d = await r.json();
  assert.equal(d.email, 'user@example.com'); assert.equal(d.accounts[0].id, ACCT);
  assert.ok(!JSON.stringify(d).includes(TOKEN));
});
test('cross-origin blocked', async () => {
  const r = await worker.fetch(new Request('https://wizard.example/api/verify', { method: 'POST', headers: { 'content-type': 'application/json', origin: 'https://evil.example' }, body: JSON.stringify({ token: TOKEN }) }));
  assert.equal(r.status, 403);
});
test('full deploy stream installs panel with secret bindings', async () => {
  const r = await worker.fetch(req('/api/deploy', { token: TOKEN, accountId: ACCT, confirm: true }));
  const t = await r.text();
  const events = t.trim().split('\n').map(line => JSON.parse(line));
  assert.deepEqual(events.filter(e => e.type === 'step' && e.status === 'done').map(e => e.step), ['verify-token','select-account','subdomain','worker-name','kv','panel-script','upload-panel','verify-bindings','enable-subdomain']);
  assert.ok(events.every(e => e.time));
  const complete = events.at(-1); assert.equal(complete.type, 'complete');
  const result = complete.result;
  assert.equal(result.target, 'workers');
  const hr = await worker.fetch(req('/api/health', { panelUrl: result.panelUrl, subUrl: result.subUrl, host: result.host }));
  const hd = await hr.json();
  assert.equal(hd.ok, true);
  assert.deepEqual(hd.configCheck, { attempts: 1, total: 2, vless: 1, trojan: 1, ws: true });
  assert.match(result.panelUrl, /^https:\/\/tipstopnetwork-panel-[a-z0-9]+\.myname\.workers\.dev\/[A-Za-z0-9]{16}\/panel$/);
  assert.match(result.subUrl, /\/sub\/raw\?app=xray$/);
  assert.ok(!t.includes(TOKEN));
  const metaPart = uploads[0].body.get('metadata');
  assert.equal(metaPart.type, 'application/json');
  const meta = JSON.parse(await metaPart.text());
  // worker.js must be the first module part
  assert.equal([...uploads[0].body.keys()][1], 'worker.js');
  assert.equal(meta.bindings[0].type, 'kv_namespace');
  assert.deepEqual(meta.bindings.slice(1).map(b => b.name), ['PANEL_EMAIL', 'SECURE_PATH', 'UUID', 'TR_PASS']);
  assert.ok(meta.bindings.every(b => b.text !== TOKEN));
});
test('deploy requires confirmation', async () => {
  const r = await worker.fetch(req('/api/deploy', { token: TOKEN, accountId: ACCT }));
  assert.equal(r.status, 400);
});
test('deploy rejects unknown install target', async () => {
  const r = await worker.fetch(req('/api/deploy', { token: TOKEN, accountId: ACCT, confirm: true, target: 'vps' }));
  assert.equal(r.status, 400);
});
test('pages deploy stream installs panel via Pages direct upload', async () => {
  const start = calls.length;
  const r = await worker.fetch(req('/api/deploy', { token: TOKEN, accountId: ACCT, confirm: true, target: 'pages' }));
  const t = await r.text();
  const events = t.trim().split('\n').map(line => JSON.parse(line));
  assert.deepEqual(events.filter(e => e.type === 'step' && e.status === 'done').map(e => e.step), ['verify-token','select-account','kv','pages-project','panel-script','pages-config','upload-panel']);
  const complete = events.at(-1); assert.equal(complete.type, 'complete');
  const result = complete.result;
  assert.equal(result.target, 'pages');
  const hr = await worker.fetch(req('/api/health', { panelUrl: result.panelUrl, subUrl: result.subUrl, host: result.host }));
  assert.equal((await hr.json()).ok, true);
  assert.match(result.panelUrl, /^https:\/\/tipstopnetwork-panel-[a-z0-9]+\.pages\.dev\/[A-Za-z0-9]{16}\/panel$/);
  assert.match(result.subUrl, /^https:\/\/tipstopnetwork-panel-[a-z0-9]+\.pages\.dev\/[A-Za-z0-9]{16}\/sub\/raw\?app=xray$/);
  assert.ok(!t.includes(TOKEN));
  const mine = calls.slice(start);
  assert.ok(!mine.some(c => c.url.includes('/workers/')), 'pages flow must not call Workers APIs');
  const create = mine.find(c => c.url.endsWith('/pages/projects') && c.method === 'POST');
  const createBody = JSON.parse(create.init.body);
  assert.match(createBody.name, /^tipstopnetwork-panel-[a-z0-9]{6}$/);
  assert.equal(createBody.production_branch, 'main');
  const patch = mine.find(c => c.method === 'PATCH');
  assert.ok(patch.url.endsWith('/pages/projects/' + createBody.name));
  const prod = JSON.parse(patch.init.body).deployment_configs.production;
  assert.equal(prod.compatibility_date, '2026-12-11');
  assert.deepEqual(prod.compatibility_flags, ['nodejs_compat']);
  assert.deepEqual(prod.kv_namespaces, { kv: { namespace_id: 'kv123' } });
  assert.deepEqual(Object.keys(prod.env_vars), ['PANEL_EMAIL', 'SECURE_PATH', 'UUID', 'TR_PASS', 'CF_PAGES']);
  for (const key of ['PANEL_EMAIL', 'SECURE_PATH', 'UUID', 'TR_PASS']) assert.equal(prod.env_vars[key].type, 'secret_text');
  assert.equal(prod.env_vars.PANEL_EMAIL.value, 'user@example.com');
  assert.deepEqual(prod.env_vars.CF_PAGES, { type: 'plain_text', value: '1' });
  assert.ok(Object.values(prod.env_vars).every(v => v.value !== TOKEN));
  const deployment = mine.find(c => /\/pages\/projects\/[^/]+\/deployments$/.test(c.url) && c.method === 'POST');
  assert.ok(deployment.url.endsWith('/pages/projects/' + createBody.name + '/deployments'));
  assert.equal(deployment.init.body.get('manifest'), '{}');
  assert.equal(deployment.init.body.get('branch'), 'main');
  const workerPart = deployment.init.body.get('_worker.js');
  assert.ok(workerPart, 'deployment carries the _worker.js part');
  assert.ok((await workerPart.text()).length > 100000);
  // API sequence: KV -> create project -> PATCH config -> deployment upload.
  const seq = mine.filter(c => c.url.includes('api.cloudflare.com')).map(c => c.method + ' ' + new URL(c.url).pathname.replace(/^.*\/accounts\/[^/]+/, ''));
  const idx = needle => seq.findIndex(s => s.includes(needle));
  assert.ok(idx('/storage/kv/namespaces') < idx('POST /pages/projects'));
  assert.ok(idx('POST /pages/projects') < idx('PATCH /pages/projects/'));
  assert.ok(idx('PATCH /pages/projects/') < idx('/deployments'));
});
test('health check passes when panel page arrives gzipped (regression 2026-12-30)', async () => {
  gzipPanel = true;
  try {
    const host = 'tipstopnetwork-panel-abc123.myname.workers.dev';
    const hr = await worker.fetch(req('/api/health', {
      panelUrl: `https://${host}/AbCdEfGh12345678/panel`,
      subUrl: `https://${host}/AbCdEfGh12345678/sub/raw?app=xray`,
      host
    }));
    const hd = await hr.json();
    assert.equal(hd.ok, true, JSON.stringify(hd));
    assert.deepEqual(hd.configCheck, { attempts: 1, total: 2, vless: 1, trojan: 1, ws: true });
  } finally { gzipPanel = false; }
});
test('health check fails when proxy WebSocket upgrade returns 500 (regression 2026-12-30)', async () => {
  wsBroken = true;
  try {
    const host = 'tipstopnetwork-panel-abc123.myname.workers.dev';
    const hr = await worker.fetch(req('/api/health', {
      panelUrl: `https://${host}/AbCdEfGh12345678/panel`,
      subUrl: `https://${host}/AbCdEfGh12345678/sub/raw?app=xray`,
      host
    }));
    const hd = await hr.json();
    assert.equal(hd.ok, false, JSON.stringify(hd));
    assert.match(hd.error, /Proxy WebSocket check failed \(HTTP 500\)/);
  } finally { wsBroken = false; }
});
test('health check fails when browser-like panel open returns 1101 (regression 2027-01-01)', async () => {
  browserBroken = true;
  try {
    const host = 'tipstopnetwork-panel-abc123.myname.workers.dev';
    const hr = await worker.fetch(req('/api/health', {
      panelUrl: `https://${host}/AbCdEfGh12345678/panel`,
      subUrl: `https://${host}/AbCdEfGh12345678/sub/raw?app=xray`,
      host
    }));
    const hd = await hr.json();
    assert.equal(hd.ok, false, JSON.stringify(hd));
    assert.match(hd.error, /Panel browser check failed \(HTTP 500\)/);
  } finally { browserBroken = false; }
});
