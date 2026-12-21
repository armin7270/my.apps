import { HttpStatus, respond } from '@common';
import { getGlobals } from '@settings';
import { AdminRole, getAdmins, randomToken, saveAdmins } from '@users';

// --- Password hashing (PBKDF2-HMAC-SHA256 via WebCrypto) -------------------
// Stored in KV under 'pwd' as: pbkdf2$<iterations>$<saltB64>$<hashB64>
// Legacy deployments may still hold a plaintext password there; it is
// verified with a constant-time-ish compare and migrated to a hash on the
// first successful login (or replaced by resetPassword, which always
// stores a hash).
// v1.1.2: 100k iterations plus cold-isolate bundle parse exceeded the
// Workers Free 10ms CPU budget on fresh installs, killing the
// set-password request (Cloudflare 1101/1102 HTML -> generic client
// error, no password saved). 2k salted iterations stays reasonable
// for a single-owner panel and fits the free budget; the stored
// format carries the iteration count, so existing 100k hashes still
// verify unchanged.
const PBKDF2_ITERATIONS = 2_000;
const PBKDF2_SALT_BYTES = 16;
const PBKDF2_HASH_BITS = 256;
export const MIN_PASSWORD_LENGTH = 8;

function bytesToBase64(bytes: Uint8Array): string {
    let binary = '';
    for (const byte of bytes) binary += String.fromCharCode(byte);
    return btoa(binary);
}

function base64ToBytes(base64: string): Uint8Array {
    return Uint8Array.from(atob(base64), c => c.charCodeAt(0));
}

function timingSafeEqual(a: Uint8Array, b: Uint8Array): boolean {
    let diff = a.length ^ b.length;
    const length = Math.max(a.length, b.length);
    for (let i = 0; i < length; i++) {
        diff |= (a[i] ?? 0) ^ (b[i] ?? 0);
    }
    return diff === 0;
}

async function derivePasswordHash(
    password: string,
    salt: Uint8Array,
    iterations: number
): Promise<Uint8Array> {
    const keyMaterial = await crypto.subtle.importKey(
        'raw',
        new TextEncoder().encode(password),
        'PBKDF2',
        false,
        ['deriveBits']
    );
    const bits = await crypto.subtle.deriveBits(
        { name: 'PBKDF2', hash: 'SHA-256', salt: salt as BufferSource, iterations },
        keyMaterial,
        PBKDF2_HASH_BITS
    );
    return new Uint8Array(bits);
}

export async function hashPassword(password: string): Promise<string> {
    const salt = new Uint8Array(PBKDF2_SALT_BYTES);
    crypto.getRandomValues(salt);
    const hash = await derivePasswordHash(password, salt, PBKDF2_ITERATIONS);
    return `pbkdf2$${PBKDF2_ITERATIONS}$${bytesToBase64(salt)}$${bytesToBase64(hash)}`;
}

function isHashedPassword(stored: string): boolean {
    return stored.startsWith('pbkdf2$');
}

export async function verifyPassword(password: string, stored: string): Promise<boolean> {
    if (!isHashedPassword(stored)) {
        // Legacy plaintext: constant-time-ish compare.
        return timingSafeEqual(
            new TextEncoder().encode(password),
            new TextEncoder().encode(stored)
        );
    }

    const parts = stored.split('$');
    if (parts.length !== 4) return false;
    const iterations = Number.parseInt(parts[1], 10);
    if (!Number.isFinite(iterations) || iterations < 1) return false;

    try {
        const salt = base64ToBytes(parts[2]);
        const expected = base64ToBytes(parts[3]);
        const actual = await derivePasswordHash(password, salt, iterations);
        return timingSafeEqual(actual, expected);
    } catch {
        return false;
    }
}

