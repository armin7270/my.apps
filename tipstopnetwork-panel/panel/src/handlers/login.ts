import { generateJWTToken, authenticate } from '@auth';
import { decompressGzipBase64 } from '@common';
import { getGlobals } from '@settings';
import { fallback } from './utils';

let cachedLoginHtml: string | null = null;
export async function handleLogin(request: Request, env: Env): Promise<Response> {
    const { pathname } = getGlobals();
    const parts = pathname.split('/');
    const path = parts.slice(2).join('/');

    switch (path) {
        case 'login':
            return renderLogin(request, env);

        case 'login/authenticate':
            return generateJWTToken(request, env);

        default:
            return fallback(request);
    }
}

async function renderLogin(request: Request, env: Env): Promise<Response> {
    const auth = await authenticate(request, env);
    if (auth) {
        const panelURL = new URL('./panel', request.url)
        return Response.redirect(panelURL, 302);
    }

    if (!cachedLoginHtml) {
        const str = await decompressGzipBase64((await import('ttn:login-html')).LOGIN_HTML_CONTENT);
        cachedLoginHtml = str;
    }
    const html = cachedLoginHtml;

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