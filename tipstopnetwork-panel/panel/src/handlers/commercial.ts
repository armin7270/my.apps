import {
    generateApiKey,
    getApiKeyRecord,
    getSession,
    revokeApiKey,
    verifyApiKey
} from '@auth';
import { HttpStatus, safeError } from '@common';
import { getGlobals } from '@settings';
import {
    getPlans,
    getUsers,
    isValidPlanDays,
    isValidQuotaGB,
    newPanelUser,
    normalizePlans,
    PanelUser,
    PlanPreset,
    savePlans,
    saveUsers
} from '@users';

// --- Commercial features (v1.0) --------------------------------------------
// 1. Provisioning API under /{securePath}/api/v1/ (Bearer ttn_… key) so a
//    sales bot/site can create/renew/disable users without a panel session.
// 2. Owner-session panel endpoints: panel/api-key, panel/plans,
//    panel/backup (export/import). Managers never reach these except
//    reading plan presets (needed for one-click user creation).

const GB = 1024 * 1024 * 1024;
const DAY_MS = 24 * 60 * 60 * 1000;

function apiJson(status: number, body: Record<string, unknown>, headers?: Record<string, string>): Response {
    return new Response(JSON.stringify(body), {
        status,
        headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff', ...headers }
    });
}

function apiError(status: HttpStatus, error: string, headers?: Record<string, string>): Response {
    return apiJson(status, { success: false, error }, headers);
}

/** API view of a user: never leaks uuid / trojanPassword / subToken. */
function apiUser(user: PanelUser) {
    return {
        id: user.id,
        name: user.name,
        enabled: user.enabled,
        expiresAt: user.expiresAt,
        quotaGB: user.quotaBytes === null
            ? null : Number((user.quotaBytes / GB).toFixed(3)),
        usedBytes: user.usedBytes
    };
}

/** Absolute per-user subscription links (same form the panel UI builds). */
function userLinks(request: Request, user: PanelUser) {
    const { securePath } = getGlobals();
    const origin = new URL(request.url).origin;
    const link = (type: string) =>
        `${origin}/${encodeURIComponent(securePath)}/sub/${type}?app=xray&u=${user.subToken}`;
    return { raw: link('raw'), normal: link('normal'), fragment: link('fragment') };
}

async function readJsonBody(request: Request): Promise<any | null> {
    return request.json().catch(() => null);
}

