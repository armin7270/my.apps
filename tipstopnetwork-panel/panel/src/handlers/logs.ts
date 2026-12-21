import { getSession } from '@auth';
import { respond, HttpStatus, safeError } from '@common';
import { getGlobals } from '@settings';

// Live panel log (TipCloud superset, v1.1.0).
//
// Entries live in KV under `liveLog` as a JSON array capped at the most
// recent MAX_ENTRIES items. Every message passes through redact() before
// it is stored, so the log the owner copies out of the panel (e.g. to
// send for support) never carries credentials, config links, the secure
// path, or email addresses. appendLog() never throws: logging must not
// break the operation it describes.

export type LogLevel = 'debug' | 'info' | 'warn' | 'error';

export interface LogEntry {
    ts: number;
    level: LogLevel;
    msg: string;
}

const LOG_KV_KEY = 'liveLog';
const MAX_ENTRIES = 300;
const MAX_MSG_LENGTH = 1000;
const MAX_CLIENT_MSG_LENGTH = 500;
const LEVELS: LogLevel[] = ['debug', 'info', 'warn', 'error'];

export function normalizeLevel(level: unknown): LogLevel {
    return typeof level === 'string' && (LEVELS as string[]).includes(level)
        ? (level as LogLevel)
        : 'info';
}

/**
 * Strip anything secret-shaped from a log message: proxy config links,
 * Bearer tokens, password/token/secret assignments (plain and JSON),
 * UUIDs, email addresses, the panel secure path, long hex strings and
 * long base64/token-shaped strings.
 */
export function redact(input: string): string {
    let out = String(input ?? '');

    // Proxy config links carry credentials in the URI itself.
    out = out.replace(
        /\b(?:vless|vmess|trojan|ss|ssr|hysteria2?|tuic|wireguard):\/\/\S+/gi,
        '[redacted-link]'
    );

    // Authorization headers / bearer tokens.
    out = out.replace(/\bBearer\s+[A-Za-z0-9._\-~+/=]+/gi, 'Bearer [redacted]');

    // key=value secret fields: pass=..., token: ..., password ...
    out = out.replace(
        /\b(password|passwd|pass|pwd|token|api[_-]?token|secret|trPass|vlUUID|uuid)\s*[:=]\s*\S+/gi,
        '$1=[redacted]'
    );

    // JSON-style secret fields: "password": "..."
    out = out.replace(
        /("(?:password|passwd|pwd|token|api[_-]?token|secret|trPass|vlUUID|uuid|authorization)"\s*:\s*")[^"]*(")/gi,
        '$1[redacted]$2'
    );

    // key=value / key: value secret assignments.
    out = out.replace(
        /\b(password|passwd|pwd|token|api[_-]?token|secret|trPass|vlUUID|uuid|authorization)\b(\s*[:=]\s*)\S+/gi,
        '$1$2[redacted]'
    );

    // UUIDs (VLESS ids, account ids, ...).
    out = out.replace(
        /\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/gi,
        '[redacted-uuid]'
    );

    // Email addresses.
    out = out.replace(
        /\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b/g,
        '[redacted-email]'
    );

    // The panel secure path segment, wherever it appears (URLs, errors).
    try {
        const { securePath } = getGlobals();
        if (securePath && securePath.length >= 4) {
            out = out.split(securePath).join('[redacted-path]');
        }
    } catch {
        // Globals not initialised (should not happen in a request): the
        // generic patterns below still apply.
    }

    // Long hex (hashes, hex tokens, account ids).
    out = out.replace(/\b[0-9a-f]{32,}\b/gi, '[redacted]');

    // Long base64 / token-shaped strings (Cloudflare API tokens are 40
    // chars of [A-Za-z0-9_-]; JWT segments and base64 blobs match too).
    out = out.replace(/\b[A-Za-z0-9+/=_-]{40,}\b/g, '[redacted]');

    return out;
}

async function readEntries(env: Env): Promise<LogEntry[]> {
    try {
        const stored = await env.kv.get(LOG_KV_KEY, { type: 'json' }) as unknown;
        if (!Array.isArray(stored)) return [];
        return stored.filter(
            (entry): entry is LogEntry =>
                Boolean(entry)
                && typeof entry === 'object'
                && typeof (entry as LogEntry).ts === 'number'
                && typeof (entry as LogEntry).msg === 'string'
        ).map(entry => ({
            ts: entry.ts,
            level: normalizeLevel(entry.level),
            msg: entry.msg
        }));
    } catch {
        return [];
    }
}

// Serialise appends inside one isolate so concurrent handlers do not
// read-modify-write over each other. Across isolates KV is eventually
// consistent, so an occasional lost entry under parallel load is
// possible; that is acceptable for a diagnostic log.
let appendQueue: Promise<void> = Promise.resolve();

export function appendLog(env: Env, level: LogLevel, msg: string): Promise<void> {
    const entry: LogEntry = {
        ts: Date.now(),
        level: normalizeLevel(level),
        msg: redact(String(msg ?? '')).slice(0, MAX_MSG_LENGTH)
    };
    appendQueue = appendQueue.then(async () => {
        try {
            const entries = await readEntries(env);
            entries.push(entry);
            const capped = entries.slice(-MAX_ENTRIES);
            await env.kv.put(LOG_KV_KEY, JSON.stringify(capped));
        } catch {
            // Never throw: logging must not break the caller.
        }
    });
    return appendQueue;
}

/**
 * Owner-only gate shared by the log and self-update handlers.
 * Returns a denial Response, or null when the caller is the owner.
 */
export async function requireOwner(request: Request, env: Env): Promise<Response | null> {
    const session = await getSession(request, env);
    if (!session) {
        return respond(false, HttpStatus.UNAUTHORIZED, 'Unauthorized or expired session.');
    }
    if (session.role !== 'owner') {
        return respond(false, HttpStatus.FORBIDDEN, 'Only the panel owner can do this.');
    }
    return null;
}

const NO_STORE_HEADERS = {
    'Content-Type': 'application/json',
    'Cache-Control': 'no-store, no-cache, must-revalidate, max-age=0',
    'Pragma': 'no-cache',
    'Expires': '0'
};

/** GET panel/logs[?limit=N] -> body { entries: LogEntry[] } (oldest first). */
export async function handleGetLogs(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'GET') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    }
    try {
        const denied = await requireOwner(request, env);
        if (denied) return denied;

        const { searchParams } = getGlobals();
        const rawLimit = Number.parseInt(searchParams.get('limit') ?? '', 10);
        const limit = Number.isFinite(rawLimit) && rawLimit > 0
            ? Math.min(rawLimit, MAX_ENTRIES)
            : MAX_ENTRIES;

        const entries = (await readEntries(env)).slice(-limit);
        return respond(true, HttpStatus.OK, undefined, { entries }, NO_STORE_HEADERS);
    } catch (error) {
        return respond(
            false,
            HttpStatus.INTERNAL_SERVER_ERROR,
            `Error occurred while fetching logs: ${redact(safeError(error))}`
        );
    }
}

