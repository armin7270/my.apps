import { getDataset } from '@kv';
import {
    KvSettings,
    ReqSettings,
    EmbededSettings,
    MainSettings,
    WarpAccount,
    SharedSettings,
    Client,
    Subscription
} from '#types/settings';

Object.assign(globalThis, {
    _VL_: atob('dmxlc3M='),
    _VL_CAP_: atob('VkxFU1M='),
    _VM_: atob('dm1lc3M='),
    _VM_CAP_: atob('Vk1lc3M='),
    _TR_: atob('dHJvamFu'),
    _TR_CAP_: atob('VHJvamFu'),
    _SS_: atob('c2hhZG93c29ja3M='),
    _V2_: atob('djJyYXk='),
    _project_: 'TipsTopNetwork',
    _project_SM_: 'tipstopnetwork',
    _public_proxy_ip_: atob('YnBiLnlvdXNlZi5pc2VnYXJvLmNvbQ=='),
});


// Fresh wizard installs create the KV namespace seconds before the first
// panel request; KV reads can transiently throw while the namespace
// propagates. Retry briefly instead of crashing the panel (Error 1101),
// and fall back to an in-memory shim if the binding is missing entirely
// so the panel still opens instead of throwing on every request.
const memoryKvStore = new Map<string, string>();
function ensureKv(env: Env) {
    const raw: any = (env as any).kv;
    if (!raw || typeof raw.get !== 'function') {
        (env as any).kv = {
            get: async (key: string, opts?: any) => {
                const value = memoryKvStore.get(key);
                if (value === undefined) return null;
                return opts?.type === 'json' ? JSON.parse(value) : value;
            },
            put: async (key: string, value: string) => { memoryKvStore.set(key, value); },
            delete: async (key: string) => { memoryKvStore.delete(key); },
            list: async () => ({
                keys: [...memoryKvStore.keys()].map(name => ({ name })),
                list_complete: true,
                cacheStatus: null
            })
        };
        return;
    }
    if (raw.__ttnRetrying) return;
    const retry = async (fn: () => Promise<any>) => {
        let lastError: any;
        for (let attempt = 0; attempt < 4; attempt++) {
            try { return await fn(); }
            catch (error) {
                lastError = error;
                if (attempt < 3) await new Promise(r => setTimeout(r, 400 * (attempt + 1)));
            }
        }
        throw lastError;
    };
    (env as any).kv = {
        __ttnRetrying: true,
        get: (key: string, opts?: any) => retry(() => raw.get(key, opts)),
        put: (key: string, value: string, opts?: any) => retry(() => raw.put(key, value, opts)),
        delete: (key: string) => retry(() => raw.delete(key)),
        list: (opts?: any) => retry(() => raw.list(opts))
    };
}

