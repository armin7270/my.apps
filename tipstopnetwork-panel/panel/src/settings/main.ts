import { EmbededSettings, MainSettings, PanelSettings } from '#types/settings';
import { deployPages, getPagesDomains, setPagesDomain } from '@api/pages';
import { deployWorkers, getWorkerDomains, setWorkerDomain } from '@api/workers';
import { getGlobals, getMainSettings, getSettings } from '@settings';
import { createCNAME, listZones } from '@api/dns';
import { decompressGzipBase64, safeError } from '@common';

export async function updateMainSettings(newSettings: PanelSettings | null, env?: Env): Promise<Partial<EmbededSettings>> {
    const { accID, accEmail, apiToken, mainDomain, vlUUID, trPass, securePath } = getGlobals();
    const settings: EmbededSettings = {
        accID,
        accEmail,
        apiToken,
        vlUUID: newSettings ? newSettings.vlUUID : vlUUID,
        trPass: newSettings ? newSettings.trPass : trPass,
        securePath: newSettings ? newSettings.securePath : securePath,
        proxyIpMode: newSettings ? newSettings.proxyIpMode : 'proxyip',
        proxyIPs: newSettings ? newSettings.proxyIPs : [],
        prefixes: newSettings ? newSettings.prefixes : [],
        mainDomain,
        fallback: newSettings ? newSettings.fallback : '',
        dohUrl: newSettings ? newSettings.dohUrl : ''
    };

    if (newSettings) {
        const same = compareMainSettings(settings);
        if (same) return {};
    }

    // Env mode (no embedded API token): persist main settings in KV;
    // init() reads them back on every request. No self-redeploy needed.
    if (!apiToken) {
        if (!env) throw new Error('KV binding is required to save main settings.');
        const { accID: _a, accEmail: _e, apiToken: _t, mainDomain: _m, ...stored } = settings;
        if (newSettings) {
            await env.kv.put('mainSettings', JSON.stringify(stored));
        } else {
            await env.kv.delete('mainSettings');
        }
        return settings;
    }

    try {
        const script = await buildScript(false, settings);
        const { deployType } = getSettings();

        if (deployType === 'pages') {
            await deployPages(script);
        } else {
            await deployWorkers(script);
        }

        return settings;
    } catch (error) {
        throw new Error(`An error occurred while updating Env vars: ${safeError(error)}`);
    }
}

function compareMainSettings(settings: MainSettings): boolean {
    const mainSettings = getMainSettings();
    const keys = Object.keys(mainSettings) as Array<keyof MainSettings>;

    return keys.every(key => {
        const envValue = mainSettings[key];
        const settingValue = settings[key];
        if (Array.isArray(envValue) && Array.isArray(settingValue)) {
            return envValue.join(',') === settingValue.join(',');
        }

        return envValue === settingValue;
    });
}

export async function setCustomDomain(customDomain: string) {
    if (!customDomain) return;
    if (!getGlobals().apiToken) {
        throw new Error('Custom domain must be added manually in Cloudflare dashboard (Worker > Settings > Domains & Routes) in this install mode.');
    }
    const { deployType } = getGlobals();

    try {
        const tld = customDomain.split('.').slice(-2).join('.');
        const dnsZones = await listZones();
        const zone = dnsZones?.find((z: any) => z.name === tld);
        if (!zone) throw new Error(`Specified domain ${tld} is not registered on your Cloudflare account.`);
        const zoneID = zone.id;
        const customDomains = deployType === 'workers'
            ? await getWorkerDomains()
            : await getPagesDomains();

        if (customDomains.includes(customDomain)) {
            throw new Error(`Custom domain '${customDomain}' is already added to ${deployType}.`);
        }

        if (deployType === 'pages') {
            await setPagesDomain(customDomain);
            await createCNAME(zoneID, customDomain);
        } else {
            await setWorkerDomain(customDomain);
        }

        return customDomain;
    } catch (error) {
        throw new Error(`Failed to set Custom Domain: ${safeError(error)}`);
    }
}

export async function buildScript(upgradePanel: boolean, settings?: MainSettings): Promise<string> {
    let script = '';

    // TipsTopNetwork: upstream (BPB) auto-update channel is DISABLED.
    // The panel only ever re-deploys its own embedded source, so no
    // external release can overwrite this panel. Updates ship through
    // the TipsTopNetwork Installer Wizard file.
    if (!settings) {
        settings = getSettings();
    }
    script = await decompressGzipBase64(SOURCE_CONTENT);

    const { accID, accEmail, apiToken, mainDomain } = getGlobals();
    const embededSettings = {
        accID,
        accEmail,
        apiToken,
        vlUUID: settings.vlUUID,
        trPass: settings.trPass,
        securePath: settings.securePath,
        proxyIpMode: settings.proxyIpMode,
        proxyIPs: settings.proxyIPs,
        prefixes: settings.prefixes,
        fallback: settings.fallback,
        dohUrl: settings.dohUrl,
        mainDomain
    };

    const embededContents = {
        SOURCE_CONTENT,
        PANEL_HTML_CONTENT,
        LOGIN_HTML_CONTENT,
        ERROR_HTML_CONTENT,
        PROXY_IP_HTML_CONTENT,
        ICON_CONTENT
    };

    // Always embed the full contents: the script is our own embedded
    // source (see above), never an upstream download.
    const embeded = { ...embededContents, EMBEDED_SETTINGS: embededSettings };

    const buildTimestamp = new Date().toISOString();
    const worker = [
        `// Build: ${buildTimestamp}`,
        '// @ts-nocheck',
        `Object.assign(globalThis, ${JSON.stringify(embeded)});${script}`
    ].join('\n');

    return worker;
}
