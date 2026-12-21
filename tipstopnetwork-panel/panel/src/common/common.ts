export enum HttpStatus {
    OK = 200,
    BAD_REQUEST = 400,
    UNAUTHORIZED = 401,
    FORBIDDEN = 403,
    NOT_FOUND = 404,
    METHOD_NOT_ALLOWED = 405,
    TOO_MANY_REQUESTS = 429,
    INTERNAL_SERVER_ERROR = 500,
    SERVICE_UNAVAILABLE = 503
}

export function base64EncodeUtf8(str: string): string {
    const bytes = new TextEncoder().encode(str);
    const binary = Array.from(bytes, b => String.fromCharCode(b)).join('');
    return btoa(binary);
}

export function base64DecodeUtf8(base64: string) {
    return new TextDecoder().decode(
        Uint8Array.from(atob(base64), c => c.charCodeAt(0))
    );
}

const decompressCache = new Map<string, string>();

export async function decompressGzipBase64(base64: string): Promise<string> {
    // Cache per isolate: panel/login/error HTML are static, and
    // re-decompressing them on every request wastes the free-plan
    // CPU budget.
    const cacheKey = `${base64.length}:${base64.slice(0, 64)}`;
    const cached = decompressCache.get(cacheKey);
    if (cached !== undefined) return cached;
    const binaryStr = atob(base64);
    const bytes = new Uint8Array(binaryStr.length);

    for (let i = 0; i < binaryStr.length; i++) {
        bytes[i] = binaryStr.charCodeAt(i);
    }

    const text = await new Response(
        new ReadableStream({
            start(c) {
                c.enqueue(bytes);
                c.close();
            }
        }).pipeThrough(new DecompressionStream('gzip'))
    ).text();
    if (decompressCache.size < 8) decompressCache.set(cacheKey, text);
    return text;
}

export function isValidUUID(uuid: string): boolean {
    const uuidRegex = /^[0-9a-f]{8}-[0-9a-f]{4}-[4][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
    return uuidRegex.test(uuid);
}

export function respond(
    success: boolean,
    status: HttpStatus,
    message?: string,
    body?: any,
    customHeaders?: Record<string, string>
): Response {
    const headers = {
        'Content-Type': 'application/json',
        'X-Content-Type-Options': 'nosniff',
        ...customHeaders,
    };

    const responseBody = {
        success,
        status,
        message: message ?? null,
        body: body ?? null,
    };

    return new Response(JSON.stringify(responseBody), { status, headers });
}

export function safeError(error: any): string {
    return error instanceof Error ? error.message : String(error);
}


