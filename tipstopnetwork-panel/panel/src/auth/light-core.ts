// v1.1.2 light auth/page fast paths.
//
// Fresh installs on Workers Free were dying with Cloudflare 1101 before
// the set-password handler could answer: the main module statically
// imported the settings chunk (settings+kv+main+api+warp, ~26KB) and
// the auth chunk pulled settings+users again, so a cold isolate spent
// its whole CPU budget parsing before PBKDF2/KV even started. This
// module is deliberately self-contained (no settings/users imports):
// the router handles set-password, login, logout and the panel/login
// page renders through here, touching only KV + WebCrypto. Hash and
// JWT formats are byte-compatible with auth.ts, so sessions and stored
// passwords interchange freely with the full handlers.

const PBKDF2_ITERATIONS = 2_000;
export const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export interface LightAdmin {
    username: string;
    passwordHash: string;
    role: 'owner' | 'manager';
    createdAt: number;
}

export interface LightIdentity {
    securePath: string;
    accEmail: string;
    accID: string;
}

export function lightIdentity(env: Env): LightIdentity | null {
    const embedded = typeof EMBEDED_SETTINGS !== 'undefined' ? EMBEDED_SETTINGS : null;
    const securePath = env.SECURE_PATH || embedded?.securePath || '';
    if (!securePath) return null;
    return {
        securePath,
        accEmail: (env.PANEL_EMAIL || embedded?.accEmail || 'admin').toLowerCase(),
        accID: embedded?.accID || ''
    };
}

export function respond(success: boolean, status: number, message?: string, body?: any,
    headers?: Record<string, string>): Response {
    return new Response(JSON.stringify({
        success, status, message: message ?? null, body: body ?? null
    }), {
        status,
        headers: { 'Content-Type': 'application/json', 'X-Content-Type-Options': 'nosniff', ...headers }
    });
}

function bytesToBase64(bytes: Uint8Array): string {
    let binary = '';
    for (const byte of bytes) binary += String.fromCharCode(byte);
    return btoa(binary);
}
function base64ToBytes(base64: string): Uint8Array {
    return Uint8Array.from(atob(base64), c => c.charCodeAt(0));
}
export function timingSafeEqual(a: Uint8Array, b: Uint8Array): boolean {
    let diff = a.length ^ b.length;
    const length = Math.max(a.length, b.length);
    for (let i = 0; i < length; i++) diff |= (a[i] ?? 0) ^ (b[i] ?? 0);
    return diff === 0;
}

async function derive(password: string, salt: Uint8Array, iterations: number): Promise<Uint8Array> {
    const key = await crypto.subtle.importKey('raw', new TextEncoder().encode(password),
        'PBKDF2', false, ['deriveBits']);
    const bits = await crypto.subtle.deriveBits(
        { name: 'PBKDF2', hash: 'SHA-256', salt: salt as BufferSource, iterations }, key, 256);
    return new Uint8Array(bits);
}

export async function hashPassword(password: string): Promise<string> {
    const salt = new Uint8Array(16);
    crypto.getRandomValues(salt);
    const hash = await derive(password, salt, PBKDF2_ITERATIONS);
    return `pbkdf2$${PBKDF2_ITERATIONS}$${bytesToBase64(salt)}$${bytesToBase64(hash)}`;
}

export async function verifyPassword(password: string, stored: string): Promise<boolean> {
    if (!stored.startsWith('pbkdf2$')) {
        return timingSafeEqual(new TextEncoder().encode(password), new TextEncoder().encode(stored));
    }
    const parts = stored.split('$');
    if (parts.length !== 4) return false;
    const iterations = Number.parseInt(parts[1], 10);
    if (!Number.isFinite(iterations) || iterations < 1) return false;
    try {
        const actual = await derive(password, base64ToBytes(parts[2]), iterations);
        return timingSafeEqual(actual, base64ToBytes(parts[3]));
    } catch {
        return false;
    }
}

