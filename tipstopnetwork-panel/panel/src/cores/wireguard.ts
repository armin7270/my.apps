import { HttpStatus, respond, safeError } from '@common';
import { getSettings, getWarpAccounts } from '@settings';

export async function getWireguardConfigs(isPro: boolean): Promise<Response> {
    try {
        const { warpIPv6, publicKey, privateKey } = getWarpAccounts()[0];
        const {
            warpEndpoints,
            warpRemoteDNS,
            amneziaNoiseCount,
            amneziaNoiseSizeMin,
            amneziaNoiseSizeMax
        } = getSettings();

        const files: { name: string; data: Uint8Array }[] = [];

        warpEndpoints?.forEach((endpoint, index) => {
            const conf = [
                '[Interface]',
                `PrivateKey = ${privateKey}`,
                `Address = 172.16.0.2/32, ${warpIPv6}`,
                `DNS = ${warpRemoteDNS}`,
                'MTU = 1280',
                ...(isPro ? [
                    `Jc = ${amneziaNoiseCount}`,
                    `Jmin = ${amneziaNoiseSizeMin}`,
                    `Jmax = ${amneziaNoiseSizeMax}`,
                    'S1 = 0',
                    'S2 = 0',
                    'H1 = 1',
                    'H2 = 2',
                    'H3 = 3',
                    'H4 = 4'
                ] : []),
                '',
                '[Peer]',
                `PublicKey = ${publicKey}`,
                'AllowedIPs = 0.0.0.0/0, ::/0',
                `Endpoint = ${endpoint}`,
                'PersistentKeepalive = 25'
            ].join('\n');

            files.push({ name: `${_project_}-Warp-${index + 1}.conf`, data: new TextEncoder().encode(conf) });
        });

        const arrayBuffer = buildStoredZip(files);

        const fileName = isPro ? 'pro-amnezia' : 'wireguard';
        return new Response(arrayBuffer, {
            headers: {
                'Content-Type': 'application/zip',
                'Content-Disposition': `attachment; filename=${_project_SM_}-warp-${fileName}-conf.zip`,
                'Cache-Control': 'no-store, no-cache, must-revalidate',
                'Pragma': 'no-cache'
            },
        });
    } catch (error) {
        return respond(false, HttpStatus.INTERNAL_SERVER_ERROR, `Error generating ZIP file: ${safeError(error)}`);
    }
}
// v1.1.2: minimal stored (uncompressed) ZIP writer replacing JSZip.
// JSZip alone was ~151KB of the bundle; parsing it on every cold
// isolate blew the Workers Free 10ms CPU budget (1101 on fresh
// installs). WireGuard .conf files are tiny, so stored entries are fine.
const CRC_TABLE = (() => {
    const table = new Uint32Array(256);
    for (let n = 0; n < 256; n++) {
        let c = n;
        for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
        table[n] = c >>> 0;
    }
    return table;
})();
function crc32(data: Uint8Array): number {
    let crc = 0xffffffff;
    for (const byte of data) crc = CRC_TABLE[(crc ^ byte) & 0xff] ^ (crc >>> 8);
    return (crc ^ 0xffffffff) >>> 0;
}
function buildStoredZip(files: { name: string; data: Uint8Array }[]): ArrayBuffer {
    const encoder = new TextEncoder();
    const chunks: Uint8Array[] = [];
    const central: Uint8Array[] = [];
    let offset = 0;
    for (const file of files) {
        const name = encoder.encode(file.name);
        const crc = crc32(file.data);
        const local = new DataView(new ArrayBuffer(30));
        local.setUint32(0, 0x04034b50, true);
        local.setUint16(4, 20, true);
        local.setUint16(8, 0, true); // stored
        local.setUint32(14, crc, true);
        local.setUint32(18, file.data.length, true);
        local.setUint32(22, file.data.length, true);
        local.setUint16(26, name.length, true);
        chunks.push(new Uint8Array(local.buffer), name, file.data);
        const cd = new DataView(new ArrayBuffer(46));
        cd.setUint32(0, 0x02014b50, true);
        cd.setUint16(4, 20, true);
        cd.setUint16(6, 20, true);
        cd.setUint32(16, crc, true);
        cd.setUint32(20, file.data.length, true);
        cd.setUint32(24, file.data.length, true);
        cd.setUint16(28, name.length, true);
        cd.setUint32(42, offset, true);
        central.push(new Uint8Array(cd.buffer), name);
        offset += 30 + name.length + file.data.length;
    }
    const centralSize = central.reduce((sum, c) => sum + c.length, 0);
    const end = new DataView(new ArrayBuffer(22));
    end.setUint32(0, 0x06054b50, true);
    end.setUint16(8, files.length, true);
    end.setUint16(10, files.length, true);
    end.setUint32(12, centralSize, true);
    end.setUint32(16, offset, true);
    const all = [...chunks, ...central, new Uint8Array(end.buffer)];
    const out = new Uint8Array(all.reduce((sum, c) => sum + c.length, 0));
    let pos = 0;
    for (const chunk of all) { out.set(chunk, pos); pos += chunk.length; }
    return out.buffer;
}
