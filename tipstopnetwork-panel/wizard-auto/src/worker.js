// TipsTopNetwork Wizard backend — BPB-Wizard-style structure, own implementation.
// Token is used only in request memory to call api.cloudflare.com; never stored or logged.
import { INDEX_HTML } from './frontend.js';
import { PANEL_PACKED } from './panel-bundles.js';

const CF = 'https://api.cloudflare.com/client/v4';
// Panel bundles are embedded in this wizard (see build.mjs). The old
// design fetched 31 modules + 6 manifests from GitHub inside ONE
// install invocation: verify(3)+subdomain(1)+name(1)+kv(1)+fetch(37)
// +uploads(6)+enable(1) = 50, exactly the Workers Free subrequest
// limit, so the health check died with "Too many subrequests" and a
// broken panel was delivered. Embedded = 0 fetch subrequests and no
// per-file CDN cache skew between modules.
const PANEL_BUNDLES = ['main', 'panel-app', 'page-app', 'sub-app', 'ws-app', 'misc-app'];
let packedCache = null;
async function unpackPanel() {
  if (packedCache) return packedCache;
  const bin = atob(PANEL_PACKED);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  const text = await new Response(new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'))).text();
  packedCache = JSON.parse(text);
  return packedCache;
}
async function fetchPanelModules() {
  const { bundles } = await unpackPanel();
  let bytes = 0, modules = 0;
  for (const bundle of PANEL_BUNDLES) {
    const list = bundles[bundle];
    if (!list || !list.some(m => m.name === 'worker.js')) throw new Error(bundle + ' bundle has no worker.js');
    const names = new Set(list.map(m => m.name));
    for (const m of list) {
      bytes += m.content.length; modules++;
      for (const hit of m.content.matchAll(/(?:from\s*|import\s*\(?\s*)["']\.\/([A-Za-z0-9._-]+)["']/g)) {
        if (!names.has(hit[1])) throw new Error(bundle + ' bundle inconsistent: ' + m.name + ' imports missing ' + hit[1]);
      }
    }
    // worker.js first: if metadata were ever ignored, the first
    // module part must still be the entrypoint, not a chunk whose
    // exports are not a handler (that startup error is a raw 1101).
    list.sort((a, b) => (a.name === 'worker.js' ? -1 : b.name === 'worker.js' ? 1 : 0));
  }
  if (bytes <= 100000) throw new Error('Embedded panel bundles too small (' + bytes + ' bytes)');
  return { bundles, modules, source: 'embedded', bytes };
}
async function fetchPanelScript() {
  const { single } = await unpackPanel();
  if (single.length <= 100000) throw new Error('Embedded panel script too small (' + single.length + ' bytes)');
  return { script: single, source: 'embedded', bytes: single.length };
}
function safeMessage(message, secrets = []) {
  let out = String(message || 'Unknown error');
  for (const secret of secrets) if (secret) out = out.split(secret).join('[redacted]');
  return out.replace(/Bearer\s+[A-Za-z0-9_\-]+/gi, 'Bearer [redacted]').replace(/\b[a-f0-9]{32}\b/gi, '[account-id]').replace(/\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/gi, '[uuid]').replace(/[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/gi, '[email]');
}
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
// v1.3.3: a panel page may arrive still gzipped (hand-set
// Content-Encoding that the runtime did not decode for us). Ask for
// identity and, if gzip bytes show up anyway, decompress before
// looking for markers — otherwise a healthy panel fails the check
// with "Panel page check failed (HTTP 200)" (2026-12-30).
async function responseText(res) {
  const buf = new Uint8Array(await res.arrayBuffer());
  const gzipped = buf.length > 2 && buf[0] === 0x1f && buf[1] === 0x8b;
  if (!gzipped) return new TextDecoder().decode(buf);
  return await new Response(new Blob([buf]).stream().pipeThrough(new DecompressionStream('gzip'))).text();
}
async function verifyPanelAndConfigs(panelUrl, subUrl, workerHost, maxAttempts = 1) {
  let lastError = 'Panel did not respond yet';
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    try {
      const panel = await fetch(panelUrl, { cache: 'no-store', headers: { 'accept-encoding': 'identity' }, signal: AbortSignal.timeout(10000) });
      const panelText = await responseText(panel);
      if (!panel.ok || !panelText.includes('TipsTopNetwork')) throw new Error(`Panel page check failed (HTTP ${panel.status})`);
      // v1.3.6: also open the panel the way a browser does (gzip/br
      // accepted, HTML accept header) and open the login page. On
      // 2027-01-01 the identity-encoding check passed while the
      // owner's real browser got Cloudflare Error 1101 on first
      // panel open, so green must mean the browser path works.
      const browserPanel = await fetch(panelUrl, { cache: 'no-store', headers: { 'accept': 'text/html,application/xhtml+xml', 'accept-encoding': 'gzip, deflate, br', 'user-agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36' }, signal: AbortSignal.timeout(15000) });
      const browserText = await responseText(browserPanel);
      if (!browserPanel.ok || !browserText.includes('TipsTopNetwork')) throw new Error(`Panel browser check failed (HTTP ${browserPanel.status})`);
      const login = await fetch(panelUrl.replace(/\/panel$/, '/login'), { cache: 'no-store', headers: { 'accept': 'text/html,application/xhtml+xml', 'accept-encoding': 'gzip, deflate, br' }, signal: AbortSignal.timeout(15000) });
      const loginText = await responseText(login);
      if (!login.ok || !loginText.includes('TipsTopNetwork')) throw new Error(`Panel login check failed (HTTP ${login.status})`);
      // v1.2.2: prove set-password endpoint answers JSON, not HTML 1101.
      const resetUrl = panelUrl.replace(/\/panel$/, '/panel/reset-password');
      const probe = await fetch(resetUrl, { method: 'POST', cache: 'no-store', headers: { 'content-type': 'application/json' }, body: '{}', signal: AbortSignal.timeout(15000) });
      const probeBody = await probe.json().catch(() => null);
      if (!probeBody || typeof probeBody.success !== 'boolean') throw new Error(`Set-password endpoint check failed (HTTP ${probe.status})`);
      for (const asset of ['panel-assets/style.css', 'panel-assets/script.js']) {
        const a = await fetch(panelUrl.replace(/\/panel$/, '/' + asset), { cache: 'no-store', headers: { 'accept-encoding': 'identity' }, signal: AbortSignal.timeout(15000) });
        if (!a.ok || (await responseText(a)).length < 1000) throw new Error(`Panel asset check failed (${asset} HTTP ${a.status})`);
      }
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
      // v1.3.4: prove the proxy WebSocket upgrade itself answers 101.
      // Panel/sub checks passed on 2026-12-30 while every config got
      // HTTP 500 at handshake (upgrade forwarded over a service
      // binding), so a config list alone is not proof of a working
      // panel. No credentials are sent; auth happens inside the WS.
      const wsProbe = await fetch(`https://${workerHost}/vl/healthcheck`, { cache: 'no-store', headers: { Upgrade: 'websocket' }, signal: AbortSignal.timeout(15000) });
      try { wsProbe.webSocket?.accept(); wsProbe.webSocket?.close(); } catch {}
      if (wsProbe.status !== 101) throw new Error(`Proxy WebSocket check failed (HTTP ${wsProbe.status})`);
      return { attempts: attempt, total: lines.length, vless, trojan, ws: true };
    } catch (e) { lastError = e.message; if (attempt < maxAttempts) await sleep(2000); }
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

async function deploy(token, accountId, emit, target = 'workers') {
  const secrets = [token, accountId];
  const step = async (id, runningMessage, fn, doneMessage) => {
    emit({ type: 'step', step: id, status: 'running', message: runningMessage });
    try { const result = await fn(); const detail = typeof doneMessage === 'function' ? doneMessage(result) : doneMessage; emit({ type: 'step', step: id, status: 'done', message: detail || runningMessage }); return result; }
    catch (e) { e.step = id; emit({ type: 'step', step: id, status: 'error', message: safeMessage(e.message, secrets) }); throw e; }
  };
  const { email, accounts } = await step('verify-token', 'Verifying Cloudflare token', () => verifyAndAccounts(token), 'Cloudflare token verified');
  secrets.push(email);
  await step('select-account', 'Checking selected Cloudflare account', async () => { if (!accounts.find(a => a.id === accountId)) throw new Error('Selected account not found for this token'); }, 'Selected account confirmed');
  if (target === 'pages') {
    let name = 'tipstopnetwork-panel-' + randStr(6).toLowerCase();
    const kv = await step('kv', 'Creating KV namespace', () => cf(token, `/accounts/${accountId}/storage/kv/namespaces`, { method: 'POST', body: JSON.stringify({ title: `${name}-kv-${new Date().toISOString()}` }) }), 'KV namespace created');
    const project = await step('pages-project', 'Creating Pages project', async () => {
      for (let i = 0; i < 3; i++) {
        try { return await cf(token, `/accounts/${accountId}/pages/projects`, { method: 'POST', body: JSON.stringify({ name, production_branch: 'main' }) }); }
        catch (e) { if (i === 2 || !/already exists|taken|duplicate/i.test(e.message)) throw e; name = 'tipstopnetwork-panel-' + randStr(6).toLowerCase(); }
      }
    }, () => `Pages project ready: ${name}`);
    const panelScript = await step('panel-script', 'Downloading TipsTopNetwork Panel script', fetchPanelScript, value => `Panel script downloaded from ${value.source} (${value.bytes} bytes)`);
    const securePath = randStr(16), uuid = crypto.randomUUID(), trPass = randStr(20); secrets.push(securePath, uuid, trPass);
    await step('pages-config', 'Configuring Pages KV, secrets and compatibility', () => cf(token, `/accounts/${accountId}/pages/projects/${name}`, { method: 'PATCH', body: JSON.stringify({ name, production_branch: 'main', deployment_configs: { production: { compatibility_date: '2026-12-11', compatibility_flags: ['nodejs_compat'], kv_namespaces: { kv: { namespace_id: kv.id } }, env_vars: { PANEL_EMAIL: { type: 'secret_text', value: email }, SECURE_PATH: { type: 'secret_text', value: securePath }, UUID: { type: 'secret_text', value: uuid }, TR_PASS: { type: 'secret_text', value: trPass }, CF_PAGES: { type: 'plain_text', value: '1' } } } } }) }), 'Pages KV, secret bindings and compatibility configured');
    await step('upload-panel', 'Uploading panel to Pages (direct upload)', async () => {
      // Cloudflare Pages direct-upload API: `manifest` maps static-asset paths to
      // content hashes (none here, the panel is a single advanced-mode Worker), and
      // the Worker itself is the dedicated `_worker.js` multipart field. A manifest
      // entry for /_worker.js would point at an asset that was never uploaded.
      const form = new FormData(); form.append('manifest', '{}'); form.append('branch', 'main'); form.append('_worker.js', new Blob([panelScript.script], { type: 'application/javascript+module' }), '_worker.js');
      const up = await fetch(`${CF}/accounts/${accountId}/pages/projects/${name}/deployments`, { method: 'POST', headers: { authorization: `Bearer ${token}` }, body: form });
      if (!up.ok) { let m = `Pages deployment upload failed (${up.status})`; try { m = (await up.json())?.errors?.[0]?.message || m; } catch {} throw new Error(m); }
    }, 'Panel uploaded to Pages');
    // The API returns the real *.pages.dev host in `subdomain`; it can carry a
    // suffix when the project name is already taken globally, so prefer it.
    const host = project?.subdomain || `${name}.pages.dev`;
    const base = `https://${host}`;
    return { panelUrl: `${base}/${securePath}/panel`, subUrl: `${base}/${securePath}/sub/raw?app=xray`, workerUrl: base, pagesUrl: base, target: 'pages', email, host };
  }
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
  const panelScript = await step('panel-script', 'Downloading TipsTopNetwork Panel script', fetchPanelModules, value => `Panel bundles downloaded from ${value.source} (${value.modules} modules, ${value.bytes} bytes)`);
  const securePath = randStr(16), uuid = crypto.randomUUID(), trPass = randStr(20); secrets.push(securePath, uuid, trPass);
  await step('upload-panel', 'Uploading panel workers and secret bindings', async () => {
    const baseBindings = [ { type: 'kv_namespace', name: 'kv', namespace_id: kv.id }, { type: 'secret_text', name: 'PANEL_EMAIL', text: email }, { type: 'secret_text', name: 'SECURE_PATH', text: securePath }, { type: 'secret_text', name: 'UUID', text: uuid }, { type: 'secret_text', name: 'TR_PASS', text: trPass } ];
    const upload = async (scriptName, modules, bindings) => {
      const metadata = { main_module: 'worker.js', compatibility_date: '2026-12-11', compatibility_flags: ['nodejs_compat'], bindings };
      const form = new FormData(); form.append('metadata', new Blob([JSON.stringify(metadata)], { type: 'application/json' }));
      for (const m of modules) form.append(m.name, new Blob([m.content], { type: 'application/javascript+module' }), m.name);
      const up = await fetch(`${CF}/accounts/${accountId}/workers/scripts/${scriptName}`, { method: 'PUT', headers: { authorization: `Bearer ${token}` }, body: form });
      if (!up.ok) { let m = `Upload failed (${up.status})`; try { m = (await up.json())?.errors?.[0]?.message || m; } catch {} throw new Error(`${scriptName}: ${m}`); }
    };
    for (const bundle of ['panel-app', 'page-app', 'sub-app', 'ws-app', 'misc-app']) {
      await upload(`${name}-${bundle}`, panelScript.bundles[bundle], baseBindings);
    }
    await upload(name, panelScript.bundles.main, [...baseBindings,
      { type: 'service', name: 'PANEL_APP', service: `${name}-panel-app` },
      { type: 'service', name: 'PAGE_APP', service: `${name}-page-app` },
      { type: 'service', name: 'SUB_APP', service: `${name}-sub-app` },
      { type: 'service', name: 'WS_APP', service: `${name}-ws-app` },
      { type: 'service', name: 'MISC_APP', service: `${name}-misc-app` }]);
  }, 'Panel workers uploaded with KV, secret and service bindings');
  const base = `https://${name}.${subdomain}.workers.dev`;
  const result = { panelUrl: `${base}/${securePath}/panel`, subUrl: `${base}/${securePath}/sub/raw?app=xray`, workerUrl: base, target: 'workers', email, host: `${name}.${subdomain}.workers.dev` };
  try {
    // Prove metadata was applied: bindings must exist on the main
    // worker, otherwise the panel would 1101/503 on first open and
    // we must not deliver it as installed.
    await step('verify-bindings', 'Verifying panel bindings', async () => {
      const settings = await cf(token, `/accounts/${accountId}/workers/scripts/${name}/settings`);
      const names = new Set((settings?.bindings || []).map(b => b.name));
      for (const need of ['kv', 'PANEL_EMAIL', 'SECURE_PATH', 'UUID', 'TR_PASS', 'PANEL_APP', 'PAGE_APP', 'SUB_APP', 'WS_APP', 'MISC_APP'])
        if (!names.has(need)) throw new Error('Panel binding missing after upload: ' + need);
    }, 'Panel bindings verified');
    await step('enable-subdomain', 'Enabling panel workers.dev address', () => cf(token, `/accounts/${accountId}/workers/scripts/${name}/subdomain`, { method: 'POST', body: JSON.stringify({ enabled: true, previews_enabled: false }) }), 'Panel workers.dev address enabled');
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
      if (url.pathname !== '/api/health' && !validToken(body?.token)) return json({ error: 'Invalid token format' }, 400);
      if (url.pathname === '/api/verify' && req.method === 'POST') {
        try { return json(await verifyAndAccounts(body.token)); }
        catch (e) { return json({ error: safeMessage(e.message, [body.token]) }, 400); }
      }
      if (url.pathname === '/api/health' && req.method === 'POST') {
        // One attempt per call (5 subrequests); the browser retries,
        // so health never shares the install invocation's budget.
        const { panelUrl, subUrl, host } = body || {};
        if (!/^https:\/\/[a-z0-9.-]+\/(?:[A-Za-z0-9]+)\/panel$/.test(panelUrl || '') || !/^https:\/\/[a-z0-9.-]+\/(?:[A-Za-z0-9]+)\/sub\/raw\?app=xray$/.test(subUrl || '') || !/^[a-z0-9.-]+$/.test(host || ''))
          return json({ error: 'Invalid health target' }, 400);
        try { return json({ ok: true, configCheck: await verifyPanelAndConfigs(panelUrl, subUrl, host, 1) }); }
        catch (e) { return json({ ok: false, error: safeMessage(e.message) }); }
      }
      if (url.pathname === '/api/deploy' && req.method === 'POST') {
        if (body.confirm !== true || !/^[a-f0-9]{32}$/i.test(body.accountId || '')) return json({ error: 'Account confirmation required' }, 400);
        const target = body.target === undefined ? 'workers' : body.target;
        if (target !== 'workers' && target !== 'pages') return json({ error: 'Invalid install target' }, 400);
        const stream = new ReadableStream({
          async start(controller) {
            const enc = new TextEncoder();
            const emit = event => controller.enqueue(enc.encode(JSON.stringify({ time: new Date().toISOString(), ...event }) + '\n'));
            try { const result = await deploy(body.token, body.accountId, emit, target); emit({ type: 'complete', message: 'Panel installed and configs verified', result }); }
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
