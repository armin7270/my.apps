import { init } from '@settings';
import { handleWebsocket } from '@handlers/websocket';
import { fallback } from '@handlers/utils';

export async function handleWsApp(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
	await init(request, env);
	if (request.headers.get('Upgrade') === 'websocket') {
		return await handleWebsocket(request, env, ctx);
	}
	return fallback(request);
}
