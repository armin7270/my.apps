import { LightIdentity, lightSession } from './light-core';

// v1.2.2: never serve the pre-gzipped bytes with a hand-set
// Content-Encoding header. In production (2026-12-30) that header did
// not survive the trip through the main worker's PAGE_APP service
// binding to the browser, so browsers rendered raw gzip garbage and
// the wizard health check could not find its marker in the page.
// Decompress once per isolate, cache the text, and let the
// Cloudflare edge apply gzip itself. The page-app bundle is light
// (pages only), so the one-time decompress stays well inside the
// Workers Free CPU budget that motivated the v1.1.2 shortcut.
const textCache = new Map<string, string>();
async function decompress(base64: string): Promise<string> {
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return await new Response(new ReadableStream({
        start(c) { c.enqueue(bytes); c.close(); }
    }).pipeThrough(new DecompressionStream('gzip'))).text();
}
async function cachedText(key: string, load: () => Promise<string>): Promise<string> {
    const cached = textCache.get(key);
    if (cached) return cached;
    const text = await decompress(await load());
    textCache.set(key, text);
    return text;
}
async function pageHtml(kind: 'panel' | 'login'): Promise<string> {
    return cachedText(kind, async () => kind === 'panel'
        ? (await import('ttn:panel-html')).PANEL_HTML_CONTENT
        : (await import('ttn:login-html')).LOGIN_HTML_CONTENT);
}
async function pageResponse(kind: 'panel' | 'login'): Promise<Response> {
    return new Response(await pageHtml(kind), {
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

export async function lightRenderPanel(request: Request, env: Env, identity: LightIdentity): Promise<Response> {
    const pwd = await env.kv?.get('pwd').catch(() => null) ?? null;
    if (pwd && !await lightSession(request, env, identity.accEmail)) {
        return Response.redirect(new URL('./login', request.url), 302);
    }
    return pageResponse('panel');
}

export async function lightRenderLogin(request: Request, env: Env, identity: LightIdentity): Promise<Response> {
    if (await lightSession(request, env, identity.accEmail)) {
        return Response.redirect(new URL('./panel', request.url), 302);
    }
    return pageResponse('login');
}

export async function lightAsset(request: Request, kind: string): Promise<Response> {
    const text = await cachedText(kind, async () => kind === 'panel-css' ? (await import('ttn:panel-css')).PANEL_CSS_CONTENT
        : kind === 'panel-js' ? (await import('ttn:panel-js')).PANEL_JS_CONTENT
        : kind === 'login-css' ? (await import('ttn:login-css')).LOGIN_CSS_CONTENT
        : (await import('ttn:login-js')).LOGIN_JS_CONTENT);
    const type = kind.endsWith('-css') ? 'text/css; charset=utf-8' : 'application/javascript; charset=utf-8';
    return new Response(text, { headers: {
        'Content-Type': type,
        'Cache-Control': 'public, max-age=86400',
        'X-Content-Type-Options': 'nosniff'
    } });
}
