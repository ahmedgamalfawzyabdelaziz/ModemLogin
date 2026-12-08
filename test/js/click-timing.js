// Attempt 2 (click mode): no click before 300 ms, one at 300 ms, a safety click at 4000 ms, and the
// app itself never submits the form. Usage: node click-timing.js <extracted-script.js>
const fs = require('fs');
const code = fs.readFileSync(process.argv[2], 'utf8');
let now = 0; const timers = []; let clicks = 0;
global.setTimeout = (fn, ms) => { timers.push({ fn, at: now + ms }); };
function advance(to) {
  for (;;) {
    const due = timers.filter(t => t.at <= to).sort((a, b) => a.at - b.at)[0];
    if (!due) break;
    timers.splice(timers.indexOf(due), 1); now = due.at; due.fn();
  }
  now = to;
}
function mk(id, name, type) {
  return { id, name, value: '', type: type || 'text', disabled: false, form: null, tagName: 'INPUT',
    dispatchEvent() {}, click() { clicks++; } };
}
const pw = mk('Frm_Password', 'Frm_Password'), us = mk('Frm_Username', 'Frm_Username'),
      btn = mk('loginBtn', 'login', 'submit');
const form = { method: 'get', elements: [us, pw], contains: e => e === pw || e === us,
  submit() { throw new Error('the app must not submit in click mode'); }, getAttribute: () => 'none' };
pw.form = form; us.form = form;
global.HTMLInputElement = function () {};
global.HTMLInputElement.prototype = { get value() { return this._v; }, set value(v) { this._v = v; } };
global.Event = function (t) { this.type = t; };
global.window = {};
global.location = { href: 'http://127.0.0.1:1/' };
global.document = { body: { contains: () => true },
  getElementById: id => (id === 'Frm_Password' ? pw : id === 'Frm_Username' ? us : null),
  querySelector: () => null,
  querySelectorAll: sel => (sel === 'input[type=submit]' ? [btn] : []) };
const ret = eval(code)('admin', 'secret123', 'click');
advance(299);  const a = clicks;
advance(300);  const b = clicks;
advance(3999); const c = clicks;
advance(4000); const d = clicks;
console.log('clicks at 299/300/3999/4000 ms:', a, b, c, d, '| password written:', pw._v === 'secret123');
const ok = a === 0 && b === 1 && c === 1 && d === 2 && pw._v === 'secret123'
        && ret === 'click mode, nothing posted by the app';
console.log(ok ? 'PASS click timing: 300 ms, safety click at 4000 ms, nothing posted' : 'FAIL click timing');
process.exit(ok ? 0 : 1);
