import { HttpStatus, respond } from '@common';
import { SignJWT, jwtVerify } from 'jose';
import { getGlobals } from '@settings';
import { AdminRole, getAdmins, saveAdmins } from '@users';

// --- Password hashing (PBKDF2-HMAC-SHA256 via WebCrypto) -------------------
// Stored in KV under 'pwd' as: pbkdf2$<iterations>$<saltB64>$<hashB64>
// Legacy deployments may still hold a plaintext password there; it is
// verified with a constant-time-ish compare and migrated to a hash on the
// first successful login (or replaced by resetPassword, which always
// stores a hash).
const PBKDF2_ITERATIONS = 100_000;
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

function getClientIp(request: Request): string {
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
        admins.push({
            username: accEmail.toLowerCase(),
            passwordHash: hashed,
            role: 'owner',
            createdAt: Date.now()
        });
        await saveAdmins(env, admins);
    }

    let secretKey = await env.kv.get('secretKey');
    if (!secretKey) {
        secretKey = generateSecretKey();
        await env.kv.put('secretKey', secretKey);
    }

    const secret = new TextEncoder().encode(secretKey);
    const { accID } = getGlobals();
    const jwtToken = await new SignJWT({ id: accID, sub: username, role })
        .setProtectedHeader({ alg: 'HS256' })
        .setIssuedAt()
        .setExpirationTime('24h')
        .sign(secret);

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

export interface PanelSession {
    username: string;
    role: AdminRole;
}

export async function getSession(request: Request, env: Env): Promise<PanelSession | null> {
    try {
        const secretKey = await env.kv.get('secretKey');
        if (secretKey === null) return null;

        const secret = new TextEncoder().encode(secretKey);
        const cookie = request.headers.get('Cookie')?.match(/(^|;\s*)jwtToken=([^;]*)/);
        const token = cookie ? cookie[2] : null;
        if (!token) return null;

        const { payload } = await jwtVerify(token, secret);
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

export async function resetPassword(request: Request, env: Env): Promise<Response> {
    const session = await getSession(request, env);
    const auth = session !== null;
    const oldPwd = await env.kv.get('pwd');
    if (oldPwd && !auth) {
        return respond(false, HttpStatus.UNAUTHORIZED, 'Unauthorized.');
    }
    if (session && session.role !== 'owner') {
        return respond(false, HttpStatus.FORBIDDEN, 'Only the panel owner can reset the password.');
    }

    const data = await request.json().catch(() => null) as any;
    const { accEmail } = getGlobals();

    if (!auth && !data?.username) {
        return respond(false, HttpStatus.BAD_REQUEST, 'Missing username.');
    }

    if (data?.username
        && (typeof data.username !== 'string'
            || data.username.toLowerCase() !== accEmail.toLowerCase())) {
        return respond(false, HttpStatus.BAD_REQUEST, 'Wrong username.');
    }

    const newPassword = typeof data?.password === 'string' ? data.password : '';
    if (newPassword.length < MIN_PASSWORD_LENGTH) {
        return respond(
            false,
            HttpStatus.BAD_REQUEST,
            `Password must be at least ${MIN_PASSWORD_LENGTH} characters long.`
        );
    }

    if (oldPwd && await verifyPassword(newPassword, oldPwd)) {
        return respond(false, HttpStatus.BAD_REQUEST, 'Please enter a new Password.');
    }

    const hashed = await hashPassword(newPassword);
    await env.kv.put('pwd', hashed);
    // Keep the owner admin record in sync (v0.7).
    const admins = await getAdmins(env);
    const ownerName = (session?.username ?? accEmail).toLowerCase();
    const owner = admins.find(a => a.username.toLowerCase() === ownerName && a.role === 'owner')
        ?? admins.find(a => a.role === 'owner');
    if (owner) {
        owner.passwordHash = hashed;
        await saveAdmins(env, admins);
    } else if (admins.length === 0) {
        await saveAdmins(env, [{
            username: accEmail.toLowerCase(),
            passwordHash: hashed,
            role: 'owner',
            createdAt: Date.now()
        }]);
    }

    return respond(true, HttpStatus.OK, 'Successfully logged in!', null, {
        'Set-Cookie': 'jwtToken=; Path=/; Secure; SameSite=Strict; Expires=Thu, 01 Jan 1970 00:00:00 GMT',
        'Content-Type': 'text/plain',
    });
}
