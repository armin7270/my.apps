import { readFileSync, writeFileSync, mkdirSync } from 'fs';
import { join, dirname as pathDirname } from 'path';
import { fileURLToPath } from 'url';
import { build, transformSync } from 'esbuild';
import { globSync } from 'glob';
import { minify as jsMinify } from 'terser';
import { minify as htmlMinify } from 'html-minifier';
import pkg from '../package.json' with { type: 'json' };
import { gzipSync } from 'zlib';

const __filename = fileURLToPath(import.meta.url);
const __dirname = pathDirname(__filename);

const ASSET_PATH = join(__dirname, '../src/assets');
const DIST_PATH = join(__dirname, '../dist/');

const green = '\x1b[32m';
const red = '\x1b[31m';
const reset = '\x1b[0m';

const success = `${green}✔${reset}`;
const failure = `${red}✗${reset}`;

async function processHtmlPages() {
    const indexFiles = globSync('**/index.html', { cwd: ASSET_PATH });
    const result = {};

    for (const relativeIndexPath of indexFiles) {
        const dir = pathDirname(relativeIndexPath);
        const base = (file) => join(ASSET_PATH, dir, file);

        const indexHtml = readFileSync(base('index.html'), 'utf8');
        let html = indexHtml.replaceAll('__VERSION__', pkg.version);

        if (dir === 'panel' || dir === 'login') {
            // v1.1.2: CSS/JS are separate gzip contents served by the
            // main worker; one 264KB inline panel page died mid-
            // response on Workers Free.
            const css = readFileSync(base('style.css'), 'utf8');
            const script = readFileSync(base('script.js'), 'utf8');
            const { code } = await jsMinify(script);
            result[dir + '-css'] = gzipSync(transformSync(css, { loader: 'css', minify: true }).code, { level: 9 }).toString('base64');
            result[dir + '-js'] = gzipSync(code, { level: 9 }).toString('base64');
            html = html
                .replace('<style>\n        /* CSS_PLACEHOLDER */\n    </style>',
                    `<link rel="stylesheet" href="./${dir}-assets/style.css?v=${pkg.version}">`)
                .replace('<style>/* CSS_PLACEHOLDER */</style>',
                    `<link rel="stylesheet" href="./${dir}-assets/style.css?v=${pkg.version}">`)
                .replace('<script>/* JS_PLACEHOLDER */</script>',
                    `<script src="./${dir}-assets/script.js?v=${pkg.version}"></script>`);
        } else if (dir !== 'error') {
            const css = readFileSync(base('style.css'), 'utf8');
            const script = readFileSync(base('script.js'), 'utf8');
            const { code } = await jsMinify(script);
            html = html
                .replace('/* CSS_PLACEHOLDER */', css)
                .replace('/* JS_PLACEHOLDER */', code);
        }

        const minifiedHtml = htmlMinify(html, {
            collapseWhitespace: true,
            removeAttributeQuotes: true,
            minifyCSS: true
        });

        const compressed = gzipSync(minifiedHtml, { level: 9 });
        result[dir] = compressed.toString('base64');
    }

    console.log(`${success} Assets bundled successfuly!`);
    return result;
}

