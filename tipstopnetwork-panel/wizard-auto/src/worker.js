// TipsTopNetwork Wizard backend — BPB-Wizard-style structure, own implementation.
// Token is used only in request memory to call api.cloudflare.com; never stored or logged.
import { INDEX_HTML } from './frontend.js';

const CF = 'https://api.cloudflare.com/client/v4';
const PANEL_SOURCES = [
  'https://raw.githubusercontent.com/armin7270/my.apps/main/tipstopnetwork-panel/deploy/worker.js',
  'https://cdn.jsdelivr.net/gh/armin7270/my.apps@main/tipstopnetwork-panel/deploy/worker.js',
];
async function fetchPanelScript() {
  const failures = [];
  for (const src of PANEL_SOURCES) {
    try {
      const r = await fetch(src, { signal: AbortSignal.timeout(15000) });
      if (!r.ok) { failures.push(`${new URL(src).host}: HTTP ${r.status}`); continue; }
      const t = await r.text();
      if (t.length > 100000) return { script: t, source: new URL(src).host, bytes: t.length };
      failures.push(`${new URL(src).host}: script too small (${t.length} bytes)`);
    } catch (e) { failures.push(`${new URL(src).host}: ${e.message}`); }
  }
  throw new Error('Panel script download failed: ' + failures.join('; '));
}
function safeMessage(message, secrets = []) {
  let out = String(message || 'Unknown error');
  for (const secret of secrets) if (secret) out = out.split(secret).join('[redacted]');
  return out.replace(/Bearer\s+[A-Za-z0-9_\-]+/gi, 'Bearer [redacted]').replace(/\b[a-f0-9]{32}\b/gi, '[account-id]').replace(/\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/gi, '[uuid]').replace(/[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/gi, '[email]');
}
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
async function verifyPanelAndConfigs(panelUrl, subUrl, workerHost) {
  let lastError = 'Panel did not respond yet';
  for (let attempt = 1; attempt <= 6; attempt++) {
    try {
      const panel = await fetch(panelUrl, { cache: 'no-store', signal: AbortSignal.timeout(10000) });
      const panelText = await panel.text();
      if (!panel.ok || !panelText.includes('TipsTopNetwork')) throw new Error(`Panel page check failed (HTTP ${panel.status})`);
      const sub = await fetch(subUrl, { cache: 'no-store', signal: AbortSignal.timeout(15000) });
      const encoded = (await sub.text()).trim();
      if (!sub.ok) throw new Error(`Config subscription check failed (HTTP ${sub.status})`);
      let decoded = ''; try { decoded = atob(encoded); } catch { throw new Error('Config subscription is not valid Base64'); }
      const lines = decoded.split(/\r?\n/).map(x => x.trim()).filter(Boolean);
      let vless = 0, trojan = 0;
      for (const line of lines) {
        let u; try { u = new URL(line); } catch { continue; }
        const path = u.searchParams.get('path') || '';
        const valid = u.searchParams.get('type') === 'ws' && u.searchParams.get('security') === 'tls' && u.searchParams.get('host') === workerHost;
        if (valid && u.protocol === 'vless:' && path.startsWith('/vl/')) vless++;
        if (valid && u.protocol === 'trojan:' && path.startsWith('/tr/')) trojan++;
      }
      if (!vless && !trojan) throw new Error('Config subscription returned no valid VLESS/Trojan WebSocket configs');
      return { attempts: attempt, total: lines.length, vless, trojan };
    } catch (e) { lastError = e.message; if (attempt < 6) await sleep(2000); }
  }
  throw new Error(lastError);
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

async function deploy(token, accountId, emit) {
  const secrets = [token, accountId];
  const step = async (id, runningMessage, fn, doneMessage) => {
    emit({ type: 'step', step: id, status: 'running', message: runningMessage });
    try { const result = await fn(); const detail = typeof doneMessage === 'function' ? doneMessage(result) : doneMessage; emit({ type: 'step', step: id, status: 'done', message: detail || runningMessage }); return result; }
    catch (e) { e.step = id; emit({ type: 'step', step: id, status: 'error', message: safeMessage(e.message, secrets) }); throw e; }
  };
  const { email, accounts } = await step('verify-token', 'Verifying Cloudflare token', () => verifyAndAccounts(token), 'Cloudflare token verified');
  secrets.push(email);
  await step('select-account', 'Checking selected Cloudflare account', async () => { if (!accounts.find(a => a.id === accountId)) throw new Error('Selected account not found for this token'); }, 'Selected account confirmed');
  const subdomain = await step('subdomain', 'Checking workers.dev subdomain', async () => {
    let found = null; try { found = (await cf(token, `/accounts/${accountId}/workers/subdomain`))?.subdomain; } catch {}
    if (!found) { const errors = []; for (let i = 0; i < 3 && !found; i++) { try { found = (await cf(token, `/accounts/${accountId}/workers/subdomain`, { method: 'PUT', body: JSON.stringify({ subdomain: 'ttn-' + randStr(10).toLowerCase() }) }))?.subdomain; } catch (e) { errors.push(safeMessage(e.message, secrets)); } } if (!found) throw new Error('Could not create workers.dev subdomain' + (errors.length ? ': ' + errors.at(-1) : '')); }
    return found;
  }, value => `workers.dev subdomain ready: ${value}.workers.dev`);
  const name = await step('worker-name', 'Finding a free panel Worker name', async () => {
    for (let i = 0; i < 5; i++) { const candidate = 'tipstopnetwork-panel-' + randStr(6).toLowerCase(); const r = await fetch(`${CF}/accounts/${accountId}/workers/scripts/${candidate}`, { headers: { authorization: `Bearer ${token}` } }); if (r.status === 404) return candidate; if (!r.ok) throw new Error(`Worker name check failed (HTTP ${r.status})`); }
    throw new Error('Could not find a free worker name');
  }, value => `Panel Worker name ready: ${value}`);
  const kv = await step('kv', 'Creating KV namespace', () => cf(token, `/accounts/${accountId}/storage/kv/namespaces`, { method: 'POST', body: JSON.stringify({ title: `${name}-kv-${new Date().toISOString()}` }) }), 'KV namespace created');
  const panelScript = await step('panel-script', 'Downloading TipsTopNetwork Panel script', fetchPanelScript, value => `Panel script downloaded from ${value.source} (${value.bytes} bytes)`);
  const securePath = randStr(16), uuid = crypto.randomUUID(), trPass = randStr(20); secrets.push(securePath, uuid, trPass);
  await step('upload-panel', 'Uploading panel and secret bindings', async () => {
    const metadata = { main_module: 'worker.js', compatibility_date: '2026-12-11', compatibility_flags: ['nodejs_compat'], bindings: [ { type: 'kv_namespace', name: 'kv', namespace_id: kv.id }, { type: 'secret_text', name: 'PANEL_EMAIL', text: email }, { type: 'secret_text', name: 'SECURE_PATH', text: securePath }, { type: 'secret_text', name: 'UUID', text: uuid }, { type: 'secret_text', name: 'TR_PASS', text: trPass } ] };
    const form = new FormData(); form.append('metadata', JSON.stringify(metadata)); form.append('worker.js', new Blob([panelScript.script], { type: 'application/javascript+module' }), 'worker.js');
    const up = await fetch(`${CF}/accounts/${accountId}/workers/scripts/${name}`, { method: 'PUT', headers: { authorization: `Bearer ${token}` }, body: form });
    if (!up.ok) { let m = `Upload failed (${up.status})`; try { m = (await up.json())?.errors?.[0]?.message || m; } catch {} throw new Error(m); }
  }, 'Panel uploaded with KV and secret bindings');
  const base = `https://${name}.${subdomain}.workers.dev`;
  const result = { panelUrl: `${base}/${securePath}/panel`, subUrl: `${base}/${securePath}/sub/raw?app=xray`, workerUrl: base, email };
  try {
    await step('enable-subdomain', 'Enabling panel workers.dev address', () => cf(token, `/accounts/${accountId}/workers/scripts/${name}/subdomain`, { method: 'POST', body: JSON.stringify({ enabled: true, previews_enabled: false }) }), 'Panel workers.dev address enabled');
    result.configCheck = await step('panel-health', 'Checking panel page and generated configs', () => verifyPanelAndConfigs(result.panelUrl, result.subUrl, `${name}.${subdomain}.workers.dev`), value => `Panel page OK; configs generated: ${value.total} total, ${value.vless} VLESS, ${value.trojan} Trojan (attempt ${value.attempts})`);
  } catch (e) { e.partial = result; throw e; }
  return result;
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
        catch (e) { return json({ error: safeMessage(e.message, [body.token]) }, 400); }
      }
      if (url.pathname === '/api/deploy' && req.method === 'POST') {
        if (body.confirm !== true || !/^[a-f0-9]{32}$/i.test(body.accountId || '')) return json({ error: 'Account confirmation required' }, 400);
        const stream = new ReadableStream({
          async start(controller) {
            const enc = new TextEncoder();
            const emit = event => controller.enqueue(enc.encode(JSON.stringify({ time: new Date().toISOString(), ...event }) + '\n'));
            try { const result = await deploy(body.token, body.accountId, emit); emit({ type: 'complete', message: 'Panel installed and configs verified', result }); }
            catch (e) { if (e.partial) emit({ type: 'partial', message: 'Panel was uploaded, but final verification failed', result: e.partial }); emit({ type: 'error', step: e.step || 'deploy', status: 'error', message: safeMessage(e.message, [body.token, body.accountId]) }); }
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
