// 4.5.7 auto-login script, tested outside the phone.
// Same case as the phone: Login button and Frm_Logintoken OUTSIDE the form,
// FakePasPassword decoy inside it, manual tap works. The script must click
// the real button (never f.submit()), keep the decoy empty, replay the
// manual event order, and retry once only if no submit happened.
// Usage: node click-timing.js <extracted-script.js>
const fs = require('fs');
const code = fs.readFileSync(process.argv[2], 'utf8');
let bad = 0;
function check(what, ok, detail) {
  console.log((ok ? 'PASS ' : 'FAIL ') + what + ' [' + detail + ']');
  if (!ok) bad++;
}
function run(opts) {
  let now = 0; const timers = []; const events = [];
  let clicks = 0, submits = 0;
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
    return { id, name, value: '', type: type || 'text', disabled: false, form: null,
      tagName: 'INPUT', textContent: '', className: '',
      focus() { events.push(id + ':focus'); }, blur() { events.push(id + ':blur'); },
      scrollIntoView() {},
      getBoundingClientRect() { return { width: 80, height: 30 }; },
      getAttribute() { return null; },
      dispatchEvent(e) { events.push(id + ':' + e.type); },
      click() { clicks++; events.push(id + ':click'); if (opts.onClick) opts.onClick(); } };
  }
  const pw = mk('Frm_Password', 'Frm_Password', 'password');
  const us = mk('Frm_Username', 'Frm_Username');
  const fake = mk('FakePasPassword', 'FakePasPassword', 'password');
  const tk = mk('Frm_Logintoken', 'Frm_Logintoken', 'hidden');
  const btn = mk('loginBtn', 'login', 'button'); btn.textContent = 'Login';
  const anchor = mk('loginLink', 'login', ''); anchor.tagName = 'A'; anchor.textContent = 'Login';
  const form = { method: 'get', action: '/', contains: e => e === pw,
    setAttribute() {}, addEventListener(t, fn) { form._submit = fn; },
    submit() { submits++; } };
  pw.form = form; us.form = form; fake.form = form;
  global.HTMLInputElement = function () {};
  global.HTMLInputElement.prototype = { get value() { return this._v; },
    set value(v) { this._v = v; } };
  global.Event = function (t) { this.type = t; };
  global.window = {};
  global.location = { href: 'http://127.0.0.1:1/', pathname: '/', search: '' };
  global.history = { replaceState() {} };
  global.document = { readyState: 'complete', body: { contains: () => true },
    getElementById: id => ({ Frm_Password: pw, Frm_Username: us,
      Frm_Logintoken: tk })[id] || null,
    querySelector: sel => (sel.indexOf('oken') >= 0 ? tk : null),
    querySelectorAll: sel => {
      if (sel.indexOf('Fake') >= 0) return [fake];
      if (sel.indexOf('input,button') >= 0)
        return opts.noButton ? [us, pw, fake] : [us, pw, fake, anchor, btn];
      return [];
    } };
  if (opts.tokenAt != null)
    timers.push({ fn: () => { tk.value = '12345678'; }, at: opts.tokenAt });
  const ret = eval(code)('admin', 'secret123', true);
  return { advance, events, pw, fake, tk, form, ret,
    clicks: () => clicks, submits: () => submits,
    state: () => global.window.__ml_state };
}
{
  const r = run({ tokenAt: 1000, onClick: () => { if (r.form._submit) r.form._submit(); } });
  r.advance(1900);
  check('no click before 2s manual-equivalent wait', r.clicks() === 0, r.clicks());
  r.advance(2500);
  check('real outside-form Login button clicked once', r.clicks() === 1, r.clicks());
  check('never f.submit()', r.submits() === 0, r.submits());
  check('decoy FakePasPassword left empty', !r.fake._v, String(r.fake._v));
  check('password filled', r.pw._v === 'secret123', 'pw');
  check('form forced POST', r.form.method === 'post', r.form.method);
  const seq = r.events.join(',');
  check('manual event order on button',
    seq.indexOf('loginBtn:mousedown') >= 0
      && seq.indexOf('loginBtn:mousedown') < seq.indexOf('loginBtn:mouseup')
      && seq.indexOf('loginBtn:mouseup') < seq.indexOf('loginBtn:click'), seq);
  check('field events focus/input/change',
    seq.indexOf('Frm_Password:focus') < seq.indexOf('Frm_Password:input')
      && seq.indexOf('Frm_Password:input') < seq.indexOf('Frm_Password:change'), seq);
  r.advance(30000);
  check('no second click after submit', r.clicks() === 1, r.clicks());
}
{
  const r = run({ tokenAt: 500 });
  r.advance(3000);
  check('first click landed', r.clicks() === 1, r.clicks());
  r.advance(16000);
  check('one retry when click produced no submit', r.clicks() === 2, r.clicks());
  r.advance(60000);
  check('stops at two clicks, state names it',
    r.clicks() === 2 && r.state() === 'click-no-submit',
    r.clicks() + '/' + r.state());
  check('still never f.submit()', r.submits() === 0, r.submits());
}
{
  const r = run({ tokenAt: 500, noButton: true });
  r.advance(25000);
  check('no button: no click, no submit, state no-button',
    r.clicks() === 0 && r.submits() === 0 && r.state() === 'no-button',
    r.clicks() + '/' + r.submits() + '/' + r.state());
}
console.log(bad === 0 ? 'PASS click timing 4.5.7' : bad + ' FAILED');
process.exit(bad === 0 ? 0 : 1);
