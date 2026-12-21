import { deployPages } from '@api/pages';
import { deployWorkersSplit } from '@api/workers';
import { respond, HttpStatus, safeError } from '@common';
import { buildScript, fetchPanelBundles, fetchPanelSingle, PanelBundles, PANEL_BUNDLES } from '@main';
import { getGlobals } from '@settings';
import { appendLog, redact, requireOwner } from './logs';

// In-panel self-update (TipCloud superset, v1.1.0).
//
// The release channel is the public GitHub repo: deploy/version.json is
// the manifest and deploy/worker.js is the env-mode panel bundle. The
// owner pastes a Cloudflare API token into the panel for one update;
// the token is used transiently for that request only and is NEVER
// stored in KV, embedded in the uploaded script, or written to the log.
//
// Safety rule: the running panel is only replaced after the manifest
// and bundle have been fetched and sanity-checked AND the target
// script/project has been located in an account the token can access.
// Any earlier failure leaves the old panel untouched.
//
// Legacy installs (embedded settings + embedded API token, no body
// token) keep the previous behaviour: redeploy the embedded source via
// buildScript(). If an embedded install does supply a body token, the
// downloaded bundle is prefixed with the current EMBEDED_SETTINGS so
// the upgraded panel keeps its identity instead of demanding secrets
// that were never set.

const MANIFEST_URL =
    'https://raw.githubusercontent.com/armin7270/my.apps/main/tipstopnetwork-panel/deploy/version.json';
const BUNDLE_URL =
    'https://raw.githubusercontent.com/armin7270/my.apps/main/tipstopnetwork-panel/deploy/worker-single.js';
const CF_API = 'https://api.cloudflare.com/client/v4';
const COMPATIBILITY_DATE = '2026-12-11';
const MIN_BUNDLE_BYTES = 100_000;

interface UpdateManifest {
    panelVersion: string;
    wizardVersion?: string;
    bundle?: string;
    notes?: string;
}

function compareVersions(a: string, b: string): number {
    const parts = (value: string) =>
        value.split('.').map(part => Number.parseInt(part, 10) || 0);
    const left = parts(a);
    const right = parts(b);
    const length = Math.max(left.length, right.length);
    for (let i = 0; i < length; i++) {
        const diff = (left[i] ?? 0) - (right[i] ?? 0);
        if (diff !== 0) return diff;
    }
    return 0;
}

async function fetchManifest(): Promise<UpdateManifest> {
    const res = await fetch(MANIFEST_URL, {
        headers: { 'Accept': 'application/json', 'Cache-Control': 'no-cache' }
    });
    if (!res.ok) {
        throw new Error(`Update manifest request failed (HTTP ${res.status}).`);
    }
    const manifest = await res.json().catch(() => null) as UpdateManifest | null;
    if (!manifest || typeof manifest.panelVersion !== 'string' || !manifest.panelVersion) {
        throw new Error('Update manifest is malformed.');
    }
    return manifest;
}

async function fetchBundle(latestVersion: string): Promise<string> {
    const res = await fetch(BUNDLE_URL, {
        headers: { 'Cache-Control': 'no-cache' }
    });
    if (!res.ok) {
        throw new Error(`Update bundle request failed (HTTP ${res.status}).`);
    }
    const bundle = await res.text();
    const bytes = new Blob([bundle]).size;
    if (bytes <= MIN_BUNDLE_BYTES) {
        throw new Error(`Update bundle is suspiciously small (${bytes} bytes); refusing to deploy.`);
    }
    if (bundle.trimStart().startsWith('<')) {
        throw new Error('Update bundle is not JavaScript; refusing to deploy.');
    }
    if (!bundle.includes('TipCloud')) {
        throw new Error('Update bundle does not look like a TipCloud panel; refusing to deploy.');
    }
    if (!bundle.includes(latestVersion)) {
        throw new Error(
            `Update bundle does not contain version ${latestVersion}; refusing to deploy.`
        );
    }
    return bundle;
}

interface CfResult {
    ok: boolean;
    status: number;
    data: any;
    message: string;
}

async function cfFetch(token: string, path: string, init: RequestInit = {}): Promise<CfResult> {
    const res = await fetch(`${CF_API}${path}`, {
        ...init,
        headers: {
            'Authorization': `Bearer ${token}`,
            ...(init.headers ?? {})
        }
    });
    const text = await res.text().catch(() => '');
    let data: any = null;
    try {
        data = text ? JSON.parse(text) : null;
    } catch {
        data = null;
    }
    const message = redact(
        data?.errors?.[0]?.message
        ?? (res.ok ? '' : `Cloudflare API request failed (HTTP ${res.status}).`)
    );
    return {
        ok: res.ok && (data === null || data.success !== false),
        status: res.status,
        data,
        message
    };
}

