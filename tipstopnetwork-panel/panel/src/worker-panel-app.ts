import { handlePanelApp } from './app-router-panel';
export default {
	async fetch(request: Request, env: Env): Promise<Response> {
		try {
			return await handlePanelApp(request, env);
		} catch {
			const pathname = new URL(request.url).pathname;
			if (pathname.includes('/panel/') || pathname.includes('/login/') || pathname.includes('/api/')) {
				return new Response(JSON.stringify({ success: false, status: 500, message: 'Panel error (ERR_WORKER). Please try again.', body: { code: 'ERR_WORKER' } }),
					{ status: 500, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
			}
			const { renderError } = await import('@handlers/error');
			return await renderError(new Error('Panel error'));
		}
	}
};
