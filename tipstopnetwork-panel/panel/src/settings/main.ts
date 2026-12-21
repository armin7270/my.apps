import { EmbededSettings, MainSettings, PanelSettings } from '#types/settings';
import { deployPages, getPagesDomains, setPagesDomain } from '@api/pages';
import { deployWorkersSplit, getWorkerDomains, setWorkerDomain } from '@api/workers';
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
        const { deployType } = getSettings();
        if (deployType === 'pages') {
            await deployPages(await fetchPanelSingle());
        } else {
            await deployWorkersSplit(await buildScript(false, settings));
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

export interface PanelModule { name: string; content: string }
export const PANEL_BUNDLES = ['main', 'panel-app', 'page-app', 'sub-app', 'ws-app', 'misc-app'] as const;
export type PanelBundles = Record<string, PanelModule[]>;
const MODULES_BASE = 'https://raw.githubusercontent.com/armin7270/my.apps/main/tipstopnetwork-panel/deploy/';
export async function fetchPanelBundles(): Promise<PanelBundles> {
    const bundles: PanelBundles = {};
    for (const bundle of PANEL_BUNDLES) {
        const manifestRes = await fetch(MODULES_BASE + bundle + '/modules.json', {
            headers: { 'Cache-Control': 'no-cache' }
        });
        if (!manifestRes.ok) throw new Error(`Panel ${bundle} manifest failed (HTTP ${manifestRes.status})`);
        const manifest = await manifestRes.json() as { main: string; modules: string[] };
        const modules: PanelModule[] = [];
        for (const name of manifest.modules) {
            const res = await fetch(MODULES_BASE + bundle + '/' + name, { headers: { 'Cache-Control': 'no-cache' } });
            if (!res.ok) throw new Error(`Panel module ${bundle}/${name} download failed (HTTP ${res.status})`);
            modules.push({ name, content: await res.text() });
        }
        bundles[bundle] = modules;
    }
    return bundles;
}
export async function fetchPanelSingle(): Promise<string> {
    const res = await fetch(MODULES_BASE + 'worker-single.js', {
        headers: { 'Cache-Control': 'no-cache' }
    });
    if (!res.ok) throw new Error(`Panel bundle download failed (HTTP ${res.status})`);
    const script = await res.text();
    if (script.length < 100000) throw new Error('Panel bundle download was invalid');
    return script;
}
export async function buildScript(upgradePanel: boolean, settings?: MainSettings): Promise<PanelBundles> {
    if (!settings) {
        settings = getSettings();
    }
    const { accID, accEmail, apiToken, mainDomain } = getGlobals();
    const embededSettings = {
        accID, accEmail, apiToken,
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
    const prefix = `Object.assign(globalThis, ${JSON.stringify({ EMBEDED_SETTINGS: embededSettings })});\n`;
    const bundles = await fetchPanelBundles();
    for (const bundle of PANEL_BUNDLES) {
        bundles[bundle] = bundles[bundle].map(m => m.name === 'worker.js'
            ? { ...m, content: prefix + m.content } : m);
    }
    return bundles;
}
