// Attempt 2 (click mode): the click waits for the page to be ready for it, then clicks once, and
// clicks once more only when the page's own flow shows no sign of having started. The app itself
// never submits the form. Usage: node click-timing.js <extracted-script.js>
const fs = require('fs');
const code = fs.readFileSync(process.argv[2], 'utf8');
let bad = 0;

// One run of the script against a fake page. readyAt: when jQuery appears with a bound submit
// handler. fillTokenAfterMs: when the page's own flow fills the token field, or null.
function run(readyAt, fillTokenAfterMs) {
  let now = 0; const timers = []; let clicks = 0; let state = null;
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
      dispatchEvent() {},
      click() { clicks++; if (fillTokenAfterMs !== null && timers.length >= 0) {
        timers.push({ fn: () => { tk.value = '12345678'; }, at: now + fillTokenAfterMs }); } } };
  }
  const pw = mk('Frm_Password', 'Frm_Password'), us = mk('Frm_Username', 'Frm_Username'),
        btn = mk('loginBtn', 'login', 'submit'), tk = mk('Frm_Logintoken', 'Frm_Logintoken', 'hidden');
  const form = { method: 'get', elements: [us, pw], contains: e => e === pw || e === us,
    submit() { throw new Error('the app must not submit in click mode'); }, getAttribute: () => 'none' };
  pw.form = form; us.form = form;
  global.HTMLInputElement = function () {};
  global.HTMLInputElement.prototype = { get value() { return this._v; }, set value(v) { this._v = v; } };
  global.Event = function (t) { this.type = t; };
  global.window = {};
  global.location = { href: 'http://127.0.0.1:1/' };
  global.document = { body: { contains: () => true },
    getElementById: id => (id === 'Frm_Password' ? pw : id === 'Frm_Username' ? us
      : id === 'Frm_Logintoken' ? tk : null),
    querySelector: sel => (sel.indexOf('oken') >= 0 ? tk : null),
    querySelectorAll: sel => (sel === 'input[type=submit]' ? [btn] : []) };
  // The page's own script arrives and binds its submit handler at readyAt.
  timers.push({ fn: () => { global.window.jQuery = { _data: (el, k) => (el === form && k === 'events' ? { submit: [1] } : undefined) }; }, at: readyAt });
  const ret = eval(code)('admin', 'secret123', 'click');
  return { advance, clicksNow: () => clicks, pw, stateNow: () => global.window.__ml_state, ret };
}

function check(what, ok, detail) {
  console.log((ok ? 'PASS ' : 'FAIL ') + what + ' [' + detail + ']');
  if (!ok) bad++;
}

// A. The page is ready at once and its own flow fills the token: one click, no second one.
{
  const r = run(50, 300);
  r.advance(99);   const a = r.clicksNow();
  r.advance(100);  const b = r.clicksNow();
  r.advance(4000); const c = r.clicksNow();
  check('ready page: no click before the poll, one at 100 ms', a === 0 && b === 1, 'at 99/100 ms: ' + a + '/' + b);
  check('ready page: the flow filled the token, so no second click', c === 1, 'clicks by 4 s: ' + c);
  check('ready page: nothing posted by the app', r.ret === 'click mode, nothing posted by the app', r.ret);
  check('ready page: the password was written', r.pw._v === 'secret123', 'pw set');
}

// B. The click does nothing at all: no token, still the same page. One more click, then it stops.
{
  const r = run(50, null);
  r.advance(1000); const a = r.clicksNow();
  r.advance(1900); const b = r.clicksNow();
  r.advance(6000); const c = r.clicksNow();
  check('dead click: the first click lands at 100 ms', a === 1, 'clicks by 1 s: ' + a);
  check('dead click: a second click about 1.8 s later', b === 2, 'clicks by 1.9 s: ' + b);
  check('dead click: it stops at two clicks', c === 2, 'clicks by 6 s: ' + c);
  check('dead click: the log line the app reads says so', r.stateNow() === 'clicked-again', String(r.stateNow()));
}

// C. The page binds late: the click waits for it instead of firing into nothing.
{
  const r = run(900, 200);
  r.advance(800);  const a = r.clicksNow();
  r.advance(1000); const b = r.clicksNow();
  r.advance(4000); const c = r.clicksNow();
  check('late page: no click while nothing is bound', a === 0, 'clicks by 800 ms: ' + a);
  check('late page: the click lands once the handler is there', b === 1, 'clicks by 1 s: ' + b);
  check('late page: and no second click', c === 1, 'clicks by 4 s: ' + c);
}

// D. A page that never binds anything still gets one click, at the two second cap.
{
  const r = run(999999, 200);
  r.advance(1900); const a = r.clicksNow();
  r.advance(2100); const b = r.clicksNow();
  check('never-ready page: no click before the cap', a === 0, 'clicks by 1.9 s: ' + a);
  check('never-ready page: one click at the two second cap', b === 1, 'clicks by 2.1 s: ' + b);
}

console.log(bad === 0 ? 'PASS click timing: readiness poll, one click, one retry only when nothing happened'
                      : bad + ' FAILED');
process.exit(bad === 0 ? 0 : 1);