/** rest = path after /{securePath}/api/v1/ ('' | 'users' | 'users/:id' | 'users/:id/renew' …) */
export async function handleProvisioningApi(request: Request, env: Env, rest: string): Promise<Response> {
    try {
        const auth = await verifyApiKey(request, env);
        if (!auth.ok) {
            return apiError(auth.status, auth.error,
                auth.retryAfter ? { 'Retry-After': String(auth.retryAfter) } : undefined);
        }

        const segments = rest.split('/').filter(Boolean).map(s => decodeURIComponent(s));
        if (segments[0] !== 'users' || segments.length > 3) {
            return apiError(HttpStatus.NOT_FOUND, 'Not found.');
        }

        const users = await getUsers(env);

        // POST /users — create (optionally from a plan preset)
        if (segments.length === 1 && request.method === 'POST') {
            const data = await readJsonBody(request);
            if (!data || typeof data !== 'object') {
                return apiError(HttpStatus.BAD_REQUEST, 'Invalid JSON body.');
            }
            const name = typeof data.name === 'string' ? data.name.trim() : '';
            if (!name) return apiError(HttpStatus.BAD_REQUEST, 'name is required.');
            if (name.length > 100) return apiError(HttpStatus.BAD_REQUEST, 'name is too long.');

            let days: number | null = null;
            let quotaGB: number | null = null;
            if (data.plan !== undefined && data.plan !== null) {
                const plans = await getPlans(env);
                const preset = plans.find(p => p.id === data.plan);
                if (!preset) return apiError(HttpStatus.BAD_REQUEST, `Unknown plan: ${String(data.plan)}`);
                days = preset.days;
                quotaGB = preset.quotaGB;
            }
            if (data.days !== undefined && data.days !== null) {
                if (!isValidPlanDays(data.days)) {
                    return apiError(HttpStatus.BAD_REQUEST, 'days must be a number between 1 and 3650.');
                }
                days = Math.round(data.days);
            }
            if (data.quotaGB !== undefined && data.quotaGB !== null) {
                if (!isValidQuotaGB(data.quotaGB)) {
                    return apiError(HttpStatus.BAD_REQUEST, 'quotaGB must be a number >= 0.');
                }
                quotaGB = data.quotaGB;
            }

            const user = newPanelUser({
                name,
                days,
                quotaBytes: quotaGB !== null && quotaGB > 0 ? Math.round(quotaGB * GB) : null,
                note: typeof data.note === 'string' ? data.note.slice(0, 200) : ''
            });
            users.push(user);
            await saveUsers(env, users);
            return apiJson(201, { success: true, user: apiUser(user), links: userLinks(request, user) });
        }

        // GET /users — list (no credentials, no links)
        if (segments.length === 1 && request.method === 'GET') {
            return apiJson(HttpStatus.OK, { success: true, users: users.map(apiUser) });
        }
        if (segments.length === 1) {
            return apiError(HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
        }

        const index = users.findIndex(u => u.id === segments[1]);
        if (index === -1) return apiError(HttpStatus.NOT_FOUND, 'User not found.');
        const user = users[index];

        // GET /users/:id
        if (segments.length === 2 && request.method === 'GET') {
            return apiJson(HttpStatus.OK, { success: true, user: apiUser(user) });
        }
        if (segments.length === 2) {
            return apiError(HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
        }

        const action = segments[2];
        if (request.method !== 'POST' || !['renew', 'disable', 'enable'].includes(action)) {
            return apiError(
                ['renew', 'disable', 'enable'].includes(action)
                    ? HttpStatus.METHOD_NOT_ALLOWED : HttpStatus.NOT_FOUND,
                ['renew', 'disable', 'enable'].includes(action)
                    ? 'Method not allowed.' : 'Not found.');
        }

        if (action === 'renew') {
            const data = await readJsonBody(request);
            if (!data || !isValidPlanDays(data.days)) {
                return apiError(HttpStatus.BAD_REQUEST, 'days is required and must be between 1 and 3650.');
            }
            const base = user.expiresAt && user.expiresAt > Date.now() ? user.expiresAt : Date.now();
            user.expiresAt = base + Math.round(data.days) * DAY_MS;
            user.enabled = true;
            users[index] = user;
            await saveUsers(env, users);
            return apiJson(HttpStatus.OK, {
                success: true, user: apiUser(user), links: userLinks(request, user)
            });
        }

        user.enabled = action === 'enable';
        users[index] = user;
        await saveUsers(env, users);
        return apiJson(HttpStatus.OK, { success: true, user: apiUser(user) });
    } catch (error) {
        return apiError(HttpStatus.INTERNAL_SERVER_ERROR, safeError(error));
    }
}

// --- Owner-session panel endpoints ------------------------------------------
// Panel-style envelope {success,status,message,body} like the rest of the
// panel, so the existing ttnApi() helper can consume them.

function panelJson(success: boolean, status: HttpStatus, message: string | null, body?: any): Response {
    return new Response(JSON.stringify({ success, status, message, body: body ?? null }), {
        status,
        headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' }
    });
}

async function requireOwner(request: Request, env: Env): Promise<Response | null> {
    const session = await getSession(request, env);
    if (!session) return panelJson(false, HttpStatus.UNAUTHORIZED, 'Unauthorized or expired session.');
    if (session.role !== 'owner') {
        return panelJson(false, HttpStatus.FORBIDDEN, 'Only the panel owner can do this.');
    }
    return null;
}

/** rest = 'api-key' | 'plans' | 'backup' (path after panel/) */
export async function handleCommercialPanel(request: Request, env: Env, rest: string): Promise<Response> {
    try {
        if (rest === 'plans' && request.method === 'GET') {
            // Any panel session (managers need presets for one-click create).
            const session = await getSession(request, env);
            if (!session) return panelJson(false, HttpStatus.UNAUTHORIZED, 'Unauthorized or expired session.');
            return panelJson(true, HttpStatus.OK, null, { plans: await getPlans(env) });
        }

        const denied = await requireOwner(request, env);
        if (denied) return denied;

        if (rest === 'api-key') {
            if (request.method === 'GET') {
                const record = await getApiKeyRecord(env);
                return panelJson(true, HttpStatus.OK, null, {
                    hasKey: Boolean(record),
                    createdAt: record?.createdAt ?? null,
                    lastUsedAt: record?.lastUsedAt ?? null
                });
            }
            if (request.method === 'POST') {
                // Plaintext is returned exactly once, here; only its
                // PBKDF2 hash is stored. Generating replaces the old key.
                const { apiKey, createdAt } = await generateApiKey(env);
                return panelJson(true, HttpStatus.OK, 'API key generated.', { apiKey, createdAt });
            }
            if (request.method === 'DELETE') {
                await revokeApiKey(env);
                return panelJson(true, HttpStatus.OK, 'API key revoked.');
            }
            return panelJson(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
        }

        if (rest === 'plans') {
            if (request.method !== 'PUT') {
                return panelJson(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
            }
            const data = await readJsonBody(request);
            const plans = normalizePlans(data?.plans);
            if (!plans) {
                return panelJson(false, HttpStatus.BAD_REQUEST,
                    'Invalid plans: each preset needs days 1..3650 and quotaGB >= 0.');
            }
            await savePlans(env, plans);
            return panelJson(true, HttpStatus.OK, 'Plans saved.', { plans });
        }

        if (rest === 'backup') {
            if (request.method === 'GET') return exportBackup(env);
            if (request.method === 'POST') return importBackup(request, env);
            return panelJson(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
        }

        return panelJson(false, HttpStatus.NOT_FOUND, 'Not found.');
    } catch (error) {
        return panelJson(false, HttpStatus.INTERNAL_SERVER_ERROR, safeError(error));
    }
}

// --- Backup export / import --------------------------------------------------
// Export: {version, exportedAt, users, plans, settings(non-secret)}.
// NEVER exported: API key hash, panel/admin passwords, telegram token,
// legacy UUID/Trojan password, secure path, warp private keys.
// Import validates everything first, then replaces users + plans only
// (settings are exported for reference and are not applied).

const BACKUP_SETTINGS_FIELDS = [
    'localDNS', 'antiSanctionDNS', 'fakeDNS', 'enableIPv6', 'allowLANConnection',
    'logLevel', 'protocols', 'ports', 'fingerprint', 'enableTFO',
    'fragmentMode', 'fragmentLengthMin', 'fragmentLengthMax', 'fragmentDelayMin',
    'fragmentDelayMax', 'fragmentPackets', 'enableECH', 'echServerName',
    'bypassIran', 'bypassChina', 'bypassRussia', 'bypassOpenAi', 'bypassGoogleAi',
    'bypassMicrosoft', 'bypassOracle', 'bypassDocker', 'bypassAdobe', 'bypassEpicGames',
    'bypassIntel', 'bypassAmd', 'bypassNvidia', 'bypassAsus', 'bypassHp', 'bypassLenovo',
    'blockAds', 'blockPorn', 'blockUDP443', 'blockMalware', 'blockPhishing',
    'blockCryptominers', 'customBypassRules', 'customBlockRules',
    'customBypassSanctionRules', 'warpRemoteDNS', 'warpEndpoints',
    'warpBestPingInterval', 'warpReservedBytes', 'cleanIPs', 'bestPingInterval',
    'cleanScanMode', 'cleanScanCountry', 'cleanScanLastAt',
    'cleanScanAutoApply', 'cleanScanAppliedAt', 'cleanScanCountries',
    'cleanCountryIPs',
    'panelVersion'
] as const;

async function exportBackup(env: Env): Promise<Response> {
    const [users, plans, storedSettings] = await Promise.all([
        getUsers(env),
        getPlans(env),
        env.kv.get('proxySettings', { type: 'json' }).catch(() => null) as Promise<any>
    ]);
    const settings: Record<string, unknown> = {};
    if (storedSettings && typeof storedSettings === 'object') {
        for (const field of BACKUP_SETTINGS_FIELDS) {
            if (field in storedSettings) settings[field] = storedSettings[field];
        }
    }
    const backup = {
        version: VERSION,
        exportedAt: new Date().toISOString(),
        users,
        plans,
        settings
    };
    const stamp = backup.exportedAt.slice(0, 10).replaceAll('-', '');
    return new Response(JSON.stringify(backup, null, 2), {
        status: HttpStatus.OK,
        headers: {
            'Content-Type': 'application/json',
            'Content-Disposition': `attachment; filename="tipstopnetwork-panel-backup-${stamp}.json"`,
            'Cache-Control': 'no-store, no-cache, must-revalidate, max-age=0'
        }
    });
}

function validateBackupUsers(input: unknown): PanelUser[] | null {
    if (!Array.isArray(input) || input.length > 10000) return null;
    const seen = new Set<string>();
    const users: PanelUser[] = [];
    for (const raw of input as any[]) {
        if (!raw || typeof raw !== 'object') return null;
        const str = (v: unknown, max: number) =>
            typeof v === 'string' && v.length > 0 && v.length <= max ? v : null;
        const id = str(raw.id, 64);
        const name = str(raw.name, 100);
        const uuid = str(raw.uuid, 64);
        const trojanPassword = str(raw.trojanPassword, 128);
        const subToken = str(raw.subToken, 128);
        if (!id || !name || !uuid || !trojanPassword || !subToken) return null;
        if (seen.has(id)) return null;
        seen.add(id);
        const expiresAt = raw.expiresAt === null || raw.expiresAt === undefined
            ? null
            : (typeof raw.expiresAt === 'number' && Number.isFinite(raw.expiresAt) && raw.expiresAt > 0
                ? raw.expiresAt : undefined);
        const quotaBytes = raw.quotaBytes === null || raw.quotaBytes === undefined
            ? null
            : (typeof raw.quotaBytes === 'number' && Number.isFinite(raw.quotaBytes) && raw.quotaBytes >= 0
                ? raw.quotaBytes : undefined);
        if (expiresAt === undefined || quotaBytes === undefined) return null;
        users.push({
            id,
            name,
            uuid,
            trojanPassword,
            subToken,
            enabled: raw.enabled !== false,
            expiresAt,
            createdAt: typeof raw.createdAt === 'number' && raw.createdAt > 0 ? raw.createdAt : Date.now(),
            note: typeof raw.note === 'string' ? raw.note.slice(0, 200) : '',
            quotaBytes,
            usedBytes: typeof raw.usedBytes === 'number' && raw.usedBytes >= 0 ? raw.usedBytes : 0
        });
    }
    return users;
}

async function importBackup(request: Request, env: Env): Promise<Response> {
    const data = await readJsonBody(request);
    if (!data || typeof data !== 'object') {
        return panelJson(false, HttpStatus.BAD_REQUEST, 'Invalid backup JSON.');
    }
    const users = validateBackupUsers(data.users);
    if (!users) return panelJson(false, HttpStatus.BAD_REQUEST, 'Invalid users in backup file.');
    let plans: PlanPreset[] | null = null;
    if (data.plans !== undefined) {
        plans = normalizePlans(data.plans);
        if (!plans) return panelJson(false, HttpStatus.BAD_REQUEST, 'Invalid plans in backup file.');
    }
    // Everything validated above; only now replace stored data.
    await saveUsers(env, users);
    if (plans) await savePlans(env, plans);
    return panelJson(true, HttpStatus.OK, 'Backup imported.', {
        users: users.length,
        plans: plans ? plans.length : 0
    });
}
