import {readFileSync,writeFileSync,existsSync} from 'node:fs';
const candidates=['../our-panel/dist/worker.js','../panel/dist/worker.js'];
const found=candidates.map(c=>new URL(c,import.meta.url)).find(u=>existsSync(u));
const html=readFileSync(new URL('./src/index.html',import.meta.url),'utf8');
writeFileSync(new URL('./src/frontend.js',import.meta.url),'export const INDEX_HTML='+JSON.stringify(html)+';\n');
if(found){const panel=readFileSync(found,'utf8');writeFileSync(new URL('./src/panel-script.js',import.meta.url),'export const PANEL_SCRIPT='+JSON.stringify(panel)+';\n');console.log('bundled panel bytes',panel.length,'html bytes',html.length);}
else console.log('panel bundle already present, html bytes',html.length);
