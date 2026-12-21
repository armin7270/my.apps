import { CLEAR_COOKIE, EMAIL_RE, LightIdentity, getAdmins, hashPassword, lightSession, respond, saveAdmins, verifyPassword } from './light-core';

export async function lightResetPassword(request: Request, env: Env, identity: LightIdentity): Promise<Response> {
    let stage = 'read-state';
    try {
        const session = await lightSession(request, env, identity.accEmail);
        const auth = session !== null;
        const oldPwd = await env.kv.get('pwd');
        const admins = await getAdmins(env);
        const firstRun = !oldPwd && admins.length === 0;
        const completingSetup = Boolean(oldPwd) && admins.length === 0 && !auth;
        const data0 = !auth && !firstRun && !completingSetup
            ? await request.clone().json().catch(() => null) as any : null;
        if (!auth && !firstRun && !completingSetup) {
            // Idempotent retry: first attempt saved but its response was
            // lost (Workers Free cold isolate). Same owner email+password
            // resubmitted means setup already succeeded.
            const retryEmail = typeof data0?.username === 'string' ? data0.username.trim().toLowerCase() : '';
            const retryPassword = typeof data0?.password === 'string' ? data0.password : '';
            const owner = admins.find(a => a.role === 'owner');
            if (oldPwd && owner && retryEmail === owner.username.toLowerCase()
                && await verifyPassword(retryPassword, oldPwd)) {
                return respond(true, 200, 'Password set successfully. Please log in with your email and password.',
                    null, { 'Set-Cookie': CLEAR_COOKIE, 'Content-Type': 'text/plain' });
            }
            return respond(false, 401, 'Unauthorized.', { code: 'ERR_UNAUTHORIZED' });
        }
        if (session && session.role !== 'owner') {
            return respond(false, 403, 'Only the panel owner can reset the password.', { code: 'ERR_FORBIDDEN' });
        }
        const data = await request.json().catch(() => null) as any;
        let ownerEmail = '';
        if (firstRun || completingSetup) {
            ownerEmail = typeof data?.username === 'string' ? data.username.trim().toLowerCase() : '';
            if (!EMAIL_RE.test(ownerEmail)) {
                return respond(false, 400, 'Enter a valid email address.', { code: 'ERR_EMAIL' });
            }
        }
        const newPassword = typeof data?.password === 'string' ? data.password : '';
        if (newPassword.length < 8 || !/[A-Z]/.test(newPassword) || !/\d/.test(newPassword)) {
            return respond(false, 400,
                'Password must be at least 8 characters and contain a capital letter and a number.',
                { code: 'ERR_PASSWORD_RULE' });
        }
        if (completingSetup) {
            stage = 'verify-setup';
            if (!oldPwd || !await verifyPassword(newPassword, oldPwd)) {
                return respond(false, 401,
                    'Setup was partly saved with a different password. Enter that same password to finish, or reinstall the panel.',
                    { code: 'ERR_SETUP_INCOMPLETE' });
            }
            stage = 'kv-write-admins';
            await saveAdmins(env, [{ username: ownerEmail, passwordHash: oldPwd, role: 'owner', createdAt: Date.now() }]);
            return respond(true, 200, 'Password set successfully. Please log in with your email and password.',
                null, { 'Set-Cookie': CLEAR_COOKIE, 'Content-Type': 'text/plain' });
        }
        if (oldPwd && await verifyPassword(newPassword, oldPwd)) {
            return respond(false, 400, 'Please enter a new password.', { code: 'ERR_SAME_PASSWORD' });
        }
        stage = 'hash';
        const hashed = await hashPassword(newPassword);
        stage = 'kv-write-pwd';
        await env.kv.put('pwd', hashed);
        stage = 'kv-write-admins';
        if (firstRun) {
            await saveAdmins(env, [{ username: ownerEmail, passwordHash: hashed, role: 'owner', createdAt: Date.now() }]);
        } else {
            const ownerName = (session?.username ?? identity.accEmail).toLowerCase();
            const owner = admins.find(a => a.username.toLowerCase() === ownerName && a.role === 'owner')
                ?? admins.find(a => a.role === 'owner');
            if (owner) {
                owner.passwordHash = hashed;
                await saveAdmins(env, admins);
            } else {
                admins.push({
                    username: EMAIL_RE.test(ownerName) ? ownerName : identity.accEmail,
                    passwordHash: hashed, role: 'owner', createdAt: Date.now()
                });
                await saveAdmins(env, admins);
            }
        }
        return respond(true, 200,
            firstRun ? 'Password set successfully. Please log in with your email and password.'
                : 'Password changed successfully. Please log in again.',
            null, { 'Set-Cookie': CLEAR_COOKIE, 'Content-Type': 'text/plain' });
    } catch {
        const code = stage === 'hash' ? 'ERR_HASH'
            : stage.startsWith('kv-write') ? 'ERR_KV_WRITE' : 'ERR_SETUP';
        console.error(`reset-password failed stage=${stage} code=${code}`);
        return respond(false, 500, `Could not save password (${code}). Please try again.`, { code });
    }
}

