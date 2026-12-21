export default {
	async fetch(request: Request, env: Env, ctx: ExecutionContext) {
		try {
			// v1.1.2 light fast paths: set-password, login, logout and
			// the panel/login page renders run without importing the
			// settings chunk or any handler graph. On Workers Free a
			// cold isolate that first parsed settings+kv+main+api+warp
			// plus auth/users blew the CPU budget and Cloudflare
			// returned 1101 HTML before the handler could answer
			// (fresh-install set-password showed only a generic
			// client error). Everything else loads the app router.
			const pathname = decodeURIComponent(new URL(request.url).pathname);
			const { lightIdentity } = await import('./auth/light-core');
			const identity = lightIdentity(env);
			if (identity) {
				const base = `/${identity.securePath}`;
				switch (pathname) {
					case `${base}/panel/reset-password`:
						const { lightResetPassword } = await import('./auth/light-reset');
						return await lightResetPassword(request, env, identity);
					case `${base}/panel/logout`:
						const { lightLogout } = await import('./auth/light-core');
						return lightLogout();
					case `${base}/login/authenticate`:
						const { lightLogin } = await import('./auth/light-login');
						return await lightLogin(request, env, identity);
					case `${base}/panel`:
						if (request.method === 'GET') {
							const { lightRenderPanel } = await import('./auth/light-page');
							return await lightRenderPanel(request, env, identity);
						}
						break;
					case `${base}/panel-assets/style.css`:
					case `${base}/panel-assets/script.js`:
					case `${base}/login-assets/style.css`:
					case `${base}/login-assets/script.js`: {
						const { lightAsset } = await import('./auth/light-page');
						const kind = pathname.includes('panel-assets')
							? (pathname.endsWith('style.css') ? 'panel-css' : 'panel-js')
							: (pathname.endsWith('style.css') ? 'login-css' : 'login-js');
						return await lightAsset(request, kind);
					}
					case `${base}/login`:
						if (request.method === 'GET') {
							const { lightRenderLogin } = await import('./auth/light-page');
							return await lightRenderLogin(request, env, identity);
						}
						break;
				}
			}
			const { handleApp } = await import('./app-router');
			return await handleApp(request, env, ctx);
		} catch (error) {
			const pathname = new URL(request.url).pathname;
			if (pathname.includes('/panel/') || pathname.includes('/login/') || pathname.includes('/api/')) {
				console.error('panel api error code=ERR_WORKER');
				return new Response(JSON.stringify({
					success: false, status: 500,
					message: 'Panel error (ERR_WORKER). Please try again.',
					body: { code: 'ERR_WORKER' }
				}), { status: 500, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
			}
			const { renderError } = await import('@handlers/error');
			return await renderError(error);
		}
	}
}
