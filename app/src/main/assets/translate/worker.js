// English to Arabic on the device: Mozilla's Bergamot engine (bergamot.js and bergamot.wasm, MPL 2.0) with
// the Firefox Translations model (model.bin, lex.bin and vocab.spm, MPL 2.0).

var Module = {};
var service, model;

// The engine expects its matrix routines from outside. Firefox brings native ones, everywhere else the
// routines inside the same file do the job.
var MATRIX = {
  int8_prepare_a: 'int8PrepareAFallback',
  int8_prepare_b: 'int8PrepareBFallback',
  int8_prepare_b_from_transposed: 'int8PrepareBFromTransposedFallback',
  int8_prepare_b_from_quantized_transposed: 'int8PrepareBFromQuantizedTransposedFallback',
  int8_prepare_bias: 'int8PrepareBiasFallback',
  int8_multiply_and_add_bias: 'int8MultiplyAndAddBiasFallback',
  int8_select_columns_of_b: 'int8SelectColumnsOfBFallback'
};

// Greedy search: on film lines it reads better than a wider one, and it is the fastest.
var CONFIG = [
  'beam-size: 1', 'normalize: 1.0', 'word-penalty: 0', 'cpu-threads: 0', 'gemm-precision: int8shiftAlphaAll',
  'skip-cost: true', 'alignment: soft', 'quiet: true', 'quiet-translation: true', 'max-length-break: 128',
  'mini-batch-words: 1024', 'workspace: 128', 'max-length-factor: 2.0', ''
].join('\n');

async function bytes(name) {
  var r = await fetch(name);
  if (!r.ok) throw new Error(name + ' is missing');
  return r.arrayBuffer();
}

function memory(buffer, alignment) {
  var m = new Module.AlignedMemory(buffer.byteLength, alignment);
  m.getByteArrayView().set(new Int8Array(buffer));
  return m;
}

function engine(wasm) {
  return new Promise(function (resolve, reject) {
    Module.instantiateWasm = function (info, accept) {
      var matrix = {};
      Object.keys(MATRIX).forEach(function (name) {
        matrix[name] = function () { return Module.asm[MATRIX[name]].apply(null, arguments); };
      });
      WebAssembly.instantiate(wasm, Object.assign({}, info, { wasm_gemm: matrix }))
        .then(function (r) { accept(r.instance); }, reject);
      return {};
    };
    Module.onRuntimeInitialized = resolve;
    Module.onAbort = function (why) { reject(new Error(String(why))); };
    Module.print = Module.printErr = function () { };
    importScripts('bergamot.js');
  });
}

function translate(list) {
  var input = new Module.VectorString(), options = new Module.VectorResponseOptions();
  list.forEach(function (s) {
    input.push_back(s);
    options.push_back({ alignment: false, html: false, qualityScores: false });
  });
  var answers = service.translate(model, input, options), out = [];
  for (var i = 0; i < list.length; i++) out.push(answers.get(i).getTranslatedText());
  answers.delete();
  input.delete();
  options.delete();
  return out;
}

async function start() {
  var t0 = performance.now();
  var files = await Promise.all(['bergamot.wasm', 'model.bin', 'lex.bin', 'vocab.spm'].map(bytes));
  await engine(files[0]);
  service = new Module.BlockingService({ cacheSize: 0 });
  var vocabularies = new Module.AlignedMemoryList();
  vocabularies.push_back(memory(files[3], 64));
  model = new Module.TranslationModel(CONFIG, memory(files[1], 256), memory(files[2], 64), vocabularies, null);
  files = null;
  translate(['Hello, my friend.']);
  var t1 = performance.now();
  translate(['I told you not to open that door, but you never listen.']);
  postMessage({ ready: 'loaded in ' + Math.round(t1 - t0) + ' ms, one line takes ' + Math.round(performance.now() - t1) + ' ms' });
}

onmessage = function (e) {
  var out = null;
  try { out = translate(e.data.english); } catch (x) { out = null; }
  postMessage({ id: e.data.id, arabic: out });
};

start().catch(function (x) { postMessage({ failed: String(x && x.message || x) }); });