// --- Login rate limiting ----------------------------------------------------
// Per-IP failure counter in KV: `loginAttempts:<ip>` -> {count, lockedUntil}.
// 5 failures lock the IP for 15 minutes (429 + Retry-After); a successful
// login clears the counter. NOTE: KV is eventually consistent, so under a
// distributed/parallel attack the counter can lag and the limit is a
// best-effort speed bump, not a hard guarantee.
const MAX_LOGIN_FAILURES = 5;
const LOGIN_LOCK_MS = 15 * 60 * 1000;

interface LoginAttempts {
    count: number;
    lockedUntil: number;
}

export function getClientIp(request: Request): string {
    return request.headers.get('CF-Connecting-IP')
        ?? request.headers.get('X-Forwarded-For')?.split(',')[0]?.trim()
        ?? 'unknown';
}

async function readLoginAttempts(env: Env, ip: string): Promise<LoginAttempts> {
    const raw = await env.kv.get(`loginAttempts:${ip}`);
    if (!raw) return { count: 0, lockedUntil: 0 };
    try {
        const parsed = JSON.parse(raw) as Partial<LoginAttempts>;
        const attempts: LoginAttempts = {
            count: typeof parsed.count === 'number' ? parsed.count : 0,
            lockedUntil: typeof parsed.lockedUntil === 'number' ? parsed.lockedUntil : 0
        };
        // An expired lock resets the counter.
        if (attempts.lockedUntil && attempts.lockedUntil <= Date.now()) {
            return { count: 0, lockedUntil: 0 };
        }
        return attempts;
    } catch {
        return { count: 0, lockedUntil: 0 };
    }
}

async function recordLoginFailure(env: Env, ip: string): Promise<LoginAttempts> {
    const attempts = await readLoginAttempts(env, ip);
    attempts.count += 1;
    if (attempts.count >= MAX_LOGIN_FAILURES) {
        attempts.lockedUntil = Date.now() + LOGIN_LOCK_MS;
    }
    const ttlSeconds = attempts.lockedUntil
        ? Math.max(60, Math.ceil((attempts.lockedUntil - Date.now()) / 1000))
        : Math.ceil(LOGIN_LOCK_MS / 1000);
    await env.kv.put(`loginAttempts:${ip}`, JSON.stringify(attempts), {
        expirationTtl: ttlSeconds
    });
    return attempts;
}

function tooManyRequests(lockedUntil: number): Response {
    const retryAfter = Math.max(1, Math.ceil((lockedUntil - Date.now()) / 1000));
    return respond(
        false,
        HttpStatus.TOO_MANY_REQUESTS,
        'Too many failed login attempts. Please try again later.',
        null,
        { 'Retry-After': String(retryAfter) }
    );
}

export function logout(): Response {
    return respond(true, HttpStatus.OK, 'Successfully logged out!', null, {
        'Set-Cookie': 'jwtToken=; Path=/; Secure; SameSite=Strict; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT',
        'Content-Type': 'text/plain'
    });
}

