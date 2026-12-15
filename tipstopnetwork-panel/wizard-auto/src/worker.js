// TipsTopNetwork Wizard backend — BPB-Wizard-style structure, own implementation.
// Token is used only in request memory to call api.cloudflare.com; never stored or logged.
import { INDEX_HTML } from './frontend.js';

const CF = 'https://api.cloudflare.com/client/v4';
const PANEL_SOURCES = [
  'https://raw.githubusercontent.com/armin7270/my.apps/main/tipstopnetwork-panel/deploy/worker.js',
  'https://cdn.jsdelivr.net/gh/armin7270/my.apps@main/tipstopnetwork-panel/deploy/worker.js',
];
async function fetchPanelScript() {
  for (const src of PANEL_SOURCES) {
    try {
      const r = await fetch(src);
      if (!r.ok) continue;
      const t = await r.text();
      if (t.length > 100000) return t;
    } catch {}
  }
  throw new Error('Panel script download failed, try again');
}

const hits = new Map();
function rateLimited(ip) {
  const now = Date.now(), win = hits.get(ip) || [];
  const fresh = win.filter(t => now - t < 60000);
  fresh.push(now); hits.set(ip, fresh);
  return fresh.length > 20;
}
function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), { status, headers: { 'content-type': 'application/json', 'cache-control': 'no-store', 'x-content-type-options': 'nosniff' } });
}
function sameOrigin(req) {
  const o = req.headers.get('origin');
  if (!o) return true;
  try { return new URL(o).host === new URL(req.url).host; } catch { return false; }
}
async function cf(token, path, init = {}) {
  const r = await fetch(CF + path, { ...init, headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json', ...(init.headers || {}) } });
  let body = null; try { body = await r.json(); } catch {}
  if (!r.ok || (body && body.success === false)) {
    const msg = body?.errors?.[0]?.message || `Cloudflare API error (${r.status})`;
    throw new Error(msg);
  }
  return body?.result;
}
function validToken(t) { return typeof t === 'string' && t.length >= 20 && t.length <= 200 && /^[A-Za-z0-9_\-]+$/.test(t); }
function randStr(n) {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789';
  const a = new Uint8Array(n); crypto.getRandomValues(a);
  return [...a].map(b => chars[b % chars.length]).join('');
}
async function verifyAndAccounts(token) {
  const v = await cf(token, '/user/tokens/verify');
  if (v?.status !== 'active') throw new Error('Token is not active');
  const [user, accounts] = await Promise.all([cf(token, '/user'), cf(token, '/accounts?per_page=50')]);
  return { email: (user?.email || '').toLowerCase(), accounts: (accounts || []).map(a => ({ id: a.id, name: a.name })) };
}

async function deploy(token, accountId, log) {
  log('info', 'Verifying token…');
  const { email, accounts } = await verifyAndAccounts(token);
  const account = accounts.find(a => a.id === accountId);
  if (!account) throw new Error('Selected account not found for this token');
  log('success', `Token verified for ${email}`);

  // workers.dev subdomain (get or create)
  let subdomain = null;
  try { subdomain = (await cf(token, `/accounts/${accountId}/workers/subdomain`))?.subdomain; } catch {}
  if (!subdomain) {
    log('info', 'Creating workers.dev subdomain…');
    for (let i = 0; i < 3 && !subdomain; i++) {
      try { subdomain = (await cf(token, `/accounts/${accountId}/workers/subdomain`, { method: 'PUT', body: JSON.stringify({ subdomain: 'ttn-' + randStr(10).toLowerCase() }) }))?.subdomain; } catch {}
    }
    if (!subdomain) throw new Error('Could not create workers.dev subdomain');
  }
  log('success', `Subdomain ready: ${subdomain}.workers.dev`);

  // unique worker name
  let name = '';
  for (let i = 0; i < 5; i++) {
    name = 'tipstopnetwork-panel-' + randStr(6).toLowerCase();
    const r = await fetch(`${CF}/accounts/${accountId}/workers/scripts/${name}`, { headers: { authorization: `Bearer ${token}` } });
    if (r.status === 404) break;
    name = '';
  }
  if (!name) throw new Error('Could not find a free worker name');

  log('info', 'Creating KV namespace…');
  const kv = await cf(token, `/accounts/${accountId}/storage/kv/namespaces`, { method: 'POST', body: JSON.stringify({ title: `${name}-kv-${new Date().toISOString()}` }) });
  log('success', 'KV namespace created');

  const securePath = randStr(16), uuid = crypto.randomUUID(), trPass = randStr(20);
  log('info', 'Uploading TipsTopNetwork Panel…');
  const metadata = {
    main_module: 'worker.js',
    compatibility_date: '2026-12-11',
    compatibility_flags: ['nodejs_compat'],
    bindings: [
      { type: 'kv_namespace', name: 'kv', namespace_id: kv.id },
      { type: 'secret_text', name: 'PANEL_EMAIL', text: email },
      { type: 'secret_text', name: 'SECURE_PATH', text: securePath },
      { type: 'secret_text', name: 'UUID', text: uuid },
      { type: 'secret_text', name: 'TR_PASS', text: trPass },
    ],
  };
  const form = new FormData();
  form.append('metadata', JSON.stringify(metadata));
  form.append('worker.js', new Blob([await fetchPanelScript()], { type: 'application/javascript+module' }), 'worker.js');
  const up = await fetch(`${CF}/accounts/${accountId}/workers/scripts/${name}`, { method: 'PUT', headers: { authorization: `Bearer ${token}` }, body: form });
  if (!up.ok) { let m = `Upload failed (${up.status})`; try { m = (await up.json())?.errors?.[0]?.message || m; } catch {} throw new Error(m); }
  log('success', 'Panel uploaded');

  await cf(token, `/accounts/${accountId}/workers/scripts/${name}/subdomain`, { method: 'POST', body: JSON.stringify({ enabled: true, previews_enabled: false }) });
  const base = `https://${name}.${subdomain}.workers.dev`;
  log('success', 'Panel is live');
  return { panelUrl: `${base}/${securePath}/panel`, subUrl: `${base}/${securePath}/sub/raw?app=xray`, workerUrl: base, email };
}

async function handle(req) {
    const url = new URL(req.url);
    if (req.method === 'GET' && (url.pathname === '/' || url.pathname === '/index.html')) {
      return new Response(INDEX_HTML, { headers: { 'content-type': 'text/html;charset=utf-8', 'cache-control': 'no-store', 'x-content-type-options': 'nosniff', 'referrer-policy': 'no-referrer' } });
    }
    if (url.pathname.startsWith('/api/')) {
      if (!sameOrigin(req)) return json({ error: 'Unauthorized context' }, 403);
      const ip = req.headers.get('cf-connecting-ip') || 'local';
      if (rateLimited(ip)) return json({ error: 'Too many requests, wait a minute' }, 429);
      let body; try { body = await req.json(); } catch { return json({ error: 'Invalid JSON' }, 400); }
      if (!validToken(body?.token)) return json({ error: 'Invalid token format' }, 400);
      if (url.pathname === '/api/verify' && req.method === 'POST') {
        try { return json(await verifyAndAccounts(body.token)); }
        catch (e) { return json({ error: e.message }, 400); }
      }
      if (url.pathname === '/api/deploy' && req.method === 'POST') {
        if (body.confirm !== true || !/^[a-f0-9]{32}$/i.test(body.accountId || '')) return json({ error: 'Account confirmation required' }, 400);
        const stream = new ReadableStream({
          async start(controller) {
            const enc = new TextEncoder();
            const log = (type, message) => controller.enqueue(enc.encode(JSON.stringify({ type, message }) + '\n'));
            try {
              const result = await deploy(body.token, body.accountId, log);
              log('complete', JSON.stringify(result));
            } catch (e) { log('error', e.message); }
            controller.close();
          },
        });
        return new Response(stream, { headers: { 'content-type': 'application/x-ndjson', 'cache-control': 'no-store' } });
      }
      return json({ error: 'Not found' }, 404);
    }
    return json({ error: 'Not found' }, 404);
}
export default { async fetch(req) { try { return await handle(req); } catch (e) { return json({ error: 'Wizard error: ' + e.message }, 500); } } };
