import { createHash } from 'node:crypto';

// --- Panel users + admins (TipsTopNetwork v0.6+) ---------------------------
// Stored in KV as JSON arrays:
//   'users'  -> PanelUser[]   (proxy customers: own UUID/Trojan password,
//                              own subscription token, expiry, quota)
//   'admins' -> PanelAdmin[]  (panel logins with owner/manager roles)
// The legacy main UUID/Trojan password and legacy single-password login
// keep working alongside these (backward compatible installs).

export interface PanelUser {
    id: string;
    name: string;
    uuid: string;
    trojanPassword: string;
    subToken: string;
    enabled: boolean;
    /** epoch ms, null = never expires */
    expiresAt: number | null;
    createdAt: number;
    note: string;
    /** bytes, null = unlimited (v0.8, approximate counting) */
    quotaBytes: number | null;
    usedBytes: number;
}

export type AdminRole = 'owner' | 'manager';

export interface PanelAdmin {
    username: string;
    passwordHash: string;
    role: AdminRole;
    createdAt: number;
}

export async function getUsers(env: Env): Promise<PanelUser[]> {
    const users = await env.kv.get('users', { type: 'json' }) as PanelUser[] | null;
    return Array.isArray(users) ? users : [];
}

export async function saveUsers(env: Env, users: PanelUser[]): Promise<void> {
    await env.kv.put('users', JSON.stringify(users));
}

export async function getAdmins(env: Env): Promise<PanelAdmin[]> {
    const admins = await env.kv.get('admins', { type: 'json' }) as PanelAdmin[] | null;
    return Array.isArray(admins) ? admins : [];
}

export async function saveAdmins(env: Env, admins: PanelAdmin[]): Promise<void> {
    await env.kv.put('admins', JSON.stringify(admins));
}

/** A user may connect only when enabled, not expired and under quota. */
export function isUserUsable(user: PanelUser, now = Date.now()): boolean {
    if (!user.enabled) return false;
    if (user.expiresAt !== null && user.expiresAt <= now) return false;
    if (user.quotaBytes !== null && user.usedBytes >= user.quotaBytes) return false;
    return true;
}

export function userBlockReason(user: PanelUser, now = Date.now()): string | null {
    if (!user.enabled) return 'disabled';
    if (user.expiresAt !== null && user.expiresAt <= now) return 'expired';
    if (user.quotaBytes !== null && user.usedBytes >= user.quotaBytes) return 'quota';
    return null;
}

export async function findUsableUserByUuid(env: Env, uuid: string): Promise<PanelUser | null> {
    const users = await getUsers(env);
    const user = users.find(u => u.uuid.toLowerCase() === uuid.toLowerCase());
    return user && isUserUsable(user) ? user : null;
}

export function trojanPasswordHash(password: string): string {
    return createHash('sha224').update(password).digest('hex');
}

export async function findUsableUserByTrojanHash(env: Env, hash: string): Promise<PanelUser | null> {
    const users = await getUsers(env);
    const user = users.find(u => trojanPasswordHash(u.trojanPassword) === hash);
    return user && isUserUsable(user) ? user : null;
}

export async function findUserBySubToken(env: Env, token: string): Promise<PanelUser | null> {
    if (!token) return null;
    const users = await getUsers(env);
    return users.find(u => u.subToken === token) ?? null;
}

export function randomToken(bytes = 18): string {
    const array = new Uint8Array(bytes);
    crypto.getRandomValues(array);
    return Array.from(array, b => b.toString(16).padStart(2, '0')).join('');
}

export function newPanelUser(input: {
    name: string;
    days?: number | null;
    expiresAt?: number | null;
    quotaBytes?: number | null;
    note?: string;
}): PanelUser {
    const now = Date.now();
    let expiresAt: number | null = null;
    if (typeof input.expiresAt === 'number' && input.expiresAt > 0) {
        expiresAt = input.expiresAt;
    } else if (typeof input.days === 'number' && input.days > 0) {
        expiresAt = now + input.days * 24 * 60 * 60 * 1000;
    }
    return {
        id: randomToken(8),
        name: input.name,
        uuid: crypto.randomUUID(),
        trojanPassword: randomToken(12),
        subToken: randomToken(18),
        enabled: true,
        expiresAt,
        createdAt: now,
        note: input.note ?? '',
        quotaBytes: input.quotaBytes ?? null,
        usedBytes: 0
    };
}

