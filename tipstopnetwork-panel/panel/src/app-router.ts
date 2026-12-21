// Full panel router, loaded only for non-light routes. Handlers are
// static imports here so esbuild merges them into few chunks: a
// 32-module bundle intermittently died at isolate startup on
// Workers Free (1101 before fetch), while the light subset worked.
import { init, getGlobals } from '@settings';
import { handleWebsocket } from '@handlers/websocket';
import { handlePanel } from '@handlers/panel';
import { handleProvisioningApi } from '@handlers/commercial';
import { handleLogin } from '@handlers/login';
import { handleSubscriptions } from '@handlers/subscription';
import { handleTelegram } from '@handlers/telegram';
import { handleDoH } from '@handlers/doh';
import { handleProxyIPs } from '@handlers/proxy-ip';
import { generateQRCode } from '@handlers/qrcode';
import { fallback } from '@handlers/utils';

export async function handleApp(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
	const pathname = decodeURIComponent(new URL(request.url).pathname);
	await init(request, env);
	if (request.headers.get('Upgrade') === 'websocket') {
		return await handleWebsocket(request, env, ctx);
	}
	const { securePath } = getGlobals();
	const path = pathname.split('/').splice(0, 3).join('/');

	switch (path) {
		case `/${securePath}/panel`:
			return await handlePanel(request, env);
		case `/${securePath}/api`: {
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
}
