import {readFileSync,writeFileSync} from 'node:fs';
import {gzipSync} from 'node:zlib';
const html=readFileSync(new URL('./src/index.html',import.meta.url),'utf8');
writeFileSync(new URL('./src/frontend.js',import.meta.url),'export const INDEX_HTML='+JSON.stringify(html)+';\n');
// Embed panel bundles in the wizard itself: fetching 31 modules +
// 6 manifests from GitHub inside one install invocation burned the
// Workers Free 50-subrequest budget before the health check, and
// per-file CDN caches could skew module versions (1101).
const deploy=new URL('../deploy/',import.meta.url);
const bundles={};
for(const b of ['main','panel-app','page-app','sub-app','ws-app','misc-app']){
  const man=JSON.parse(readFileSync(new URL(b+'/modules.json',deploy),'utf8'));
  bundles[b]=man.modules.map(name=>({name,content:readFileSync(new URL(b+'/'+name,deploy),'utf8')}));
}
const single=readFileSync(new URL('worker-single.js',deploy),'utf8');
const packed=gzipSync(Buffer.from(JSON.stringify({bundles,single})),{level:9}).toString('base64');
writeFileSync(new URL('./src/panel-bundles.js',import.meta.url),'export const PANEL_PACKED='+JSON.stringify(packed)+';\n');
console.log('wizard html bytes',html.length,'panel packed b64 bytes',packed.length);
