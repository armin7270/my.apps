import { getSession, hashPassword, MIN_PASSWORD_LENGTH } from '@auth';
import { HttpStatus, respond, safeError } from '@common';
import {
    AdminRole,
    getAdmins,
    getPlans,
    getUsers,
    newPanelUser,
    PanelUser,
    randomToken,
    saveAdmins,
    saveUsers
} from '@users';

// Users + admins CRUD (v0.6-v0.8). Role enforcement is server-side:
// managers may manage users (create/renew/edit/delete) but cannot touch
// panel settings, passwords or other admins.

const GB = 1024 * 1024 * 1024;

function publicUser(user: PanelUser) {
    return { ...user };
}

export async function handleUsers(request: Request, env: Env, rest: string): Promise<Response> {
    const session = await getSession(request, env);
    if (!session) return respond(false, HttpStatus.UNAUTHORIZED, 'Unauthorized or expired session.');

    try {
        const users = await getUsers(env);

        if (rest === '' && request.method === 'GET') {
            return respond(true, HttpStatus.OK, undefined, { users: users.map(publicUser) });
        }

        if (rest === '' && request.method === 'POST') {
            const data = await request.json().catch(() => null) as any;
            const name = typeof data?.name === 'string' ? data.name.trim() : '';
            if (!name) return respond(false, HttpStatus.BAD_REQUEST, 'User name is required.');
            // Plan preset (v1.0): fills days/quota unless explicitly overridden.
            let planDays: number | null = null;
            let planQuotaGB: number | null = null;
            if (typeof data?.plan === 'string' && data.plan) {
                const preset = (await getPlans(env)).find(p => p.id === data.plan);
                if (!preset) return respond(false, HttpStatus.BAD_REQUEST, `Unknown plan: ${data.plan}`);
                planDays = preset.days;
                planQuotaGB = preset.quotaGB;
            }
            const quotaGB = typeof data?.quotaGB === 'number' ? data.quotaGB : planQuotaGB;
            const user = newPanelUser({
                name,
                days: typeof data?.days === 'number' ? data.days : planDays,
                expiresAt: typeof data?.expiresAt === 'number' ? data.expiresAt : null,
                quotaBytes: quotaGB !== null && quotaGB > 0
                    ? Math.round(quotaGB * GB) : null,
                note: typeof data?.note === 'string' ? data.note : ''
            });
            users.push(user);
            await saveUsers(env, users);
            return respond(true, HttpStatus.OK, 'User created.', { user: publicUser(user) });
        }

        const id = decodeURIComponent(rest);
        const index = users.findIndex(u => u.id === id);
        if (index === -1) return respond(false, HttpStatus.NOT_FOUND, 'User not found.');
        const user = users[index];

        if (request.method === 'PUT') {
            const data = await request.json().catch(() => null) as any;
            if (typeof data?.name === 'string' && data.name.trim()) user.name = data.name.trim();
            if (typeof data?.enabled === 'boolean') user.enabled = data.enabled;
            if (typeof data?.note === 'string') user.note = data.note;
            if (data?.expiresAt === null) user.expiresAt = null;
            else if (typeof data?.expiresAt === 'number' && data.expiresAt > 0) user.expiresAt = data.expiresAt;
            else if (typeof data?.days === 'number' && data.days > 0) {
                user.expiresAt = Date.now() + data.days * 24 * 60 * 60 * 1000;
            }
            if (typeof data?.renewDays === 'number' && data.renewDays > 0) {
                const base = user.expiresAt && user.expiresAt > Date.now() ? user.expiresAt : Date.now();
                user.expiresAt = base + data.renewDays * 24 * 60 * 60 * 1000;
                user.enabled = true;
            }
            if (data?.quotaGB === null) user.quotaBytes = null;
            else if (typeof data?.quotaGB === 'number') {
                user.quotaBytes = data.quotaGB > 0 ? Math.round(data.quotaGB * GB) : null;
            }
            if (data?.resetUsage === true) user.usedBytes = 0;
            if (data?.regenerate === true) {
                user.uuid = crypto.randomUUID();
                user.trojanPassword = randomToken(12);
                user.subToken = randomToken(18);
            }
            users[index] = user;
            await saveUsers(env, users);
            return respond(true, HttpStatus.OK, 'User updated.', { user: publicUser(user) });
        }

        if (request.method === 'DELETE') {
            users.splice(index, 1);
            await saveUsers(env, users);
            return respond(true, HttpStatus.OK, 'User deleted.');
        }

        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    } catch (error) {
        return respond(false, HttpStatus.INTERNAL_SERVER_ERROR, safeError(error));
    }
}

