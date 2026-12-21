import { handleWsApp } from './app-router-ws';
export default {
	async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
		try { return await handleWsApp(request, env, ctx); }
		catch {
			const { renderError } = await import('@handlers/error');
			return await renderError(new Error('Panel error'));
		}
	}
};