/** POST panel/logs/clear -> body { cleared: true }. Log is empty afterwards. */
export async function handleClearLogs(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'POST') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    }
    try {
        const denied = await requireOwner(request, env);
        if (denied) return denied;

        // Wait for in-flight appends so a queued entry cannot resurrect
        // the log right after the clear.
        await appendQueue.catch(() => undefined);
        await env.kv.delete(LOG_KV_KEY);
        return respond(true, HttpStatus.OK, undefined, { cleared: true });
    } catch (error) {
        return respond(
            false,
            HttpStatus.INTERNAL_SERVER_ERROR,
            `Error occurred while clearing logs: ${redact(safeError(error))}`
        );
    }
}

/**
 * POST panel/logs/client { level, msg } -> body { logged: true }.
 * Lets the panel frontend record client-side events in the same log.
 * Owner-only, length-capped, redacted, and prefixed with [client].
 */
export async function handleClientLog(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'POST') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    }
    try {
        const denied = await requireOwner(request, env);
        if (denied) return denied;

        const data = await request.json().catch(() => null) as
            | { level?: unknown; msg?: unknown }
            | null;
        const msg = typeof data?.msg === 'string' ? data.msg.trim() : '';
        if (!msg) {
            return respond(false, HttpStatus.BAD_REQUEST, 'Missing log message.');
        }

        await appendLog(
            env,
            normalizeLevel(data?.level),
            `[client] ${msg.slice(0, MAX_CLIENT_MSG_LENGTH)}`
        );
        return respond(true, HttpStatus.OK, undefined, { logged: true });
    } catch (error) {
        return respond(
            false,
            HttpStatus.INTERNAL_SERVER_ERROR,
            `Error occurred while writing log: ${redact(safeError(error))}`
        );
    }
}