let mainSettingsCache: { hostname: string; at: number; override: Partial<EmbededSettings> | null } | null = null;
export async function init(request: Request, env: Env) {
    ensureKv(env);
    credentialOverride = null;
    const { pathname, origin, searchParams, hostname } = new URL(request.url);
    const embedded = typeof EMBEDED_SETTINGS !== 'undefined' ? EMBEDED_SETTINGS : null;
    // Env mode (Deploy to Cloudflare / manual dashboard install, v0.9):
    // no API token is embedded; identity comes from Worker secrets
    // PANEL_EMAIL / SECURE_PATH / UUID / TR_PASS, and main-settings
    // changes are stored in KV instead of self-redeploying.
    const envMode = !embedded || Boolean(env.UUID || env.TR_PASS || env.SECURE_PATH);
    let base: EmbededSettings;
    if (envMode) {
        if (!env.UUID || !env.TR_PASS || !env.SECURE_PATH) {
            throw new Error('Panel secrets are missing: set PANEL_EMAIL, SECURE_PATH, UUID and TR_PASS in Worker Settings > Variables and Secrets.');
        }
        base = {
            accID: '',
            accEmail: (env.PANEL_EMAIL || 'admin').toLowerCase(),
            apiToken: '',
            vlUUID: env.UUID,
            trPass: env.TR_PASS,
            securePath: env.SECURE_PATH,
            proxyIpMode: 'proxyip',
            proxyIPs: [],
            prefixes: [],
            mainDomain: hostname,
            fallback: '',
            dohUrl: 'https://cloudflare-dns.com/dns-query'
        };
        try {
            // v1.1.2: cache the KV override per isolate for 30s; init()
            // runs on every request and free-plan CPU/KV budget is tight.
            const now = Date.now();
            let override: Partial<EmbededSettings> | null;
            if (mainSettingsCache && mainSettingsCache.hostname === hostname
                && now - mainSettingsCache.at < 30000) {
                override = mainSettingsCache.override;
            } else {
                override = await env.kv.get('mainSettings', { type: 'json' }) as Partial<EmbededSettings> | null;
                mainSettingsCache = { hostname, at: now, override };
            }
            if (override) {
                base = { ...base, ...override, accID: '', apiToken: '', accEmail: base.accEmail, mainDomain: hostname };
            }
        } catch { /* KV not bound yet: fall through, handlers will surface it */ }
    } else {
        base = embedded as EmbededSettings;
    }
    globalSettings = {
        accID: base.accID,
        accEmail: base.accEmail.toLowerCase(),
        apiToken: base.apiToken,
        vlUUID: base.vlUUID,
        trPass: base.trPass,
        securePath: base.securePath,
        proxyIpMode: base.proxyIpMode,
        proxyIPs: base.proxyIPs?.length ? base.proxyIPs : [_public_proxy_ip_],
        prefixes: base.prefixes?.length ? base.prefixes : [
            '[2a02:898:146:64::]',
            '[2602:fc59:b0:64::]',
            '[2602:fc59:11:64::]'
        ],
        mainDomain: base.mainDomain || hostname,
        fallback: base.fallback,
        dohUrl: base.dohUrl || 'https://cloudflare-dns.com/dns-query',
        deployType: env.CF_PAGES === '1' ? 'pages' : 'workers',
        httpPorts: [80, 8080, 2052, 2082, 2086, 2095, 8880],
        httpsPorts: [443, 8443, 2053, 2083, 2087, 2096],
        client: decodeURIComponent(searchParams.get('app') ?? ''),
        origin: origin,
        searchParams,
        pathname: decodeURIComponent(pathname),
        hostname: hostname
    };
}

export async function setSettings(env: Env, ensureWarp = false) {
    const dataset = await getDataset(env, ensureWarp);
    kvSettings = dataset.settings;
    warpAccounts = dataset.warpAccounts;
}

export const getGlobals = (): EmbededSettings & ReqSettings => globalSettings;
export const getWarpAccounts = (): WarpAccount[] => warpAccounts;
export const getKvSettings = (): KvSettings => kvSettings;
export function getMainSettings(): MainSettings {
    const { accID, accEmail, apiToken, mainDomain, deployType, httpPorts, httpsPorts, client, origin, searchParams, pathname, hostname, ...mainSettings } = globalSettings;
    return mainSettings;
}

export function getSharedSettings(): SharedSettings {
    const {
        remoteSettings,
        customDomain,
        panelVersion,
        ...proxySettings
    } = kvSettings;

    const {
        proxyIpMode,
        proxyIPs,
        prefixes,
        fallback,
        dohUrl
    } = globalSettings;

    return {
        ...proxySettings,
        proxyIpMode,
        proxyIPs,
        prefixes,
        fallback,
        dohUrl
    };
}

export const getSettings = () => ({
    ...kvSettings,
    ...globalSettings,
    ...(credentialOverride ?? {})
});

// Per-user subscription generation (v0.6): when a subscription request
// carries a user's subToken, config builders must emit THAT user's
// UUID/Trojan password instead of the legacy main credentials.
let credentialOverride: { vlUUID: string; trPass: string } | null = null;
export function setCredentialOverride(creds: { vlUUID: string; trPass: string } | null) {
    credentialOverride = creds;
}

let globalSettings: EmbededSettings & ReqSettings;
let warpAccounts: WarpAccount[] = [];