export async function generateJWTToken(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'POST') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    }

    const ip = getClientIp(request);
    const attempts = await readLoginAttempts(env, ip);
    if (attempts.lockedUntil > Date.now()) {
        return tooManyRequests(attempts.lockedUntil);
    }

    const data = await request.json().catch(() => null) as any;
    const savedPass = await env.kv.get('pwd');
    const { accEmail } = getGlobals();
    const username = typeof data?.username === 'string' ? data.username.trim().toLowerCase() : '';
    const password = typeof data?.password === 'string' ? data.password : '';

    // Panel managers (v0.7): username+password against the admins list.
    // Legacy single-password login (account email + 'pwd') still works
    // and migrates to an owner admin on first successful login.
    const admins = await getAdmins(env);
    const admin = admins.find(a => a.username.toLowerCase() === username);
    let role: AdminRole = 'owner';
    let loginOk = false;
    if (admin) {
        loginOk = await verifyPassword(password, admin.passwordHash);
        role = admin.role;
    } else {
        const usernameOk = timingSafeEqual(
            new TextEncoder().encode(username),
            new TextEncoder().encode(accEmail.toLowerCase())
        );
        // Verify the password even when the username is wrong, so response
        // timing does not reveal which part failed.
        const passwordOk = savedPass !== null && await verifyPassword(password, savedPass);
        loginOk = usernameOk && passwordOk;
        role = 'owner';
    }

    if (!loginOk) {
        const updated = await recordLoginFailure(env, ip);
        if (updated.lockedUntil > Date.now()) {
            return tooManyRequests(updated.lockedUntil);
        }
        return respond(false, HttpStatus.UNAUTHORIZED, 'Wrong Credentials.');
    }

    await env.kv.delete(`loginAttempts:${ip}`);

    // Migrate a legacy plaintext password to a PBKDF2 hash, and create
    // the owner admin record for legacy logins (v0.7).
    if (!admin) {
        const hashed = savedPass !== null && isHashedPassword(savedPass)
            ? savedPass
            : await hashPassword(password);
        if (savedPass !== null && !isHashedPassword(savedPass)) {
            await env.kv.put('pwd', hashed);
        }
        // Only create the owner record when none exists yet: a custom
        // owner email (first-run choice, v1.1.1) must not gain a second
        // owner record when the legacy account-email path is used.
        if (!admins.some(a => a.role === 'owner')) {
            admins.push({
                username: accEmail.toLowerCase(),
                passwordHash: hashed,
                role: 'owner',
                createdAt: Date.now()
            });
            await saveAdmins(env, admins);
        }
    }

    let secretKey = await env.kv.get('secretKey');
    if (!secretKey) {
        secretKey = generateSecretKey();
        await env.kv.put('secretKey', secretKey);
    }

    const { accID } = getGlobals();
    const jwtToken = await signJwt({ id: accID, sub: username, role }, secretKey);

    return respond(true, HttpStatus.OK, 'Successfully generated Auth token', null, {
        'Set-Cookie': `jwtToken=${jwtToken}; Path=/; HttpOnly; Secure; Max-Age=${24 * 60 * 60}; SameSite=Strict`,
        'Content-Type': 'text/plain',
    });
}

function generateSecretKey(): string {
    const array = new Uint8Array(32);
    crypto.getRandomValues(array);

    return Array.from(array, byte => byte.toString(16).padStart(2, '0')).join('');
}

// v1.1.2: minimal HS256 JWT via WebCrypto (replaces jose: 31KB bundle
// and heavy per-login/session CPU on the Workers Free budget).
// Token format is standard JWT, so existing cookies keep verifying.
function base64UrlEncode(bytes: Uint8Array): string {
    return bytesToBase64(bytes).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '');
}
function base64UrlDecode(text: string): Uint8Array {
    const b64 = text.replaceAll('-', '+').replaceAll('_', '/')
        .padEnd(Math.ceil(text.length / 4) * 4, '=');
    return base64ToBytes(b64);
}
async function hmacKey(secretKey: string): Promise<CryptoKey> {
    return crypto.subtle.importKey('raw', new TextEncoder().encode(secretKey),
        { name: 'HMAC', hash: 'SHA-256' }, false, ['sign', 'verify']);
}
async function signJwt(payload: Record<string, unknown>, secretKey: string): Promise<string> {
    const now = Math.floor(Date.now() / 1000);
    const header = base64UrlEncode(new TextEncoder().encode(JSON.stringify({ alg: 'HS256', typ: 'JWT' })));
    const body = base64UrlEncode(new TextEncoder().encode(JSON.stringify(
        { ...payload, iat: now, exp: now + 24 * 60 * 60 })));
    const data = `${header}.${body}`;
    const sig = await crypto.subtle.sign('HMAC', await hmacKey(secretKey),
        new TextEncoder().encode(data));
    return `${data}.${base64UrlEncode(new Uint8Array(sig))}`;
}
async function verifyJwt(token: string, secretKey: string): Promise<Record<string, any> | null> {
    const parts = token.split('.');
    if (parts.length !== 3) return null;
    const ok = await crypto.subtle.verify('HMAC', await hmacKey(secretKey),
        base64UrlDecode(parts[2]) as BufferSource,
        new TextEncoder().encode(`${parts[0]}.${parts[1]}`));
    if (!ok) return null;
    const payload = JSON.parse(new TextDecoder().decode(base64UrlDecode(parts[1])));
    if (typeof payload.exp === 'number' && payload.exp <= Math.floor(Date.now() / 1000)) return null;
    return payload;
}

