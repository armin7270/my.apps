import {readFileSync,writeFileSync} from 'node:fs';
const html=readFileSync(new URL('./src/index.html',import.meta.url),'utf8');
writeFileSync(new URL('./src/frontend.js',import.meta.url),'export const INDEX_HTML='+JSON.stringify(html)+';\n');
console.log('wizard html bytes',html.length);
