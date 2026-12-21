/* TipCloud live connected-IP monitoring (1.0.6).
   Records authenticated VLESS/Trojan client sessions (IP + Cloudflare
   geo/colo + protocol + first/last seen + count) in KV for the panel's
   «اتصال‌های زنده» card. No destination or content is ever recorded.
   Writes are throttled per IP+protocol (~1/min), entries expire after
   ~10 minutes of inactivity and are pruned on read. Recording is
   fire-and-forget: a KV failure must never break the proxy path. */

export interface LiveConnection {
    ip: string;
    country: string;
    city: string;
    colo: string;
    protocol: string;
    firstSeen: number;
    lastSeen: number;
    count: number;
}

const KV_KEY = 'liveConnections';
const THROTTLE_MS = 60_000;
const EXPIRY_MS = 10 * 60_000;
const MAX_ENTRIES = 200;

/* Per-isolate throttle so activity touches stay cheap. */
const lastWriteByKey = new Map<string, number>();

function clientIp(request: Request): string {
    const cfIp = request.headers.get('CF-Connecting-IP');
    if (cfIp) return cfIp.trim();
    const forwarded = request.headers.get('X-Forwarded-For');
    return forwarded ? forwarded.split(',')[0].trim() : '';
}

async function readMap(env: Env): Promise<Record<string, LiveConnection>> {
    const stored = await env.kv.get(KV_KEY, { type: 'json' }) as
        Record<string, LiveConnection> | null;
    return stored && typeof stored === 'object' && !Array.isArray(stored)
        ? stored : {};
}

function prune(map: Record<string, LiveConnection>, now: number): boolean {
    let changed = false;
    for (const [key, entry] of Object.entries(map)) {
        if (!entry || typeof entry.lastSeen !== 'number' ||
            now - entry.lastSeen > EXPIRY_MS) {
            delete map[key];
            changed = true;
        }
    }
    const keys = Object.keys(map);
    if (keys.length > MAX_ENTRIES) {
        keys.sort((a, b) => map[b].lastSeen - map[a].lastSeen);
        for (const key of keys.slice(MAX_ENTRIES)) {
            delete map[key];
            changed = true;
        }
    }
    return changed;
}

/**
 * Record/touch a session. Never throws and never blocks the caller:
 * the KV work runs in waitUntil when a context is available.
 * Returns the background promise (tests may await it).
 */
export function recordLiveConnection(
    env: Env,
    request: Request,
    protocol: string,
    ctx?: ExecutionContext
): Promise<void> {
    const task = (async () => {
        try {
            const ip = clientIp(request);
            if (!ip || !env?.kv) return;
            const key = `${ip}|${protocol}`;
            const now = Date.now();
            if (now - (lastWriteByKey.get(key) ?? 0) < THROTTLE_MS) return;
            lastWriteByKey.set(key, now);
            if (lastWriteByKey.size > MAX_ENTRIES * 2) {
                for (const [k, at] of lastWriteByKey) {
                    if (now - at > EXPIRY_MS) lastWriteByKey.delete(k);
                }
            }
            const cf: any = (request as any).cf ?? {};
            const map = await readMap(env);
            prune(map, now);
            const existing = map[key];
            map[key] = {
                ip,
                country: String(cf.country ?? existing?.country ?? ''),
                city: String(cf.city ?? existing?.city ?? ''),
                colo: String(cf.colo ?? existing?.colo ?? ''),
                protocol,
                firstSeen: existing?.firstSeen ?? now,
                lastSeen: now,
                count: (existing?.count ?? 0) + 1
            };
            prune(map, now);
            await env.kv.put(KV_KEY, JSON.stringify(map), {
                expirationTtl: Math.ceil(EXPIRY_MS / 1000) + 60
            });
        } catch {
            /* Monitoring must never break proxying. */
        }
    })();
    try { ctx?.waitUntil(task); } catch { /* no context: task still runs */ }
    return task;
}

export async function getLiveConnections(env: Env): Promise<{
    connections: LiveConnection[];
    online: number;
    now: number;
}> {
    const now = Date.now();
    let map: Record<string, LiveConnection> = {};
    try {
        map = await readMap(env);
        if (prune(map, now)) {
            try {
                await env.kv.put(KV_KEY, JSON.stringify(map), {
                    expirationTtl: Math.ceil(EXPIRY_MS / 1000) + 60
                });
            } catch { /* pruned view is still returned */ }
        }
    } catch {
        map = {};
    }
    const connections = Object.values(map)
        .sort((a, b) => b.lastSeen - a.lastSeen);
    return {
        connections,
        online: new Set(connections.map(c => c.ip)).size,
        now
    };
}