export interface PanelSession {
    username: string;
    role: AdminRole;
}

let cachedSecretKey: string | null = null;
export async function getSession(request: Request, env: Env): Promise<PanelSession | null> {
    try {
        const secretKey = cachedSecretKey ?? await env.kv.get('secretKey');
        if (secretKey) cachedSecretKey = secretKey;
        if (secretKey === null) return null;

        const cookie = request.headers.get('Cookie')?.match(/(^|;\s*)jwtToken=([^;]*)/);
        const token = cookie ? cookie[2] : null;
        if (!token) return null;

        const payload = await verifyJwt(token, secretKey);
        if (!payload) return null;
        // Legacy JWTs (pre-v0.7) carry no role: they were the owner.
        const role: AdminRole = payload.role === 'manager' ? 'manager' : 'owner';
        const username = typeof payload.sub === 'string' ? payload.sub : getGlobals().accEmail;
        return { username, role };
    } catch {
        return null;
    }
}

export async function authenticate(request: Request, env: Env): Promise<boolean> {
    return (await getSession(request, env)) !== null;
}

const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export async function resetPassword(request: Request, env: Env): Promise<Response> {
    // v1.1.2: never let an exception escape as an HTML error page (the
    // client could only show a generic "could not save"). Every failure
    // returns JSON with a safe stage code; no credential is ever logged
    // or echoed. A half-finished first setup (pwd written, admin record
    // write failed) can be completed by re-submitting the same email +
    // password, which is verified against the stored hash first.
    let stage = 'read-state';
    try {
        const session = await getSession(request, env);
        const auth = session !== null;
        const oldPwd = await env.kv.get('pwd');
        const admins = await getAdmins(env);
        const firstRun = !oldPwd && admins.length === 0;
        const completingSetup = Boolean(oldPwd) && admins.length === 0 && !auth;
        if (!auth && !firstRun && !completingSetup) {
            return respond(false, HttpStatus.UNAUTHORIZED, 'Unauthorized.', { code: 'ERR_UNAUTHORIZED' });
        }
        if (session && session.role !== 'owner') {
            return respond(false, HttpStatus.FORBIDDEN, 'Only the panel owner can reset the password.', { code: 'ERR_FORBIDDEN' });
        }
        const data = await request.json().catch(() => null) as any;
        const { accEmail } = getGlobals();
        let ownerEmail = '';
        if (firstRun || completingSetup) {
            ownerEmail = typeof data?.username === 'string'
                ? data.username.trim().toLowerCase() : '';
            if (!EMAIL_RE.test(ownerEmail)) {
                return respond(false, HttpStatus.BAD_REQUEST, 'Enter a valid email address.', { code: 'ERR_EMAIL' });
            }
        }
        const newPassword = typeof data?.password === 'string' ? data.password : '';
        if (newPassword.length < MIN_PASSWORD_LENGTH
            || !/[A-Z]/.test(newPassword) || !/\d/.test(newPassword)) {
            return respond(false, HttpStatus.BAD_REQUEST,
                'Password must be at least 8 characters and contain a capital letter and a number.',
                { code: 'ERR_PASSWORD_RULE' });
        }
        if (completingSetup) {
            stage = 'verify-setup';
            if (!oldPwd || !await verifyPassword(newPassword, oldPwd)) {
                return respond(false, HttpStatus.UNAUTHORIZED,
                    'Setup was partly saved with a different password. Enter that same password to finish, or reinstall the panel.',
                    { code: 'ERR_SETUP_INCOMPLETE' });
            }
            stage = 'kv-write-admins';
            await saveAdmins(env, [{
                username: ownerEmail, passwordHash: oldPwd,
                role: 'owner', createdAt: Date.now()
            }]);
            return respond(true, HttpStatus.OK,
                'Password set successfully. Please log in with your email and password.',
                null, {
                    'Set-Cookie': 'jwtToken=; Path=/; Secure; SameSite=Strict; Expires=Thu, 01 Jan 1970 00:00:00 GMT',
                    'Content-Type': 'text/plain',
                });
        }
        if (oldPwd && await verifyPassword(newPassword, oldPwd)) {
            return respond(false, HttpStatus.BAD_REQUEST, 'Please enter a new password.', { code: 'ERR_SAME_PASSWORD' });
        }
        stage = 'hash';
        const hashed = await hashPassword(newPassword);
        stage = 'kv-write-pwd';
        await env.kv.put('pwd', hashed);
        stage = 'kv-write-admins';
        if (firstRun) {
            await saveAdmins(env, [{
                username: ownerEmail, passwordHash: hashed,
                role: 'owner', createdAt: Date.now()
            }]);
        } else {
            const ownerName = (session?.username ?? accEmail).toLowerCase();
            const owner = admins.find(a => a.username.toLowerCase() === ownerName && a.role === 'owner')
                ?? admins.find(a => a.role === 'owner');
            if (owner) {
                owner.passwordHash = hashed;
                await saveAdmins(env, admins);
            } else {
                admins.push({
                    username: EMAIL_RE.test(ownerName) ? ownerName : accEmail.toLowerCase(),
                    passwordHash: hashed, role: 'owner', createdAt: Date.now()
                });
                await saveAdmins(env, admins);
            }
        }
        return respond(true, HttpStatus.OK,
            firstRun
                ? 'Password set successfully. Please log in with your email and password.'
                : 'Password changed successfully. Please log in again.',
            null, {
                'Set-Cookie': 'jwtToken=; Path=/; Secure; SameSite=Strict; Expires=Thu, 01 Jan 1970 00:00:00 GMT',
                'Content-Type': 'text/plain',
            });
    } catch (error) {
        const code = stage === 'hash' ? 'ERR_HASH'
            : stage.startsWith('kv-write') ? 'ERR_KV_WRITE'
            : 'ERR_SETUP';
        console.error(`reset-password failed stage=${stage} code=${code}`);
        return respond(false, HttpStatus.INTERNAL_SERVER_ERROR,
            `Could not save password (${code}). Please try again.`, { code });
    }
}

