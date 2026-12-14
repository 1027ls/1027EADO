'use strict';
const fs = require('fs'), path = require('path'), crypto = require('crypto');
const { minify } = require('terser');
const [source, destination, reportFile] = process.argv.slice(2);
if (!source || !destination || !reportFile) throw new Error('Expected source assets, output assets and report paths');
const excluded = new Set(['vehicle/provenance.json', 'licenses/MaterialDesignIcons-SOURCES.json']);
const hash = value => crypto.createHash('sha256').update(value).digest('hex');
(async () => {
  fs.cpSync(source, destination, { recursive: true, filter: file => !excluded.has(path.relative(source, file).split(path.sep).join('/')) });
  const input = fs.readFileSync(path.join(source, 'vehicle/viewer.js'), 'utf8');
  const result = await minify(input, {
    ecma: 5, compress: { passes: 2 }, mangle: { toplevel: true },
    format: { comments: false, ascii_only: true }, sourceMap: false
  });
  if (!result.code) throw new Error('Viewer minification returned no code');
  const output = result.code + '\n';
  fs.writeFileSync(path.join(destination, 'vehicle/viewer.js'), output);
  fs.writeFileSync(reportFile, JSON.stringify({ tool: 'terser', version: require('terser/package.json').version,
    originalBytes: Buffer.byteLength(input), releasedBytes: Buffer.byteLength(output),
    sourceSHA256: hash(input), releasedSHA256: hash(output), excluded: [...excluded],
    sourceMapShipped: false, propertyNamesMangled: false }, null, 2) + '\n');
})().catch(error => { console.error(error.message); process.exitCode = 1; });