export async function getAdmins(env: Env): Promise<LightAdmin[]> {
    const admins = await env.kv.get('admins', { type: 'json' }).catch(() => null) as LightAdmin[] | null;
    return Array.isArray(admins) ? admins : [];
}
export async function saveAdmins(env: Env, admins: LightAdmin[]): Promise<void> {
    await env.kv.put('admins', JSON.stringify(admins));
}

// --- HS256 JWT (same format/secret as auth.ts) ---
function base64UrlEncode(bytes: Uint8Array): string {
    return bytesToBase64(bytes).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '');
}
function base64UrlDecode(text: string): Uint8Array {
    return base64ToBytes(text.replaceAll('-', '+').replaceAll('_', '/')
        .padEnd(Math.ceil(text.length / 4) * 4, '='));
}
async function hmacKey(secretKey: string): Promise<CryptoKey> {
    return crypto.subtle.importKey('raw', new TextEncoder().encode(secretKey),
        { name: 'HMAC', hash: 'SHA-256' }, false, ['sign', 'verify']);
}
export async function signJwt(payload: Record<string, unknown>, secretKey: string): Promise<string> {
    const now = Math.floor(Date.now() / 1000);
    const header = base64UrlEncode(new TextEncoder().encode(JSON.stringify({ alg: 'HS256', typ: 'JWT' })));
    const body = base64UrlEncode(new TextEncoder().encode(JSON.stringify(
        { ...payload, iat: now, exp: now + 24 * 60 * 60 })));
    const data = `${header}.${body}`;
    const sig = await crypto.subtle.sign('HMAC', await hmacKey(secretKey), new TextEncoder().encode(data));
    return `${data}.${base64UrlEncode(new Uint8Array(sig))}`;
}

let cachedSecretKey: string | null = null;
export async function lightSession(request: Request, env: Env, accEmail: string)
    : Promise<{ username: string; role: 'owner' | 'manager' } | null> {
    try {
        const secretKey = cachedSecretKey ?? await env.kv.get('secretKey').catch(() => null);
        if (secretKey) cachedSecretKey = secretKey;
        if (!secretKey) return null;
        const cookie = request.headers.get('Cookie')?.match(/(^|;\s*)jwtToken=([^;]*)/);
        const token = cookie ? cookie[2] : null;
        if (!token) return null;
        const parts = token.split('.');
        if (parts.length !== 3) return null;
        const ok = await crypto.subtle.verify('HMAC', await hmacKey(secretKey),
            base64UrlDecode(parts[2]) as BufferSource,
            new TextEncoder().encode(`${parts[0]}.${parts[1]}`));
        if (!ok) return null;
        const payload = JSON.parse(new TextDecoder().decode(base64UrlDecode(parts[1])));
        if (typeof payload.exp === 'number' && payload.exp <= Math.floor(Date.now() / 1000)) return null;
        return {
            username: typeof payload.sub === 'string' ? payload.sub : accEmail,
            role: payload.role === 'manager' ? 'manager' : 'owner'
        };
    } catch {
        return null;
    }
}

export const CLEAR_COOKIE = 'jwtToken=; Path=/; Secure; SameSite=Strict; Expires=Thu, 01 Jan 1970 00:00:00 GMT';

export function lightLogout(): Response {
    return respond(true, 200, 'Successfully logged out!', null, {
        'Set-Cookie': 'jwtToken=; Path=/; Secure; SameSite=Strict; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT',
        'Content-Type': 'text/plain'
    });
}


export function clientIp(request: Request): string {
    return request.headers.get('CF-Connecting-IP')
        ?? request.headers.get('X-Forwarded-For')?.split(',')[0]?.trim() ?? 'unknown';
}


export function cachedSecret(): string | null { return cachedSecretKey; }
export function setCachedSecret(value: string): void { cachedSecretKey = value; }
