import { handleMiscApp } from './app-router-misc';
export default {
	async fetch(request: Request, env: Env): Promise<Response> {
		try { return await handleMiscApp(request, env); }
		catch {
			const { renderError } = await import('@handlers/error');
			return await renderError(new Error('Panel error'));
		}
	}
};
