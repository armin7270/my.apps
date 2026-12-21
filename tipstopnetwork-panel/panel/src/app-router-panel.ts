import { init, getGlobals } from '@settings';
import { handlePanel } from '@handlers/panel';
import { handleProvisioningApi } from '@handlers/commercial';
import { handleLogin } from '@handlers/login';
import { fallback } from '@handlers/utils';

export async function handlePanelApp(request: Request, env: Env): Promise<Response> {
	const pathname = decodeURIComponent(new URL(request.url).pathname);
	await init(request, env);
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
		default:
			return fallback(request);
	}
}
