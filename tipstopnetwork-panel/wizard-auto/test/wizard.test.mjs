import test from 'node:test';
import assert from 'node:assert';
import worker from '../src/worker.js';

const TOKEN = 'test_token_1234567890abcdef';
const ACCT = 'a'.repeat(32);
let uploads = [];
globalThis.fetch = async (url, init = {}) => {
  const u = String(url);
  const ok = result => new Response(JSON.stringify({ success: true, result }), { headers: { 'content-type': 'application/json' } });
  if (u.endsWith('/user/tokens/verify')) return ok({ status: 'active' });
  if (u.endsWith('/user')) return ok({ email: 'User@Example.com' });
  if (u.includes('/accounts?')) return ok([{ id: ACCT, name: 'My Account' }]);
  if (u.endsWith('/workers/subdomain') && !init.method) return ok({ subdomain: 'myname' });
  if (u.includes('/workers/scripts/') && !init.method) return new Response('{}', { status: 404 });
  if (u.endsWith('/storage/kv/namespaces')) return ok({ id: 'kv123' });
  if (u.includes('/workers/scripts/') && init.method === 'PUT') { uploads.push(init); return ok({}); }
  if (u.endsWith('/subdomain') && init.method === 'POST') return ok({});
  if (u.includes('tipstopnetwork-panel/deploy/worker.js')) return new Response('x'.repeat(100001));
  throw new Error('unexpected fetch ' + u);
};
const req = (path, body) => new Request('https://wizard.example' + path, { method: 'POST', headers: { 'content-type': 'application/json', origin: 'https://wizard.example' }, body: JSON.stringify(body) });

test('homepage renders branded wizard', async () => {
  const r = await worker.fetch(new Request('https://wizard.example/'));
  const t = await r.text();
  assert.equal(r.status, 200); assert.match(t, /TipsTop/); assert.match(t, /ساخت خودکار توکن/);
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
  assert.match(t, /Panel is live/);
  const complete = JSON.parse(t.trim().split('\n').at(-1));
  const result = JSON.parse(complete.message);
  assert.match(result.panelUrl, /^https:\/\/tipstopnetwork-panel-[a-z0-9]+\.myname\.workers\.dev\/[A-Za-z0-9]{16}\/panel$/);
  assert.match(result.subUrl, /\/sub\/raw\?app=xray$/);
  assert.ok(!t.includes(TOKEN));
  const meta = JSON.parse(uploads[0].body.get('metadata'));
  assert.equal(meta.bindings[0].type, 'kv_namespace');
  assert.deepEqual(meta.bindings.slice(1).map(b => b.name), ['PANEL_EMAIL', 'SECURE_PATH', 'UUID', 'TR_PASS']);
  assert.ok(meta.bindings.every(b => b.text !== TOKEN));
});
test('deploy requires confirmation', async () => {
  const r = await worker.fetch(req('/api/deploy', { token: TOKEN, accountId: ACCT }));
  assert.equal(r.status, 400);
});
