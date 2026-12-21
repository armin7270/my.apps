import { handleSubApp } from './app-router-sub';
export default {
	async fetch(request: Request, env: Env): Promise<Response> {
		try { return await handleSubApp(request, env); }
		catch {
			const { renderError } = await import('@handlers/error');
			return await renderError(new Error('Panel error'));
		}
	}
};
