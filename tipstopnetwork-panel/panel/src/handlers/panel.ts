import { PanelSettings, TelegramBot } from '#types/settings';
import { deletePagesProject } from '@api/pages';
import { getUsage } from '@api/usage';
import { fetchWarpAccounts } from '@api/warp';
import { deleteWorker } from '@api/workers';
import { resetPassword, logout, authenticate, getSession } from '@auth';
import { handleAdmins, handleUsers } from './users';
import { getAdmins } from '@users';
import { handleCommercialPanel } from './commercial';
import { decompressGzipBase64, respond, HttpStatus, safeError } from '@common';
import { getDataset, updateDataset } from '@kv';
import { updateMainSettings } from '@main';
import {
    appendLog,
    handleClearLogs,
    handleClientLog,
    handleGetLogs,
    redact,
    requireOwner
} from './logs';
import { handleUpdateCheck, handleUpdatePanel } from './update';
import { getGlobals, getMainSettings, subscriptions, clients } from '@settings';
import { validateSettings } from '@validators';
import { fallback } from './utils';
import { setTelegramBot } from '@api/telegram';
import { getLiveConnections } from './monitoring';

export async function handlePanel(request: Request, env: Env): Promise<Response> {
    const { pathname } = getGlobals();
    const parts = pathname.split('/');
    const path = parts.slice(2).join('/');

    if (path === 'panel/users' || path.startsWith('panel/users/')) {
        return handleUsers(request, env, path.slice('panel/users'.length).replace(/^\//, ''));
    }
    if (path === 'panel/api-key' || path === 'panel/plans' || path === 'panel/backup') {
        return handleCommercialPanel(request, env, path.slice('panel/'.length));
    }
    if (path === 'panel/admins' || path.startsWith('panel/admins/')) {
        return handleAdmins(request, env, path.slice('panel/admins'.length).replace(/^\//, ''));
    }

    switch (path) {
        case 'panel':
            return renderPanel(request, env);

        case 'panel/settings':
            return getPanelSettings(request, env);

        case 'panel/update-settings':
            return updatePanelSettings(request, env);

        case 'panel/reset-settings':
            return resetPanelSettings(request, env);

        case 'panel/reset-password':
            return resetPassword(request, env);

        case 'panel/my-ip':
            return getMyIP(request);

        case 'panel/update-warp':
            return updateWarpConfigs(request, env);

        case 'panel/update-check':
            return handleUpdateCheck(request, env);

        case 'panel/update-panel':
            return handleUpdatePanel(request, env);

        case 'panel/logs':
            return handleGetLogs(request, env);

        case 'panel/logs/clear':
            return handleClearLogs(request, env);

        case 'panel/logs/client':
            return handleClientLog(request, env);

        case 'panel/delete-panel':
            return deletePanel(request, env);

        case 'panel/usage':
            return getUsage(request, env);

        case 'panel/live-connections':
            return getLiveConnectionsPanel(request, env);

        case 'panel/logout':
            return logout();

        default:
            return fallback(request);
    }
}

async function getLiveConnectionsPanel(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'GET') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    }
    /* Authenticated panel owner only: client IPs are never exposed on
       subscription or any public route. */
    const denied = await requireOwner(request, env);
    if (denied) return denied;
    const data = await getLiveConnections(env);
    return respond(true, HttpStatus.OK, undefined, data, {
        'Content-Type': 'application/json',
        'Cache-Control': 'no-store, no-cache, must-revalidate, max-age=0',
        'Pragma': 'no-cache',
        'Expires': '0'
    });
}

let cachedPanelHtml: string | null = null;
async function renderPanel(request: Request, env: Env): Promise<Response> {
    const pwd = await env.kv.get('pwd').catch(() => null);
    if (pwd) {
        const auth = await authenticate(request, env);
        if (!auth) {
            const url = new URL('./login', request.url);
            return Response.redirect(url, 302);
        }
    }

    if (!cachedPanelHtml) {
        const str = await decompressGzipBase64((await import('ttn:panel-html')).PANEL_HTML_CONTENT);
        cachedPanelHtml = str;
    }
    const html = cachedPanelHtml;

    return new Response(html, {
        headers: {
            'Content-Type': 'text/html; charset=utf-8',
            'Cache-Control': 'no-store',
            'X-Content-Type-Options': 'nosniff',
            'X-Frame-Options': 'DENY',
            'Referrer-Policy': 'no-referrer',
            'Content-Security-Policy': "frame-ancestors 'none'; base-uri 'self'; object-src 'none'"
        }
    });
}

async function deletePanel(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'POST') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    }

    try {
        const denied = await requireOwner(request, env);
        if (denied) return denied;

        const { deployType, apiToken } = getGlobals();
        if (!apiToken) throw new Error('Delete this Worker from the Cloudflare dashboard in this install mode.');
        if (deployType === 'pages') {
            await deletePagesProject();
        } else {
            await deleteWorker();
        }

        return respond(true, HttpStatus.OK);
    } catch (error) {
        return respond(
            false,
            HttpStatus.INTERNAL_SERVER_ERROR,
            `Error occurred while deleting panel: ${safeError(error)}`
        );
    }
}