// --- Provisioning API key (v1.0, commercial) -------------------------------
// KV 'apiKey' -> { hash, createdAt, lastUsedAt }. The plaintext key
// (ttn_<48 hex>) is shown to the owner exactly once at generation time;
// only its PBKDF2 salted hash (same scheme as panel passwords) is stored.
// Auth failures are rate-limited per IP in KV exactly like login failures
// (10 failures lock the IP for 15 minutes); overall request rate is capped
// per IP in isolate memory (120/min, best-effort across isolates).
export interface ApiKeyRecord {
    hash: string;
    createdAt: number;
    lastUsedAt: number | null;
}

const MAX_API_AUTH_FAILURES = 10;
const API_LOCK_MS = 15 * 60 * 1000;
const API_RATE_LIMIT = 120;
const API_RATE_WINDOW_MS = 60 * 1000;
const apiRate = new Map<string, { count: number; windowStart: number }>();

export async function getApiKeyRecord(env: Env): Promise<ApiKeyRecord | null> {
    const record = await env.kv.get('apiKey', { type: 'json' }).catch(() => null) as ApiKeyRecord | null;
    return record && typeof record.hash === 'string' ? record : null;
}

/** Generates a fresh key, replacing any previous one. Returns plaintext once. */
export async function generateApiKey(env: Env): Promise<{ apiKey: string; createdAt: number }> {
    const apiKey = `ttn_${randomToken(24)}`;
    const record: ApiKeyRecord = {
        hash: await hashPassword(apiKey),
        createdAt: Date.now(),
        lastUsedAt: null
    };
    await env.kv.put('apiKey', JSON.stringify(record));
    return { apiKey, createdAt: record.createdAt };
}

