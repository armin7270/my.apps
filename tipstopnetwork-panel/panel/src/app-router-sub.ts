import { init, getGlobals } from '@settings';
import { handleSubscriptions } from '@handlers/subscription';
import { fallback } from '@handlers/utils';

export async function handleSubApp(request: Request, env: Env): Promise<Response> {
	const pathname = decodeURIComponent(new URL(request.url).pathname);
	await init(request, env);
	const { securePath } = getGlobals();
	if (pathname.split('/').splice(0, 3).join('/') === `/${securePath}/sub`) {
		return await handleSubscriptions(request, env);
	}
	return fallback(request);
}