export async function handleAdmins(request: Request, env: Env, rest: string): Promise<Response> {
    const session = await getSession(request, env);
    if (!session) return respond(false, HttpStatus.UNAUTHORIZED, 'Unauthorized or expired session.');
    if (session.role !== 'owner') {
        return respond(false, HttpStatus.FORBIDDEN, 'Only the panel owner can manage admins.');
    }

    try {
        const admins = await getAdmins(env);
        const list = () => admins.map(a => ({
            username: a.username, role: a.role, createdAt: a.createdAt
        }));

        if (rest === '' && request.method === 'GET') {
            return respond(true, HttpStatus.OK, undefined, { admins: list() });
        }

        if (rest === '' && request.method === 'POST') {
            const data = await request.json().catch(() => null) as any;
            const username = typeof data?.username === 'string' ? data.username.trim().toLowerCase() : '';
            const password = typeof data?.password === 'string' ? data.password : '';
            const role: AdminRole = data?.role === 'owner' ? 'owner' : 'manager';
            if (!username) return respond(false, HttpStatus.BAD_REQUEST, 'Username is required.');
            if (password.length < MIN_PASSWORD_LENGTH) {
                return respond(false, HttpStatus.BAD_REQUEST,
                    `Password must be at least ${MIN_PASSWORD_LENGTH} characters long.`);
            }
            if (admins.some(a => a.username.toLowerCase() === username)) {
                return respond(false, HttpStatus.BAD_REQUEST, 'This username already exists.');
            }
            admins.push({
                username,
                passwordHash: await hashPassword(password),
                role,
                createdAt: Date.now()
            });
            await saveAdmins(env, admins);
            return respond(true, HttpStatus.OK, 'Admin created.', { admins: list() });
        }

        const username = decodeURIComponent(rest).toLowerCase();
        const index = admins.findIndex(a => a.username.toLowerCase() === username);
        if (index === -1) return respond(false, HttpStatus.NOT_FOUND, 'Admin not found.');
        const admin = admins[index];
        const owners = admins.filter(a => a.role === 'owner').length;

        if (request.method === 'PUT') {
            const data = await request.json().catch(() => null) as any;
            if (typeof data?.password === 'string' && data.password) {
                if (data.password.length < MIN_PASSWORD_LENGTH) {
                    return respond(false, HttpStatus.BAD_REQUEST,
                        `Password must be at least ${MIN_PASSWORD_LENGTH} characters long.`);
                }
                admin.passwordHash = await hashPassword(data.password);
            }
            if (data?.role === 'owner' || data?.role === 'manager') {
                if (admin.role === 'owner' && data.role === 'manager' && owners <= 1) {
                    return respond(false, HttpStatus.BAD_REQUEST, 'The last owner cannot be demoted.');
                }
                admin.role = data.role;
            }
            admins[index] = admin;
            await saveAdmins(env, admins);
            return respond(true, HttpStatus.OK, 'Admin updated.', { admins: list() });
        }

        if (request.method === 'DELETE') {
            if (admin.username.toLowerCase() === session.username.toLowerCase()) {
                return respond(false, HttpStatus.BAD_REQUEST, 'You cannot delete your own admin account.');
            }
            if (admin.role === 'owner' && owners <= 1) {
                return respond(false, HttpStatus.BAD_REQUEST, 'The last owner cannot be deleted.');
            }
            admins.splice(index, 1);
            await saveAdmins(env, admins);
            return respond(true, HttpStatus.OK, 'Admin deleted.', { admins: list() });
        }

        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    } catch (error) {
        return respond(false, HttpStatus.INTERNAL_SERVER_ERROR, safeError(error));
    }
}