export const subscriptions: Subscription = {
    'normal': {
        label: 'Normal',
        categories: [
            { core: 'xray', clients: [`${_V2_}N(G)`, 'MahsaNG', 'Streisand'] },
            { core: 'sing-box', clients: ['sing-box', 'husi'] },
            { core: 'clash', clients: ['Clash Meta', 'Clash Verge', 'FlClash', 'Stash'] },
        ]
    },
    'fragment': {
        label: 'Fragment',
        categories: [
            { core: 'xray', clients: [`${_V2_}N(G)`, 'MahsaNG', 'Streisand'] },
            { core: 'sing-box', clients: ['sing-box', 'husi'] },
        ]
    },
    'raw': {
        label: 'Raw',
        categories: [
            { core: 'xray', clients: [`${_V2_}N(G)`, 'MahsaNG', 'Shadowrocket', 'Streisand', 'PassWall'] },
            { core: 'sing-box', clients: ['husi', 'NekoBox', 'Hiddify', 'Karing'] },
        ]
    },
    'warp': {
        label: 'Warp',
        categories: [
            { core: 'xray', clients: [`${_V2_}N(G)`, 'Streisand'] },
            { core: 'sing-box', clients: ['sing-box', 'husi'] },
            { core: 'clash', clients: ['Clash Meta', 'Clash Verge', 'FlClash', 'Stash'] },
            { core: 'wireguard', clients: ['Wireguard'] },
        ]
    },
    'warp-pro': {
        label: 'Warp Pro',
        categories: [
            { core: 'xray', clients: [`${_V2_}N(G)`, 'Streisand'] },
            { core: 'xray-knocker', clients: ['MahsaNG', 'v2rayN-PRO'] },
            { core: 'clash', clients: ['Clash Meta', 'Clash Verge', 'FlClash', 'Stash'] },
            { core: 'amnezia', clients: ['Amnezia', 'WG Tunnel'] },
        ]
    }
};

export const clients: Client[] = [
    { name: `${_V2_}NG`, minVer: '2.2.3', source: 'Github', b64Url: 'aHR0cHM6Ly9naXRodWIuY29tLzJkdXN0L3YycmF5TkcvcmVsZWFzZXMvbGF0ZXN0' },
    { name: `${_V2_}N`, minVer: '7.22.5', source: 'Github', b64Url: 'aHR0cHM6Ly9naXRodWIuY29tLzJkdXN0L3YycmF5Ti9yZWxlYXNlcy9sYXRlc3Q=' },
    { name: 'MahsaNG', minVer: '17', source: 'Google Play', b64Url: 'aHR0cHM6Ly9wbGF5Lmdvb2dsZS5jb20vc3RvcmUvYXBwcy9kZXRhaWxzP2lkPWNvbS5NYWhzYU5ldC5NYWhzYU5HJmhsPWVu' },
    { name: 'Streisand', minVer: '1.6.71', source: 'App Store', b64Url: 'aHR0cHM6Ly9hcHBzLmFwcGxlLmNvbS91cy9hcHAvc3RyZWlzYW5kL2lkNjQ1MDUzNDA2NA==' },
    { name: 'sing-box', minVer: '1.12.0', source: 'Github', b64Url: 'aHR0cHM6Ly9naXRodWIuY29tL1NhZ2VyTmV0L3NpbmctYm94L3JlbGVhc2VzL2xhdGVzdA==' },
    { name: 'husi', minVer: '1.3.2', source: 'Codeberg', b64Url: 'aHR0cHM6Ly9jb2RlYmVyZy5vcmcveGNoYWNoYTIwLXBvbHkxMzA1L2h1c2kvcmVsZWFzZXMvbGF0ZXN0' },
    { name: 'NekoBox', minVer: '1.3.2', source: 'Github', b64Url: 'aHR0cHM6Ly9naXRodWIuY29tL01hdHN1cmlkYXlvL05la29Cb3hGb3JBbmRyb2lkL3JlbGVhc2VzL2xhdGVzdA==' },
    { name: 'Clash Meta', minVer: '2.11.31', source: 'Github', b64Url: 'aHR0cHM6Ly9naXRodWIuY29tL01ldGFDdWJlWC9DbGFzaE1ldGFGb3JBbmRyb2lkL3JlbGVhc2VzL2xhdGVzdA==' },
    { name: 'Clash verge rev', minVer: '2.5.1', source: 'Github', b64Url: 'aHR0cHM6Ly9naXRodWIuY29tL2NsYXNoLXZlcmdlLXJldi9jbGFzaC12ZXJnZS1yZXYvcmVsZWFzZXMvbGF0ZXN0' },
    { name: 'FlClash', minVer: '0.8.94', source: 'Github', b64Url: 'aHR0cHM6Ly9naXRodWIuY29tL2NoZW4wODIwOS9GbENsYXNoL3JlbGVhc2VzL2xhdGVzdA==' },
    { name: 'Stash', minVer: '3.4.1', source: 'App Store', b64Url: 'aHR0cHM6Ly9hcHBzLmFwcGxlLmNvbS91cy9hcHAvc3Rhc2gtcnVsZS1iYXNlZC1wcm94eS9pZDE1OTYwNjMzNDk=' },
    { name: 'Amnezia', minVer: '4.8.21.0', source: 'Github', b64Url: 'aHR0cHM6Ly9naXRodWIuY29tL2FtbmV6aWEtdnBuL2FtbmV6aWEtY2xpZW50L3JlbGVhc2VzL2xhdGVzdA==' },
    { name: 'Wireguard', minVer: 'Stable', source: 'Official Website', b64Url: 'aHR0cHM6Ly93d3cud2lyZWd1YXJkLmNvbS9pbnN0YWxsLw==' },
    { name: 'WG Tunnel', minVer: '5.1.0', source: 'Github', b64Url: 'aHR0cHM6Ly9naXRodWIuY29tL3dndHVubmVsL2FuZHJvaWQvcmVsZWFzZXMvbGF0ZXN0' },
];