/** Account ids the token can see; throws with a redacted message on failure. */
async function listAccountIds(token: string): Promise<string[]> {
    const res = await cfFetch(token, '/accounts?per_page=50');
    if (!res.ok) {
        throw new Error(
            res.status === 401 || res.status === 403
                ? 'Cloudflare rejected the API token. Check the token and its permissions.'
                : `Could not list Cloudflare accounts: ${res.message}`
        );
    }
    const accounts = Array.isArray(res.data?.result) ? res.data.result : [];
    const ids = accounts
        .map((account: any) => account?.id)
        .filter((id: unknown): id is string => typeof id === 'string' && id.length > 0);
    if (ids.length === 0) {
        throw new Error('The API token does not expose any Cloudflare account.');
    }
    return ids;
}

/**
 * Find which account owns the target script/project. GET on the script
 * or project is the probe; only a success counts, anything else (404,
 * no permission on that account) moves on to the next account.
 */
async function findAccount(
    token: string,
    accountIds: string[],
    deployType: 'workers' | 'pages',
    name: string
): Promise<string | null> {
    for (const accountId of accountIds) {
        const path = deployType === 'pages'
            ? `/accounts/${accountId}/pages/projects/${name}`
            : `/accounts/${accountId}/workers/scripts/${name}`;
        const res = await cfFetch(token, path);
        if (res.ok) return accountId;
    }
    return null;
}

async function deployBundleWithToken(
    token: string,
    deployType: 'workers' | 'pages',
    name: string,
    script: string,
    bundles?: PanelBundles
): Promise<void> {
    const accountIds = await listAccountIds(token);
    const accountId = await findAccount(token, accountIds, deployType, name);
    if (!accountId) {
        throw new Error(
            deployType === 'pages'
                ? `Pages project "${name}" was not found in any account this token can access. The current panel was left untouched.`
                : `Worker "${name}" was not found in any account this token can access. The current panel was left untouched.`
        );
    }

    if (deployType === 'pages') {
        // Same direct-upload shape the legacy embedded-token path has
        // always used (src/api/pages.ts): empty manifest plus the
        // _worker.js file part. Project env vars/secrets and the KV
        // binding live on the project, not the deployment, so they are
        // preserved. A failed upload creates no deployment, so the
        // previous panel keeps serving.
        const form = new FormData();
        form.append('manifest', '{}');
        form.append(
            '_worker.js',
            new Blob([script], { type: 'application/javascript' }),
            '_worker.js'
        );
        const res = await cfFetch(
            token,
            `/accounts/${accountId}/pages/projects/${name}/deployments`,
            { method: 'POST', body: form }
        );
        if (!res.ok) {
            throw new Error(`Pages deployment failed: ${res.message} The current panel was left untouched.`);
        }
        return;
    }

    // Split workers (v1.1.2): update app workers first, main last,
    // preserving secrets/KV/service bindings on every script.
    const upload = async (scriptName: string, modules: { name: string; content: string }[]) => {
        const metadata = {
            main_module: 'worker.js',
            compatibility_date: COMPATIBILITY_DATE,
            compatibility_flags: ['nodejs_compat'],
            bindings: [],
            keep_bindings: ['secret_text', 'kv_namespace', 'plain_text', 'service']
        };
        const form = new FormData();
        form.append('metadata', new Blob([JSON.stringify(metadata)], { type: 'application/json' }));
        for (const m of modules) {
            form.append(m.name, new Blob([m.content], { type: 'application/javascript+module' }), m.name);
        }
        const res = await cfFetch(
            token,
            `/accounts/${accountId}/workers/scripts/${scriptName}`,
            { method: 'PUT', body: form }
        );
        if (!res.ok) {
            throw new Error(`Worker update failed for ${scriptName}: ${res.message}`);
        }
    };
    if (bundles) {
        for (const bundle of ['panel-app', 'page-app', 'sub-app', 'ws-app', 'misc-app']) {
            await upload(`${name}-${bundle}`, bundles[bundle]);
        }
        await upload(name, bundles.main);
    } else {
        await upload(name, [{ name: 'worker.js', content: script }]);
    }
}

/**
 * GET panel/update-check
 * -> body { current, latest, updateAvailable, notes, wizardVersion }
 */
export async function handleUpdateCheck(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'GET') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    }
    try {
        const denied = await requireOwner(request, env);
        if (denied) return denied;

        const manifest = await fetchManifest();
        const latest = manifest.panelVersion;
        const updateAvailable = compareVersions(latest, VERSION) > 0;
        await appendLog(
            env,
            'info',
            updateAvailable
                ? `Update check: version ${latest} is available (current ${VERSION}).`
                : `Update check: panel is up to date (version ${VERSION}).`
        );
        return respond(true, HttpStatus.OK, undefined, {
            current: VERSION,
            latest,
            updateAvailable,
            notes: typeof manifest.notes === 'string' ? manifest.notes : '',
            wizardVersion: typeof manifest.wizardVersion === 'string'
                ? manifest.wizardVersion
                : null
        }, {
            'Content-Type': 'application/json',
            'Cache-Control': 'no-store, no-cache, must-revalidate, max-age=0',
            'Pragma': 'no-cache',
            'Expires': '0'
        });
    } catch (error) {
        const message = redact(safeError(error));
        await appendLog(env, 'error', `Update check failed: ${message}`);
        return respond(
            false,
            HttpStatus.SERVICE_UNAVAILABLE,
            `Error occurred while checking for updates: ${message}`
        );
    }
}

