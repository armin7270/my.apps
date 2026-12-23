import { lightIdentity } from './auth/light-core';
import { lightRenderPanel, lightRenderLogin, lightAsset } from './auth/light-page';

export default {
	async fetch(request: Request, env: Env): Promise<Response> {
		try {
		const pathname = decodeURIComponent(new URL(request.url).pathname);
		const identity = lightIdentity(env);
		if (!identity) return new Response('Panel error (ERR_WORKER).', { status: 500 });
		const base = `/${identity.securePath}`;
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
				return new Response('Not Found', { status: 404 });
		}
		} catch (e) {
			console.error('panel page error code=ERR_WORKER', e instanceof Error ? e.message : 'unknown');
			return new Response('Panel error (ERR_WORKER). Please try again.', { status: 500 });
		}
	}
};
