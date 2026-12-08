// Attempt 1 (auto=true) must stay as it was: its own token fetch, the token written into the field,
// exactly one submit, and no click. Usage: node attempt1.js <extracted-script.js>
const fs = require('fs');
const code = fs.readFileSync(process.argv[2], 'utf8');
let now = 0; const timers = []; let submits = 0, clicks = 0, tokenGets = 0;
global.setTimeout = (fn, ms) => { timers.push({ fn, at: now + ms }); };
function advance(to) {
  for (;;) {
    const due = timers.filter(t => t.at <= to).sort((a, b) => a.at - b.at)[0];
    if (!due) break;
    timers.splice(timers.indexOf(due), 1); now = due.at; due.fn();
  }
  now = to;
}
function mk(id, name, type) { return { id, name, value: '', type: type || 'text', disabled: false, form: null,
  tagName: 'INPUT', dispatchEvent() {}, click() { clicks++; } }; }
const pw = mk('Frm_Password', 'Frm_Password'), us = mk('Frm_Username', 'Frm_Username'),
      tk = mk('Frm_Logintoken', 'Frm_Logintoken'), btn = mk('loginBtn', 'login', 'submit');
const form = { method: 'get', elements: [us, pw, tk], contains: e => e === pw || e === us || e === tk,
  submit() { submits++; }, getAttribute: () => 'none' };
pw.form = form; us.form = form; tk.form = form;
global.HTMLInputElement = function () {};
global.HTMLInputElement.prototype = { get value() { return this._v; }, set value(v) { this._v = v; } };
global.Event = function (t) { this.type = t; };
global.window = {};
global.location = { href: 'http://127.0.0.1:1/' };
global.document = { body: { contains: () => true },
  getElementById: id => (id === 'Frm_Password' ? pw : id === 'Frm_Username' ? us : id === 'Frm_Logintoken' ? tk : null),
  querySelector: sel => (sel.indexOf('oken') >= 0 ? tk : null),
  querySelectorAll: sel => (sel === 'input[type=submit]' ? [btn] : []) };
global.XMLHttpRequest = function () {
  this.open = (m, u) => { this.url = u; };
  this.send = () => { tokenGets++; const self = this;
    setTimeout(() => { self.readyState = 4;
      self.responseText = '<ajax_response_xml_root>69599146</ajax_response_xml_root>';
      self.onreadystatechange(); }, 50); };
};
const ret = eval(code)('admin', 'secret123', true);
advance(200);
console.log('token GETs:', tokenGets, '| token field:', tk.value, '| submits:', submits, '| clicks:', clicks);
const ok = tokenGets === 1 && tk.value === '69599146' && submits === 1 && clicks === 0;
console.log(ok ? 'PASS attempt 1 unchanged: own token fetch, token written, one submit, no click'
               : 'FAIL attempt 1 changed');
process.exit(ok ? 0 : 1);