export async function revokeApiKey(env: Env): Promise<void> {
    await env.kv.delete('apiKey');
}

export type ApiAuthResult =
    | { ok: true }
    | { ok: false; status: HttpStatus; error: string; retryAfter?: number };

export async function verifyApiKey(request: Request, env: Env): Promise<ApiAuthResult> {
    const ip = getClientIp(request);

    // Per-IP request rate cap (in-memory, isolate-local).
    const now = Date.now();
    const rate = apiRate.get(ip);
    if (!rate || now - rate.windowStart >= API_RATE_WINDOW_MS) {
        apiRate.set(ip, { count: 1, windowStart: now });
    } else {
        rate.count += 1;
        if (rate.count > API_RATE_LIMIT) {
            return {
                ok: false, status: HttpStatus.TOO_MANY_REQUESTS,
                error: 'Too many API requests. Please try again later.',
                retryAfter: Math.max(1, Math.ceil((rate.windowStart + API_RATE_WINDOW_MS - now) / 1000))
            };
        }
    }

    // Per-IP auth-failure lock (KV, same pattern as the login limiter).
    const attemptsRaw = await env.kv.get(`apiAttempts:${ip}`);
    let attempts: LoginAttempts = { count: 0, lockedUntil: 0 };
    if (attemptsRaw) {
        try {
            const parsed = JSON.parse(attemptsRaw) as Partial<LoginAttempts>;
            attempts = {
                count: typeof parsed.count === 'number' ? parsed.count : 0,
                lockedUntil: typeof parsed.lockedUntil === 'number' ? parsed.lockedUntil : 0
            };
            if (attempts.lockedUntil && attempts.lockedUntil <= now) {
                attempts = { count: 0, lockedUntil: 0 };
            }
        } catch { /* keep defaults */ }
    }
    if (attempts.lockedUntil > now) {
        return {
            ok: false, status: HttpStatus.TOO_MANY_REQUESTS,
            error: 'Too many failed API authentication attempts. Please try again later.',
            retryAfter: Math.max(1, Math.ceil((attempts.lockedUntil - now) / 1000))
        };
    }

    const header = request.headers.get('Authorization') ?? '';
    const presented = header.startsWith('Bearer ') ? header.slice(7).trim() : '';
    const record = await getApiKeyRecord(env);
    const valid = Boolean(record) && presented.startsWith('ttn_')
        && await verifyPassword(presented, record!.hash);

    if (!valid) {
        attempts.count += 1;
        if (attempts.count >= MAX_API_AUTH_FAILURES) {
            attempts.lockedUntil = now + API_LOCK_MS;
        }
        const ttlSeconds = attempts.lockedUntil
            ? Math.max(60, Math.ceil((attempts.lockedUntil - now) / 1000))
            : Math.ceil(API_LOCK_MS / 1000);
        await env.kv.put(`apiAttempts:${ip}`, JSON.stringify(attempts), {
            expirationTtl: ttlSeconds
        });
        if (attempts.lockedUntil > now) {
            return {
                ok: false, status: HttpStatus.TOO_MANY_REQUESTS,
                error: 'Too many failed API authentication attempts. Please try again later.',
                retryAfter: Math.ceil(API_LOCK_MS / 1000)
            };
        }
        return {
            ok: false, status: HttpStatus.UNAUTHORIZED,
            error: record ? 'Invalid API key.' : 'API key is not configured.'
        };
    }

    if (attempts.count) await env.kv.delete(`apiAttempts:${ip}`);
    // Track last use, throttled to one KV write per minute.
    if (!record!.lastUsedAt || now - record!.lastUsedAt >= 60 * 1000) {
        record!.lastUsedAt = now;
        await env.kv.put('apiKey', JSON.stringify(record));
    }
    return { ok: true };
}
