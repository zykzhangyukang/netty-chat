const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const elements = {};
function element(id) {
  if (!elements[id]) {
    elements[id] = {
      value: '',
      textContent: '',
      style: {},
      classList: { add() {}, remove() {}, toggle() {}, contains() { return false; } },
      listeners: {},
      addEventListener(type, fn) { this.listeners[type] = fn; },
      appendChild() {},
      querySelectorAll() { return []; }
    };
  }
  return elements[id];
}

const sent = [];
const window = { addEventListener() {} };
const document = {
  hidden: false,
  getElementById: element,
  createElement() { return {
    classList: { add() {}, remove() {}, toggle() {} },
    addEventListener() {}, appendChild() {}
  }; },
  querySelectorAll() { return []; },
  addEventListener() {}
};
const storage = { getItem() { return null; }, setItem() {}, removeItem() {} };
const context = {
  window, document, sessionStorage: storage, localStorage: storage,
  setTimeout, clearTimeout, setInterval, clearInterval
};
const app = fs.readFileSync(path.join(__dirname, '../src/main/resources/static/app.js'), 'utf8');
const marker = '  // ---------- 启动 ----------';
assert.ok(app.includes(marker));
const instrumented = app.replace(marker, [
  '  window.chatTest = { state: S, init: onInit, search: runSearch, result: onSearch };',
  '  renderList = function () {};',
  marker
].join('\n'));
vm.runInNewContext(instrumented, context, { filename: 'app.js' });

const { state, init, search, result } = window.chatTest;
state.token = 'test-token';
state.ws = { readyState: 1, send(data) { sent.push(JSON.parse(data)); } };
state.loaded[7] = true;
state.msgs[7] = [];
init({ me: { id: 1, name: 'alice' }, convs: [
  { id: 7, maxSeq: 2, lastReadSeq: 0 },
  { id: 8, maxSeq: 0, lastReadSeq: 0 }
] });
assert.ok(sent.some(m => m.type === 'sync' && m.convId === 7 && m.afterSeq === 0),
  'empty loaded conversation syncs from zero after reconnect');

state.rawQ = 'old';
state.q = 'old';
state.sr = {
  kw: 'old', msgs: [{ id: 90, convId: 7 }], hasMore: true, loading: false, more: false
};
search(true);
const oldRequest = state.sr.request.id;
element('search').value = 'new';
element('search').listeners.input.call(element('search'));
assert.equal(state.sr.more, false);
assert.equal(state.sr.msgs.length, 0);

sent.length = 0;
init({ me: { id: 1, name: 'alice' }, convs: [
  { id: 7, maxSeq: 2, lastReadSeq: 0 },
  { id: 8, maxSeq: 0, lastReadSeq: 0 }
] });
const request = sent.find(m => m.type === 'search');
assert.ok(request);
assert.equal(request.keyword, 'new');
assert.equal(request.beforeId, 0);
result({ keyword: 'old', requestId: oldRequest, msgs: [{ id: 89 }], hasMore: false });
result({ keyword: 'new', requestId: request.requestId,
  msgs: [{ id: 100, convId: 7 }], hasMore: false });
assert.equal(state.sr.msgs.length, 1);
assert.equal(state.sr.msgs[0].id, 100);
console.log('client state regression tests passed');