// --- Approximate per-user traffic counting (v0.8) --------------------------
// Bytes are accumulated in isolate memory and flushed to KV in batches
// (>= 1 MiB pending or >= 30 s since the last flush for that user), never
// per message. This is APPROXIMATE by design: pending bytes are lost if
// the isolate is evicted before a flush, and concurrent isolates can
// overwrite each other's increments. Good enough for large quotas
// (tens of GB), not byte-exact billing.
const pendingUsage = new Map<string, { bytes: number; lastFlush: number }>();
const FLUSH_BYTES = 1024 * 1024;
const FLUSH_MS = 30 * 1000;

export function addUserUsage(env: Env, userId: string, bytes: number): void {
    if (!bytes || bytes <= 0) return;
    const entry = pendingUsage.get(userId) ?? { bytes: 0, lastFlush: Date.now() };
    entry.bytes += bytes;
    pendingUsage.set(userId, entry);
    if (entry.bytes >= FLUSH_BYTES || Date.now() - entry.lastFlush >= FLUSH_MS) {
        void flushUserUsage(env, userId);
    }
}

export async function flushUserUsage(env: Env, userId: string): Promise<void> {
    const entry = pendingUsage.get(userId);
    if (!entry || entry.bytes <= 0) return;
    const bytes = entry.bytes;
    entry.bytes = 0;
    entry.lastFlush = Date.now();
    try {
        const users = await getUsers(env);
        const user = users.find(u => u.id === userId);
        if (!user) return;
        user.usedBytes += bytes;
        await saveUsers(env, users);
    } catch (error) {
        // Put the bytes back so a later flush can retry.
        entry.bytes += bytes;
        console.log('Usage flush failed:', error);
    }
}

// --- Plan presets (v1.0, commercial) ---------------------------------------
// KV 'plans' -> PlanPreset[]. The four preset ids are fixed; the owner may
// edit days/quotaGB (labels stay). Missing/invalid KV data falls back to
// the defaults below, field by field.
export interface PlanPreset {
    id: string;
    label: string;
    days: number;
    quotaGB: number;
}

export const DEFAULT_PLANS: PlanPreset[] = [
    { id: '1m', label: '۱ ماهه', days: 30, quotaGB: 50 },
    { id: '3m', label: '۳ ماهه', days: 90, quotaGB: 150 },
    { id: '6m', label: '۶ ماهه', days: 180, quotaGB: 300 },
    { id: '12m', label: '۱۲ ماهه', days: 365, quotaGB: 600 }
];

export function isValidPlanDays(days: unknown): days is number {
    return typeof days === 'number' && Number.isFinite(days) && days >= 1 && days <= 3650;
}

export function isValidQuotaGB(quotaGB: unknown): quotaGB is number {
    return typeof quotaGB === 'number' && Number.isFinite(quotaGB) && quotaGB >= 0;
}

/** Normalize arbitrary input into the four known presets, or null if invalid. */
export function normalizePlans(input: unknown): PlanPreset[] | null {
    if (!Array.isArray(input)) return null;
    const plans: PlanPreset[] = [];
    for (const preset of DEFAULT_PLANS) {
        const found = input.find((p: any) => p && p.id === preset.id);
        if (!found) return null;
        if (!isValidPlanDays(found.days) || !isValidQuotaGB(found.quotaGB)) return null;
        plans.push({
            id: preset.id,
            label: typeof found.label === 'string' && found.label.trim()
                ? found.label.trim().slice(0, 40) : preset.label,
            days: Math.round(found.days),
            quotaGB: found.quotaGB
        });
    }
    return plans;
}

export async function getPlans(env: Env): Promise<PlanPreset[]> {
    const stored = await env.kv.get('plans', { type: 'json' }).catch(() => null);
    return normalizePlans(stored) ?? DEFAULT_PLANS.map(p => ({ ...p }));
}

export async function savePlans(env: Env, plans: PlanPreset[]): Promise<void> {
    await env.kv.put('plans', JSON.stringify(plans));
}
