// Runs the app's own translation worker in Node: node scripts/ci/pocket.cjs <translate folder> <lines.txt>
const fs = require('fs'), path = require('path'), vm = require('vm');
const [dir, lines] = process.argv.slice(2);
const waiting = [];
const box = {
  WebAssembly, performance, console, TextDecoder, setTimeout, clearTimeout,
  fetch: async n => { const b = fs.readFileSync(path.join(dir, n)); return { ok: true, arrayBuffer: async () => b.buffer.slice(b.byteOffset, b.byteOffset + b.byteLength) }; },
  importScripts: n => vm.runInContext(fs.readFileSync(path.join(dir, n), 'utf8'), box, { filename: n }),
  postMessage: m => waiting.shift()(m),
};
box.self = box; box.location = { href: 'https://x/worker.js' };
vm.createContext(box);
const next = () => new Promise(r => waiting.push(r));
(async () => {
  let p = next();
  vm.runInContext(fs.readFileSync(path.join(dir, 'worker.js'), 'utf8'), box, { filename: 'worker.js' });
  const hello = await p;
  console.log(process.arch, hello);
  if (!hello.ready) process.exit(1);
  let ms = 0, n = 0;
  for (const l of fs.readFileSync(lines, 'utf8').split('\n').filter(x => x.trim())) {
    p = next();
    const t = performance.now();
    box.onmessage({ data: { id: ++n, english: l.match(/[^.?!]+[.?!]*/g).map(x => x.trim()).filter(Boolean) } });
    const m = await p;
    ms += performance.now() - t;
    console.log(l + '\n   ' + (m.arabic || []).join(' | '));
  }
  console.log('POCKET ' + process.arch + ': ' + (ms / n).toFixed(0) + ' ms per line over ' + n + ' lines');
})();
