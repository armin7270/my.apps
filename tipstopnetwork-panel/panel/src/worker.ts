import { handleDoH } from '@handlers/doh';
import { renderError } from '@handlers/error';
import { handleLogin } from '@handlers/login';
import { handlePanel } from '@handlers/panel';
import { handleProvisioningApi } from '@handlers/commercial';
import { handleProxyIPs } from '@handlers/proxy-ip';
import { generateQRCode } from '@handlers/qrcode';
import { handleSubscriptions } from '@handlers/subscription';
import { handleTelegram } from '@handlers/telegram';
import { fallback } from '@handlers/utils';
import { handleWebsocket } from '@handlers/websocket';
import { init, getGlobals } from '@settings';

export default {
	async fetch(request: Request, env: Env, ctx: ExecutionContext) {
		try {
			await init(request, env);
			if (request.headers.get('Upgrade') === 'websocket') return await handleWebsocket(request, env, ctx);
			const { securePath, pathname } = getGlobals();
			const path = pathname.split('/').splice(0, 3).join('/');

			switch (path) {
				case `/${securePath}/panel`:
					return await handlePanel(request, env);

				case `/${securePath}/api`: {
					// Provisioning API (v1.0): /{securePath}/api/v1/users…
					const segments = pathname.split('/').filter(Boolean);
					if (segments[1] === 'api' && segments[2] === 'v1') {
						return await handleProvisioningApi(request, env, segments.slice(3).join('/'));
					}
					return fallback(request);
				}

				case `/${securePath}/login`:
					return await handleLogin(request, env);

				case `/${securePath}/sub`:
					return await handleSubscriptions(request, env);

				case `/${securePath}/telegram`:
					return await handleTelegram(request, env);

				case `/${securePath}/dns-query`:
					return await handleDoH(request);

				case `/${securePath}/proxy-ip`:
					return await handleProxyIPs(request, env);
				
				case `/${securePath}/qrcode`:
					return await generateQRCode(request);
					
				default:
					return fallback(request);
			}
		} catch (error) {
			return await renderError(error);
		}
	}
}