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
					case `${base}/panel`:
					case `${base}/login`:
					case `${base}/panel-assets/style.css`:
					case `${base}/panel-assets/script.js`:
					case `${base}/login-assets/style.css`:
					case `${base}/login-assets/script.js`:
						if (env.PAGE_APP) return await env.PAGE_APP.fetch(request);
						break;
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