async function getPanelSettings(request: Request, env: Env): Promise<Response> {
    // First-run Set Password is offered only on a truly fresh install
    // (no password AND no admin records), matching resetPassword.
    let isPassSet = false;
    try {
        isPassSet = Boolean(await env.kv.get('pwd'))
            || (await getAdmins(env).catch(() => [])).length > 0;
        const auth = await authenticate(request, env);
        if (!auth) {
            return respond(false, HttpStatus.UNAUTHORIZED, 'Unauthorized or expired session.', { isPassSet });
        }

        const { settings: kvSettings, telegramBot } = await getDataset(env);
        const mainSettings = getMainSettings();
        const session = await getSession(request, env);
        const role = session?.role ?? 'owner';
        const proxySettings = { ...kvSettings, ...mainSettings };
        if (role !== 'owner') {
            // Managers never receive the legacy main credentials.
            (proxySettings as any).vlUUID = '';
            (proxySettings as any).trPass = '';
        }
        const data = {
            proxySettings,
            telegramSettings: role === 'owner' ? telegramBot : { telegramBotToken: '', telegramUserId: '' },
            subscriptions,
            clients,
            isPassSet,
            role,
            username: session?.username ?? ''
        };

        return respond(true, HttpStatus.OK, undefined, data, {
            'Content-Type': 'application/json',
            'Cache-Control': 'no-store, no-cache, must-revalidate, max-age=0',
            'Pragma': 'no-cache',
            'Expires': '0'
        });
    } catch (error) {
        console.log(error);
        await appendLog(env, 'error', `Fetching settings failed: ${safeError(error)}`);
        return respond(
            false,
            HttpStatus.INTERNAL_SERVER_ERROR,
            `Error occurred while fetching settings: ${redact(safeError(error))}`
        );
    }
}

async function updatePanelSettings(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'PUT') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');
    }

    try {
        const denied = await requireOwner(request, env);
        if (denied) return denied;

        const newSettings: PanelSettings = await request.json();
        const errors = validateSettings(newSettings);
        if (errors) {
            await appendLog(env, 'warn', 'Settings update rejected: validation error.');
            return respond(false, HttpStatus.BAD_REQUEST, 'Validation Error', errors);
        }

        await Promise.all([
            updateDataset(env, newSettings),
            updateMainSettings(newSettings, env)
        ]);

        const { securePath } = getGlobals();
        if (newSettings.securePath !== securePath) {
            const bot: TelegramBot | null = await env.kv.get('telegramBot', { type: 'json' });
            if (bot) {
                await setTelegramBot(newSettings.securePath, bot.telegramBotToken);
            }
        }

        await appendLog(env, 'info', 'Panel settings updated by owner.');
        return respond(true, HttpStatus.OK, '');
    } catch (error) {
        console.log(error);
        await appendLog(env, 'error', `Settings update failed: ${safeError(error)}`);
        return respond(false, HttpStatus.INTERNAL_SERVER_ERROR, redact(safeError(error)));
    }
}

async function resetPanelSettings(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'POST') {
        return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed!');
    }

    try {
        const denied = await requireOwner(request, env);
        if (denied) return denied;

        const [kvSettings, mainSettings] = await Promise.all([
            updateDataset(env),
            updateMainSettings(null, env)
        ]);

        await appendLog(env, 'warn', 'Panel settings reset to defaults by owner.');
        return respond(true, HttpStatus.OK, '', { ...kvSettings, ...mainSettings });
    } catch (error) {
        console.log(error);
        await appendLog(env, 'error', `Settings reset failed: ${safeError(error)}`);
        return respond(
            false,
            HttpStatus.INTERNAL_SERVER_ERROR,
            `Error occurred while resetting settings: ${redact(safeError(error))}`
        );
    }
}

async function getMyIP(request: Request): Promise<Response> {
    const ip = await request.text();

    try {
        const response = await fetch(`http://ip-api.com/json/${ip}?nocache=${Date.now()}`);
        const geoLocation = await response.json();
        return respond(true, HttpStatus.OK, '', geoLocation);
    } catch (error) {
        console.error('Error fetching IP address:', error);
        return respond(
            false,
            HttpStatus.INTERNAL_SERVER_ERROR,
            `Error fetching IP address: ${safeError(error)}`
        )
    }
}

async function updateWarpConfigs(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'POST') return respond(false, HttpStatus.METHOD_NOT_ALLOWED, 'Method not allowed.');

    try {
        const denied = await requireOwner(request, env);
        if (denied) return denied;

        const warpAccounts = await fetchWarpAccounts(env);
        if (warpAccounts.length < 2) {
            return respond(
                false,
                HttpStatus.SERVICE_UNAVAILABLE,
                'Failed to register WARP accounts. Please try again later.'
            );
        }
        return respond(true, HttpStatus.OK, 'Warp configs updated successfully!');
    } catch (error) {
        console.log(error);
        return respond(
            false,
            HttpStatus.INTERNAL_SERVER_ERROR,
            `An error occurred while updating Warp configs: ${safeError(error)}`
        );
    }
}