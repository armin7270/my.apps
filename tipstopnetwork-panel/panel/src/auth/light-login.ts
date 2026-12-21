import { LightIdentity, cachedSecret, clientIp, getAdmins, hashPassword, respond, saveAdmins, setCachedSecret, signJwt, timingSafeEqual, verifyPassword } from './light-core';

export async function lightLogin(request: Request, env: Env, identity: LightIdentity): Promise<Response> {
    if (request.method !== 'POST') return respond(false, 405, 'Method not allowed.');
    const ip = clientIp(request);
    const attemptsKey = `loginAttempts:${ip}`;
    let attempts = { count: 0, lockedUntil: 0 };
    try {
        const raw = await env.kv.get(attemptsKey);
        if (raw) {
            const parsed = JSON.parse(raw);
            attempts = {
                count: typeof parsed.count === 'number' ? parsed.count : 0,
                lockedUntil: typeof parsed.lockedUntil === 'number' ? parsed.lockedUntil : 0
            };
            if (attempts.lockedUntil && attempts.lockedUntil <= Date.now()) attempts = { count: 0, lockedUntil: 0 };
        }
    } catch { /* fresh KV: no attempts yet */ }
    if (attempts.lockedUntil > Date.now()) {
        return respond(false, 429, 'Too many failed login attempts. Please try again later.', null,
            { 'Retry-After': String(Math.max(1, Math.ceil((attempts.lockedUntil - Date.now()) / 1000))) });
    }
    const data = await request.json().catch(() => null) as any;
    const username = typeof data?.username === 'string' ? data.username.trim().toLowerCase() : '';
    const password = typeof data?.password === 'string' ? data.password : '';
    const savedPass = await env.kv.get('pwd').catch(() => null);
    const admins = await getAdmins(env);
    const admin = admins.find(a => a.username.toLowerCase() === username);
    let role: 'owner' | 'manager' = 'owner';
    let loginOk = false;
    if (admin) {
        loginOk = await verifyPassword(password, admin.passwordHash);
        role = admin.role;
    } else {
        const usernameOk = timingSafeEqual(new TextEncoder().encode(username),
            new TextEncoder().encode(identity.accEmail));
        const passwordOk = savedPass !== null && await verifyPassword(password, savedPass);
        loginOk = usernameOk && passwordOk;
    }
    if (!loginOk) {
        attempts.count += 1;
        if (attempts.count >= 5) attempts.lockedUntil = Date.now() + 15 * 60 * 1000;
        const ttl = attempts.lockedUntil
            ? Math.max(60, Math.ceil((attempts.lockedUntil - Date.now()) / 1000)) : 900;
        await env.kv.put(attemptsKey, JSON.stringify(attempts), { expirationTtl: ttl }).catch(() => null);
        if (attempts.lockedUntil > Date.now()) {
            return respond(false, 429, 'Too many failed login attempts. Please try again later.', null,
                { 'Retry-After': String(Math.max(1, Math.ceil((attempts.lockedUntil - Date.now()) / 1000))) });
        }
        return respond(false, 401, 'Wrong Credentials.');
    }
    await env.kv.delete(attemptsKey).catch(() => null);
    if (!admin) {
        const hashed = savedPass !== null && savedPass.startsWith('pbkdf2$')
            ? savedPass : await hashPassword(password);
        if (savedPass !== null && !savedPass.startsWith('pbkdf2$')) await env.kv.put('pwd', hashed);
        if (!admins.some(a => a.role === 'owner')) {
            admins.push({ username: identity.accEmail, passwordHash: hashed, role: 'owner', createdAt: Date.now() });
            await saveAdmins(env, admins);
        }
    }
    let secretKey = cachedSecret() ?? await env.kv.get('secretKey').catch(() => null);
    if (!secretKey) {
        const array = new Uint8Array(32);
        crypto.getRandomValues(array);
        secretKey = Array.from(array, byte => byte.toString(16).padStart(2, '0')).join('');
        await env.kv.put('secretKey', secretKey);
    }
    setCachedSecret(secretKey);
    const jwtToken = await signJwt({ id: identity.accID, sub: username, role }, secretKey);
    return respond(true, 200, 'Successfully generated Auth token', null, {
        'Set-Cookie': `jwtToken=${jwtToken}; Path=/; HttpOnly; Secure; Max-Age=${24 * 60 * 60}; SameSite=Strict`,
        'Content-Type': 'text/plain'
    });
}

// --- Panel/login page renders (contents chunks load only here) ---
