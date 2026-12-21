import { decompressGzipBase64, safeError } from '@common';

let cachedErrorHtml: string | null = null;

export async function renderError(error: any): Promise<Response> {
    // Never throw from the error handler itself: an uncaught exception
    // here surfaces to the user as Cloudflare Error 1101.
    try {
        if (!cachedErrorHtml) {
            const str = await decompressGzipBase64(ERROR_HTML_CONTENT);
            cachedErrorHtml = str.replaceAll('__ICON__', ICON_CONTENT);
        }
        const html = cachedErrorHtml.replace('__ERROR_MESSAGE__', safeError(error));
        return new Response(html, {
            status: 500,
            headers: { 'Content-Type': 'text/html; charset=utf-8' }
        });
    } catch {
        return new Response(
            `<!doctype html><html lang="fa" dir="rtl"><head><meta charset="utf-8">` +
            `<meta name="viewport" content="width=device-width,initial-scale=1">` +
            `<title>TipCloud</title></head><body style="font-family:system-ui;` +
            `background:#0A1F44;color:#E8EEF7;padding:32px;text-align:center">` +
            `<h2>TipsTopNetwork — TipCloud</h2>` +
            `<p>خطای موقت در پنل. چند ثانیه صبر کن و صفحه را تازه کن.</p>` +
            `<p>Temporary panel error. Wait a few seconds and refresh.</p>` +
            `</body></html>`,
            { status: 500, headers: { 'Content-Type': 'text/html; charset=utf-8' } }
        );
    }
}
