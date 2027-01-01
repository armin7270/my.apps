// Main TipCloud worker (Workers install): light set-password/login/
// page routes run here; everything else forwards through service
// bindings to the panel-app / sub-app workers. A single bundle with
// every handler+contents module died at isolate startup on Workers
// Free (1101 before fetch); each split bundle stays light enough.
// WebSocket proxy upgrades are handled HERE, not via the WS_APP
// service binding: forwarding an Upgrade request through a service
// binding failed every VLESS/Trojan handshake with HTTP 500 on a
// fresh install (2026-12-30, all 16 configs), while panel/sub over
// the same bindings worked. The ws chunk is a dynamic import, so it
// is only parsed on upgrade requests, never on panel page loads.
//
// Panel/login pages and assets are also rendered HERE (dynamic
// import of the light page chunk), not via the PAGE_APP service
// binding. On 2027-01-01 a fresh install answered the browser's
// first panel open with Cloudflare Error 1101 even though both
// workers wrap their handlers in try/catch: the failure was at
// runtime level in the extra isolate hop, so no catch in either
// worker could turn it into a response. It was the third failure
// on a service-binding hop (gzip header lost 2026-12-30, WS
// upgrade 500 2026-12-30, page 1101 2027-01-01), so the page path
// no longer depends on a hop at all. The page-app worker is still
// uploaded and bound for compatibility, but nothing routes to it.

import type { LightIdentity } from './auth/light-core';

async function renderPageRoute(pathname: string, base: string, request: Request, env: Env, identity: LightIdentity): Promise<Response | null> {
	const { lightRenderPanel, lightRenderLogin, lightAsset } = await import('./auth/light-page');
	switch (pathname) {
		case `${base}/panel`:
			return await lightRenderPanel(request, env, identity);
		case `${base}/login`:
			return await lightRenderLogin(request, env, identity);
		case `${base}/panel-assets/style.css`:
			return await lightAsset(request, 'panel-css');
		case `${base}/panel-assets/script.js`:
			return await lightAsset(request, 'panel-js');
		case `${base}/login-assets/style.css`:
			return await lightAsset(request, 'login-css');
		case `${base}/login-assets/script.js`:
			return await lightAsset(request, 'login-js');
		default:
			return null;
	}
}

function pageErrorResponse(): Response {
	// Never surface a raw runtime error page for the panel/login
	// routes: a fresh install can hit a cold isolate, so offer a
	// self-refreshing retry page instead of Error 1101.
	return new Response(
		'<!DOCTYPE html><html lang="fa" dir="rtl"><head><meta charset="UTF-8">' +
		'<meta name="viewport" content="width=device-width, initial-scale=1">' +
		'<meta http-equiv="refresh" content="5">' +
		'<title>TipsTopNetwork</title></head><body style="font-family:sans-serif;text-align:center;padding:3rem 1rem">' +
		'<h2>TipsTopNetwork</h2><p>پنل در حال آماده‌شدن است؛ چند ثانیه دیگر خودکار دوباره تلاش می‌شود.</p>' +
		'<p>The panel is starting; this page retries automatically.</p>' +
		'<p><a href="">تلاش دوباره / Retry</a></p></body></html>',
		{ status: 503, headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store', 'Retry-After': '5' } });
}

export default {
	async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
		try {
			const pathname = decodeURIComponent(new URL(request.url).pathname);
			const { lightIdentity, lightLogout } = await import('./auth/light-core');
			const identity = lightIdentity(env);
			if (identity) {
				const base = `/${identity.securePath}`;
				switch (pathname) {
					case `${base}/panel/reset-password`: {
						const { lightResetPassword } = await import('./auth/light-reset');
						return await lightResetPassword(request, env, identity);
					}
					case `${base}/panel/logout`:
						return lightLogout();
					case `${base}/login/authenticate`: {
						const { lightLogin } = await import('./auth/light-login');
						return await lightLogin(request, env, identity);
					}
				}
				if (pathname === `${base}/panel` || pathname === `${base}/login`
					|| pathname.startsWith(`${base}/panel-assets/`)
					|| pathname.startsWith(`${base}/login-assets/`)) {
					try {
						const page = await renderPageRoute(pathname, base, request, env, identity);
						if (page) return page;
					} catch {
						// One retry: a cold isolate can fail the first
						// dynamic import/decompress; the second attempt
						// runs warm. Still failing -> friendly retry page.
						try {
							const page = await renderPageRoute(pathname, base, request, env, identity);
							if (page) return page;
						} catch {
							console.error('panel page error code=ERR_PAGE');
							return pageErrorResponse();
						}
					}
				}
				if (request.headers.get('Upgrade') === 'websocket') {
					const { handleWsApp } = await import('./app-router-ws');
					return await handleWsApp(request, env, ctx);
				}
				const segments = pathname.split('/').filter(Boolean);
				const section = segments[0] === identity.securePath ? segments[1] : '';
				const target = section === 'sub' ? env.SUB_APP
					: ['telegram', 'dns-query', 'proxy-ip', 'qrcode'].includes(section) ? env.MISC_APP
					: env.PANEL_APP;
				if (target) return await target.fetch(request);
			}
			return new Response(JSON.stringify({
				success: false, status: 503,
				message: 'Panel app worker is not bound (ERR_APP_BINDING). Please reinstall from the TipCloud wizard.',
				body: { code: 'ERR_APP_BINDING' }
			}), { status: 503, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
		} catch {
			const pathname = new URL(request.url).pathname;
			if (pathname.endsWith('/panel') || pathname.endsWith('/login')) {
				console.error('panel page error code=ERR_WORKER');
				return pageErrorResponse();
			}
			if (pathname.includes('/panel/') || pathname.includes('/login/') || pathname.includes('/api/')) {
				console.error('panel api error code=ERR_WORKER');
				return new Response(JSON.stringify({
					success: false, status: 500,
					message: 'Panel error (ERR_WORKER). Please try again.',
					body: { code: 'ERR_WORKER' }
				}), { status: 500, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
			}
			return new Response('Panel error (ERR_WORKER). Please try again.', { status: 500 });
		}
	}
};
