// Run with Node 20+ in this folder. Pass the path to the mixify-site-source project.
import { readFileSync, existsSync, writeFileSync } from 'node:fs';
import { resolve, join } from 'node:path';

if (!process.argv[2]) throw new Error('Provide the mixify-site-source project directory');
const root = resolve(process.argv[2]);
const widget = readFileSync(new URL('./website.html', import.meta.url), 'utf8');
const pages = ['public/index.html','public/warm-cream/index.html','dist/client/index.html','dist/client/warm-cream/index.html'];
const anchor = '<section id="features-list"';
const updates = [];
for (const page of pages) {
  const file = join(root, page);
  if (!existsSync(file) && page.startsWith('dist/')) continue;
  const html = readFileSync(file, 'utf8').replace(/<!-- Mixify daily stats -->[\s\S]*?<!-- End Mixify daily stats -->\r?\n?/, '');
  if (html.split(anchor).length !== 2 || !html.includes('id="download-title"')) throw new Error('Unexpected homepage: ' + page);
  updates.push([file, html.replace(anchor, () => widget + anchor)]);
}
for (const [file, next] of updates) {
  const original = readFileSync(file, 'utf8');
  if (original === next) continue;
  writeFileSync(file, next);
  console.log('Updated', file);
}