async function buildWorker() {
    const htmls = await processHtmlPages();
    const faviconBase64 = readFileSync('./src/assets/favicon.ico').toString('base64');
    // v1.1.2: split bundle. A single 318-546KB module parsed on every
    // cold isolate blew the Workers Free CPU budget (1101 on fresh
    // installs, set-password included). Handlers are dynamic imports
    // and page contents are virtual modules, so each route only loads
    // its own chunk. A single-file bundle is still built for Pages.
    const contents = {
        'ttn:panel-html': `export const PANEL_HTML_CONTENT = ${JSON.stringify(htmls['panel'])};`,
        'ttn:login-html': `export const LOGIN_HTML_CONTENT = ${JSON.stringify(htmls['login'])};`,
        'ttn:panel-css': `export const PANEL_CSS_CONTENT = ${JSON.stringify(htmls['panel-css'])};`,
        'ttn:panel-js': `export const PANEL_JS_CONTENT = ${JSON.stringify(htmls['panel-js'])};`,
        'ttn:login-css': `export const LOGIN_CSS_CONTENT = ${JSON.stringify(htmls['login-css'])};`,
        'ttn:login-js': `export const LOGIN_JS_CONTENT = ${JSON.stringify(htmls['login-js'])};`,
        'ttn:error-html': `export const ERROR_HTML_CONTENT = ${JSON.stringify(htmls['error'])};`,
        'ttn:proxy-ip-html': `export const PROXY_IP_HTML_CONTENT = ${JSON.stringify(htmls['proxy-ip'])};`,
    };
    const makeContentsPlugin = (overrides = {}) => ({
        name: 'ttn-contents',
        setup(build) {
            build.onResolve({ filter: /^ttn:/ }, args => ({ path: args.path, namespace: 'ttn' }));
            build.onLoad({ filter: /.*/, namespace: 'ttn' }, args => ({
                contents: overrides[args.path] ?? contents[args.path], loader: 'js'
            }));
        }
    });
    const contentsPlugin = makeContentsPlugin();
    const common = {
        bundle: true,
        format: 'esm',
        external: ['cloudflare:sockets', 'node:crypto'],
        platform: 'browser',
        target: 'esnext',
        loader: { '.ts': 'ts' },
        define: { VERSION: `"${pkg.version}"` },
        plugins: [contentsPlugin],
        minify: true
    };
    const { rmSync, readdirSync } = await import('fs');
    rmSync(DIST_PATH, { recursive: true, force: true });
    mkdirSync(DIST_PATH, { recursive: true });
    // v1.1.2 split workers: one bundle with every handler+contents
    // module died at isolate startup on Workers Free (1101 before
    // fetch). Main (light auth/pages) + panel-app + sub-app each stay
    // light; the wizard binds them with service bindings. A
    // single-file bundle is still built for Pages.
    const bundles = [
        ['main', 'worker-main.ts'],
        ['panel-app', 'worker-panel-app.ts'],
        ['page-app', 'worker-page-app.ts'],
        ['sub-app', 'worker-sub-app.ts'],
        ['ws-app', 'worker-ws-app.ts'],
        ['misc-app', 'worker-misc-app.ts']
    ];
    for (const [name, entry] of bundles) {
        const outdir = join(DIST_PATH, name);
        mkdirSync(outdir, { recursive: true });
        await build({
            ...common,
            // Panel/login page contents live in the main worker only;
            // panel-app never renders those pages (main intercepts),
            // so stub them there to keep its bundle light.
            plugins: [makeContentsPlugin(name === 'panel-app' ? {
                'ttn:panel-html': 'export const PANEL_HTML_CONTENT = "H4sIAAAAAAAAAwtJLUktLskvLSpWqgUAAAD//w==";',
                'ttn:login-html': 'export const LOGIN_HTML_CONTENT = "H4sIAAAAAAAAAwtJLUktLskvLSpWqgUAAAD//w==";',
                'ttn:panel-css': 'export const PANEL_CSS_CONTENT = "H4sIAAAAAAAAAwtJLUktLskvLSpWqgUAAAD//w==";',
                'ttn:panel-js': 'export const PANEL_JS_CONTENT = "H4sIAAAAAAAAAwtJLUktLskvLSpWqgUAAAD//w==";',
                'ttn:login-css': 'export const LOGIN_CSS_CONTENT = "H4sIAAAAAAAAAwtJLUktLskvLSpWqgUAAAD//w==";',
                'ttn:login-js': 'export const LOGIN_JS_CONTENT = "H4sIAAAAAAAAAwtJLUktLskvLSpWqgUAAAD//w==";'
            } : {})],
            entryPoints: [join(__dirname, '../src/' + entry)],
            splitting: true,
            outdir,
            entryNames: 'worker'
        });
        const modules = readdirSync(outdir).filter(f => f.endsWith('.js')).sort();
        writeFileSync(join(outdir, 'modules.json'),
            JSON.stringify({ main: 'worker.js', modules }, null, 2) + '\n', 'utf8');
        console.log(`${success} ${name}: ${modules.length} modules`);
    }
    const single = await build({
        ...common,
        entryPoints: [join(__dirname, '../src/worker.ts')],
        write: false
    });
    writeFileSync(join(DIST_PATH, 'worker-single.js'), single.outputFiles[0].text, 'utf8');
    console.log(`${success} Done!`);
}

buildWorker().catch(err => {
    console.error(`${failure} Build failed:`, err);
    process.exit(1);
});

