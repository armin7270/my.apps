import { LightIdentity, lightSession } from './light-core';

const htmlCache = new Map<string, string>();
function base64Bytes(base64: string): Uint8Array<ArrayBuffer> {
    const binary = atob(base64);
    const bytes = new Uint8Array(new ArrayBuffer(binary.length));
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return bytes;
}
async function decompress(base64: string): Promise<string> {
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return await new Response(new ReadableStream({
        start(c) { c.enqueue(bytes); c.close(); }
    }).pipeThrough(new DecompressionStream('gzip'))).text();
}
async function pageContent(kind: 'panel' | 'login'): Promise<string> {
    return kind === 'panel'
        ? (await import('ttn:panel-html')).PANEL_HTML_CONTENT
        : (await import('ttn:login-html')).LOGIN_HTML_CONTENT;
}
async function pageHtml(kind: 'panel' | 'login'): Promise<string> {
    const cached = htmlCache.get(kind);
    if (cached) return cached;
    const html = await decompress(await pageContent(kind));
    htmlCache.set(kind, html);
    return html;
}
function htmlHeaders(gzip: boolean): Record<string, string> {
    return {
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff',
        'X-Frame-Options': 'DENY',
        'Referrer-Policy': 'no-referrer',
        'Content-Security-Policy': "frame-ancestors 'none'; base-uri 'self'; object-src 'none'",
        ...(gzip ? { 'Content-Encoding': 'gzip', 'Vary': 'Accept-Encoding' } : {})
    };
}
async function pageResponse(request: Request, kind: 'panel' | 'login'): Promise<Response> {
    // v1.1.2: serve the pre-gzipped page as-is when the client accepts
    // gzip (every browser does). Decompressing 264KB of panel HTML on
    // a cold isolate blew the Workers Free CPU budget mid-response.
    if ((request.headers.get('Accept-Encoding') ?? '').includes('gzip')) {
        const bytes = base64Bytes(await pageContent(kind));
        return new Response(bytes, { headers: htmlHeaders(true) });
    }
    return new Response(await pageHtml(kind), { headers: htmlHeaders(false) });
}

export async function lightRenderPanel(request: Request, env: Env, identity: LightIdentity): Promise<Response> {
    const pwd = await env.kv?.get('pwd').catch(() => null) ?? null;
    if (pwd && !await lightSession(request, env, identity.accEmail)) {
        return Response.redirect(new URL('./login', request.url), 302);
    }
    return pageResponse(request, 'panel');
}

export async function lightRenderLogin(request: Request, env: Env, identity: LightIdentity): Promise<Response> {
    if (await lightSession(request, env, identity.accEmail)) {
        return Response.redirect(new URL('./panel', request.url), 302);
    }
    return pageResponse(request, 'login');
}

export async function lightAsset(request: Request, kind: string): Promise<Response> {
    const content = kind === 'panel-css' ? (await import('ttn:panel-css')).PANEL_CSS_CONTENT
        : kind === 'panel-js' ? (await import('ttn:panel-js')).PANEL_JS_CONTENT
        : kind === 'login-css' ? (await import('ttn:login-css')).LOGIN_CSS_CONTENT
        : (await import('ttn:login-js')).LOGIN_JS_CONTENT;
    const type = kind.endsWith('-css') ? 'text/css; charset=utf-8' : 'application/javascript; charset=utf-8';
    if ((request.headers.get('Accept-Encoding') ?? '').includes('gzip')) {
        const bytes = base64Bytes(content);
        return new Response(bytes, { headers: {
            'Content-Type': type, 'Content-Encoding': 'gzip', 'Vary': 'Accept-Encoding',
            'Cache-Control': 'public, max-age=86400', 'X-Content-Type-Options': 'nosniff'
        } });
    }
    return new Response(await decompress(content), { headers: {
        'Content-Type': type, 'Cache-Control': 'public, max-age=86400',
        'X-Content-Type-Options': 'nosniff'
    } });
}
