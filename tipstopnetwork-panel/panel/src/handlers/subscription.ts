import { getClNormalConfig, getClWarpConfig } from '@cores/clash/configs';
import { getURLConfigs } from '@cores/common';
import { getSbCustomConfig, getSbWarpConfig } from '@cores/sing-box/configs';
import { getXrCustomConfigs, getXrWarpConfigs } from '@cores/xray/configs';
import { setSettings, getGlobals, getKvSettings, getSharedSettings, getWarpAccounts, setCredentialOverride } from '@settings';
import { findUserBySubToken, userBlockReason } from '@users';
import { fallback } from './utils';
import { getWireguardConfigs } from '@cores/wireguard';
import { HttpStatus, respond } from '@common';
import { SharedSettings } from '#types/settings';

const subCache = new Map<string, { at: number; status: number; headers: [string, string][]; body: string }>();
export async function handleSubscriptions(request: Request, env: Env): Promise<Response> {
    // v1.1.2: cache generated subscriptions per isolate for 60s and
    // return JSON on error instead of an HTML 1101 page. Config
    // generation is the heaviest read path on the free CPU budget.
    const cacheKey = request.url;
    const cached = subCache.get(cacheKey);
    if (cached && Date.now() - cached.at < 60000) {
        return new Response(cached.body, { status: cached.status, headers: cached.headers });
    }
    try {
        const response = await handleSubscriptionsInner(request, env);
        if (response.status === 200) {
            const body = await response.clone().text();
            subCache.set(cacheKey, {
                at: Date.now(), status: response.status,
                headers: [...response.headers.entries()], body
            });
        }
        return response;
    } catch (error) {
        console.error('subscription failed code=ERR_SUB');
        return respond(false, HttpStatus.INTERNAL_SERVER_ERROR,
            'Subscription error (ERR_SUB). Please try again.', { code: 'ERR_SUB' });
    }
}
async function handleSubscriptionsInner(request: Request, env: Env): Promise<Response> {
    const { pathname, client: requestedClient, searchParams } = getGlobals();
    const path = pathname.split('/')[3];
    const client = requestedClient || 'xray';
    await setSettings(env, path === 'warp' || path === 'warp-pro');

    // Per-user subscription (v0.6): ?u=<subToken> emits only that user's
    // credentials; disabled/expired/over-quota users get 403. Legacy
    // links without ?u keep working with the main credentials.
    const subToken = searchParams.get('u');
    if (subToken) {
        const user = await findUserBySubToken(env, subToken);
        if (!user) {
            return respond(false, HttpStatus.NOT_FOUND, 'Subscription not found.');
        }
        const blocked = userBlockReason(user);
        if (blocked) {
            return respond(false, HttpStatus.FORBIDDEN, `Subscription ${blocked}. Please contact the panel owner.`);
        }
        setCredentialOverride({ vlUUID: user.uuid, trPass: user.trojanPassword });
    }

    switch (path) {
        case 'normal':
            switch (client) {
                case 'xray':
                    return getXrCustomConfigs(false);

                case 'sing-box':
                    return getSbCustomConfig(false);

                case 'clash':
                    return getClNormalConfig();

                default:
                    return unsupportedClient(path, client);
            }

        case 'raw':
            switch (client) {
                case 'xray':
                case 'sing-box':
                    return getURLConfigs();

                default:
                    return unsupportedClient(path, client);
            }

        case 'fragment':
            switch (client) {
                case 'xray':
                    return getXrCustomConfigs(true);

                case 'sing-box':
                    return getSbCustomConfig(true);

                default:
                    return unsupportedClient(path, client);
            }

        case 'warp':
            if (getWarpAccounts().length < 2) return warpUnavailable();
            switch (client) {
                case 'xray':
                    return getXrWarpConfigs(false, false);

                case 'sing-box':
                    return getSbWarpConfig();

                case 'clash':
                    return getClWarpConfig(false);

                case 'wireguard':
                    return getWireguardConfigs(false);

                default:
                    return unsupportedClient(path, client);
            }

        case 'warp-pro':
            if (getWarpAccounts().length < 2) return warpUnavailable();
            switch (client) {
                case 'xray':
                    return getXrWarpConfigs(true, false);

                case 'xray-knocker':
                    return getXrWarpConfigs(true, true);

                case 'clash':
                    return getClWarpConfig(true);

                case 'amnezia':
                    return getWireguardConfigs(true);

                default:
                    return unsupportedClient(path, client);
            }

        case 'share-settings':
            return shareSettings();

        default:
            return fallback(request);
    }
}

async function shareSettings() {
    const sharedSettings: SharedSettings = getSharedSettings();
    const body = btoa(JSON.stringify(sharedSettings));

    return new Response(body, {
        status: HttpStatus.OK,
        headers: {
            'Content-Type': 'text/plain; charset=utf-8',
            'Content-Disposition': `attachment; filename=${_project_SM_}-settings.dat`,
            // Same-origin only: no CORS allow-origin header, so
            // browsers block cross-origin reads of shared settings.
            'Access-Control-Allow-Methods': 'GET',
            'Cache-Control': 'no-store, no-cache, must-revalidate, max-age=0',
            'Pragma': 'no-cache',
            'Expires': '0'
        }
    });
}

function unsupportedClient(path: string, client: string): Response {
    return respond(false, HttpStatus.BAD_REQUEST, `Unsupported subscription client '${client}' for '${path}'. Use ?app=xray, ?app=sing-box or ?app=clash where supported.`);
}

function warpUnavailable(): Response {
    // No shared/public fallback WARP accounts exist anymore; until this
    // deployment registers its own pair, WARP subscriptions are 503
    // instead of crashing inside the core config builders.
    return respond(
        false,
        HttpStatus.SERVICE_UNAVAILABLE,
        'WARP accounts are not registered yet on this panel. Open the panel and use "Update WARP configs", then retry.'
    );
}