/**
 * POST panel/update-panel { apiToken?: string }
 * Token mode  -> body { mode: 'token', deployType, previousVersion, version, name }
 * Legacy mode -> body { mode: 'legacy-embedded', deployType, version }
 * The apiToken is transient: never stored, never logged.
 */
export async function handleUpdatePanel(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'POST') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    }
    try {
        const denied = await requireOwner(request, env);
        if (denied) return denied;

        const { apiToken: embeddedToken, hostname } = getGlobals();
        const deployType: 'workers' | 'pages' =
            getGlobals().deployType === 'pages' ? 'pages' : 'workers';
        const data = await request.json().catch(() => null) as
            | { apiToken?: unknown }
            | null;
        const bodyToken = typeof data?.apiToken === 'string' ? data.apiToken.trim() : '';

        if (!bodyToken) {
            if (!embeddedToken) {
                await appendLog(env, 'warn', 'Panel update requested without an API token.');
                return respond(
                    false,
                    HttpStatus.BAD_REQUEST,
                    'A Cloudflare API token is required to update this panel.'
                );
            }
            // Legacy embedded-token install: redeploy the embedded
            // source exactly as before (same version).
            if (deployType === 'pages') {
                await deployPages(await fetchPanelSingle());
            } else {
                await deployWorkersSplit(await buildScript(true));
            }
            await appendLog(
                env,
                'info',
                `Panel redeployed from embedded source (version ${VERSION}, ${deployType}).`
            );
            return respond(true, HttpStatus.OK, undefined, {
                mode: 'legacy-embedded',
                deployType,
                version: VERSION
            });
        }

        if (/\s/.test(bodyToken) || bodyToken.length < 20) {
            await appendLog(env, 'warn', 'Panel update requested with a malformed API token.');
            return respond(
                false,
                HttpStatus.BAD_REQUEST,
                'The Cloudflare API token looks malformed.'
            );
        }

        const name = hostname.split('.')[0];
        if (!/^[a-z0-9][a-z0-9-]*$/i.test(name)) {
            throw new Error('Could not derive the Worker/Pages name from the panel hostname.');
        }

        // Fetch and sanity-check everything before touching the
        // running panel.
        const manifest = await fetchManifest();
        const latest = manifest.panelVersion;
        let script = deployType === 'pages' ? await fetchBundle(latest) : '';
        let bundles: PanelBundles | undefined;
        if (deployType === 'workers') {
            bundles = await fetchPanelBundles();
            const all = PANEL_BUNDLES.flatMap(bundle => bundles![bundle]);
            const total = all.reduce((sum, m) => sum + m.content.length, 0);
            if (total <= MIN_BUNDLE_BYTES || !all.some(m => m.content.includes(latest))) {
                throw new Error('Update bundles are invalid; refusing to deploy.');
            }
        }

        if (embeddedToken) {
            // Embedded install upgrading through the token flow: keep
            // its identity by prefixing the current embedded settings,
            // the same settings buildScript() would embed.
            const globals = getGlobals();
            const embeddedSettings = {
                accID: globals.accID,
                accEmail: globals.accEmail,
                apiToken: globals.apiToken,
                vlUUID: globals.vlUUID,
                trPass: globals.trPass,
                securePath: globals.securePath,
                proxyIpMode: globals.proxyIpMode,
                proxyIPs: globals.proxyIPs,
                prefixes: globals.prefixes,
                fallback: globals.fallback,
                dohUrl: globals.dohUrl,
                mainDomain: globals.mainDomain
            };
            const prefix = `Object.assign(globalThis, ${JSON.stringify({ EMBEDED_SETTINGS: embeddedSettings })});\n`;
            script = prefix + script;
            if (bundles) {
                for (const bundle of PANEL_BUNDLES) {
                    bundles[bundle] = bundles[bundle].map(m => m.name === 'worker.js' ? { ...m, content: prefix + m.content } : m);
                }
            }
        }

        await deployBundleWithToken(bodyToken, deployType, name, script, bundles);

        await appendLog(
            env,
            'info',
            `Panel updated from ${VERSION} to ${latest} (${deployType}).`
        );
        return respond(true, HttpStatus.OK, undefined, {
            mode: 'token',
            deployType,
            previousVersion: VERSION,
            version: latest,
            name
        });
    } catch (error) {
        const message = redact(safeError(error));
        await appendLog(env, 'error', `Panel update failed: ${message}`);
        return respond(
            false,
            HttpStatus.INTERNAL_SERVER_ERROR,
            `Error occurred while updating panel: ${message}`
        );
    }
}