let kvSettings: KvSettings = {
    localDNS: '8.8.8.8',
    antiSanctionDNS: '178.22.122.100',
    fakeDNS: false,
    enableIPv6: false,
    allowLANConnection: false,
    logLevel: 'warning',
    customDomain: '',
    protocols: `${_VL_},${_TR_}`,
    remoteDNS: 'https://8.8.8.8/dns-query',
    remoteDnsHost: {
        isDomain: false,
        host: '8.8.8.8',
        ipv4: [],
        ipv6: []
    },
    upstreamProxy: '',
    upstreamParams: {
        upstreamServer: '',
        upstreamPort: 0
    },
    chainProxy: '',
    chainProxyParams: {},
    cleanIPs: ['www.speedtest.net'],
    cleanScanMode: 'auto',
    cleanScanCountry: 'DE',
    cleanScanLastAt: 0,
    cleanScanAutoApply: true,
    cleanScanAppliedAt: 0,
    cleanScanCountries: ['AUTO'],
    cleanCountryIPs: {},
    ports: [443],
    fingerprint: 'chrome',
    bestPingInterval: 30,
    enableTFO: false,
    enableECH: false,
    echServerName: '',
    customCdnAddrs: [],
    customCdnHost: '',
    customCdnSni: '',
    fragmentMode: 'custom',
    fragmentPackets: 'tlshello',
    fragmentLengthMin: 100,
    fragmentLengthMax: 200,
    fragmentDelayMin: 1,
    fragmentDelayMax: 1,
    fragmentMaxSplitMin: 0,
    fragmentMaxSplitMax: 0,
    customSubs: [],
    customConfigs: [],
    warpRemoteDNS: '1.1.1.1',
    warpEndpoints: ['engage.cloudflareclient.com:2408'],
    warpBestPingInterval: 30,
    warpReservedBytes: true,
    xrayUdpNoises: [{
        type: 'rand',
        packet: '50-100',
        delay: '1-5',
        count: 5
    }],
    knockerNoiseMode: 'quic',
    knockerNoiseCountMin: 10,
    knockerNoiseCountMax: 15,
    knockerNoiseSizeMin: 5,
    knockerNoiseSizeMax: 10,
    knockerNoiseDelayMin: 1,
    knockerNoiseDelayMax: 1,
    amneziaNoiseCount: 5,
    amneziaNoiseSizeMin: 50,
    amneziaNoiseSizeMax: 100,
    bypassIran: false,
    bypassChina: false,
    bypassRussia: false,
    bypassOpenAi: false,
    bypassGoogleAi: false,
    bypassMicrosoft: false,
    bypassOracle: false,
    bypassDocker: false,
    bypassAdobe: false,
    bypassEpicGames: false,
    bypassIntel: false,
    bypassAmd: false,
    bypassNvidia: false,
    bypassAsus: false,
    bypassHp: false,
    bypassLenovo: false,
    blockAds: false,
    blockPorn: false,
    blockUDP443: false,
    blockMalware: false,
    blockPhishing: false,
    blockCryptominers: false,
    customBypassRules: [],
    customBlockRules: [],
    customBypassSanctionRules: [],
    remoteSettings: '',
    panelVersion: VERSION
};