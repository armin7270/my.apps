import { init, getGlobals } from '@settings';
import { handleTelegram } from '@handlers/telegram';
import { handleDoH } from '@handlers/doh';
import { handleProxyIPs } from '@handlers/proxy-ip';
import { generateQRCode } from '@handlers/qrcode';
import { fallback } from '@handlers/utils';

export async function handleMiscApp(request: Request, env: Env): Promise<Response> {
	const pathname = decodeURIComponent(new URL(request.url).pathname);
	await init(request, env);
	const { securePath } = getGlobals();
	switch (pathname.split('/').splice(0, 3).join('/')) {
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
