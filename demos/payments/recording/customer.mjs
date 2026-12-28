// @ts-check
// Scenes in the customer app. The steps are those of ../SCRIPT.md; the selectors are those of the acceptance run (docs/acceptance/mvp-run).
/** @typedef {import('./lib/stage.mjs').Stage} Stage @typedef {import('./lib/stage.mjs').Actor} Actor */
import { room } from './lib/budget.mjs';
import { resolve } from 'node:path';
import { raw, runScript, runStep, sleep, url } from './lib/env.mjs';

const text = (/** @type {Actor} */ a, /** @type {string | RegExp} */ t, exact = typeof t === 'string') => a.page.getByText(t, { exact }).first();
const heading = (/** @type {Actor} */ a, /** @type {string | RegExp} */ name) => a.page.getByRole('heading', { name }).first();
const nav = (/** @type {Actor} */ a, /** @type {string} */ name) => a.page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name }).first();
const sheet = (/** @type {Actor} */ a) => heading(a, /Confirm it’s you|Approve this payment/);
const done = (/** @type {Actor} */ a) => a.button('Done', { exact: true });
const notSent = (/** @type {Actor} */ a) => text(a, 'Nothing was sent');
const pay = (/** @type {Actor} */ a) => a.press('Pay', { exact: true });

/** The approval sheet. The demo takes a code in place of Face ID. @param {Actor} a */
export async function confirm(a) {
  await a.see(sheet(a));
  const code = a.page.getByLabel('Code');
  const other = a.button('Use a code instead');
  await other.or(code).first().waitFor({ timeout: 15_000 });
  if (await other.isVisible().catch(() => false)) await a.press('Use a code instead', { move: 300, after: 250 });
  await a.type(code, '246810');
  await a.press('Confirm', { exact: true, move: 260, after: 200 });
}
/** The receipt. With the bank's own settings every payment to someone who is not a saved payee asks for the code first; the mock may not. @param {Actor} a */
async function receipt(a) {
  await a.see(sheet(a).or(done(a)));
  if (await sheet(a).isVisible().catch(() => false)) await confirm(a);
  else if (!a.stage.mock) throw new Error('no code was asked for: the stack does not run on the settings of the bank profile');
  await a.see(done(a));
}
/** The bank says no. It may ask for the approval first. @param {Actor} a */
async function refused(a) {
  await a.see(sheet(a).or(notSent(a)).or(done(a)));
  if (await sheet(a).isVisible().catch(() => false)) await confirm(a);
  await a.see(notSent(a));
}
/** From Home to the amount page of a bank account. @param {Actor} a @param {string} account @param {string} name */
async function accountForm(a, account = '0123456789', name = 'Lim Mei Ling') {
  await pay(a);
  await a.press(/To an account number/);
  await a.press(/Choose a bank/);
  await a.press('DBS Bank Ltd', { after: 300 });
  await a.type(a.page.getByLabel('Account number'), account);
  await a.press('Continue');
  await a.type(a.page.getByLabel('Name on the account'), name);
  await a.press('Continue');
}
/** @param {Actor} a @param {string} digits @param {string} button */
async function send(a, digits, button) {
  await a.digits(digits);
  await a.press('Review');
  await a.look(900);
  await a.press(button, { after: 250 });
}
/** @param {Actor} a */
async function home(a) { await a.open('/'); await nav(a, 'Home').or(a.page.getByRole('navigation', { name: 'Main' })).first().waitFor(); }

/** @param {Stage} s */
export async function ownTransfer(s) {
  const a = await s.person('satish');
  await a.film();
  await s.say('Satish has two accounts at Harbour Bank.');
  await a.look(1500);
  await s.say('He moves S$100.00 from Everyday to Savings.');
  await pay(a);
  await a.press(/Between my accounts/);
  await a.look(500);
  await a.press('Continue');
  await send(a, '100', 'Move S$100.00');
  await a.see(done(a));
  await s.say('Moved. Both balances are right at once.');
  await a.look(1600);
  await a.click(done(a));
  await a.look(1300);
}
/** @param {Stage} s */
export async function anotherBank(s) {
  const a = await s.person('satish');
  await a.film();
  await s.say('He pays S$120.00 to an account at another bank.');
  await accountForm(a);
  await send(a, '120', 'Send S$120.00');
  await receipt(a);
  if (!s.mock) await a.see(a.page.locator('.kv').filter({ hasText: 'Bank reference' }));
  await s.say('Sent. The receipt carries the bank reference.');
  await a.look(2200);
}
/** @param {Stage} s */
export async function payNow(s) {
  const a = await s.person('satish');
  await a.film();
  await s.say('PayNow shows whose number it is before any money moves.');
  await pay(a);
  await a.press(/^PayNow/);
  await a.type(a.page.getByRole('textbox').first(), s.pick('91112222', '87654321'));
  await a.press('Check the name');
  const name = text(a, s.pick('T** W** M***', 'LIM S** H**'));
  await a.see(name);
  await a.point(name);
  await a.look(1400);
  await a.press('Continue');
  await send(a, '25', 'Send S$25.00');
  await receipt(a);
  await a.look(1300);
  await s.offCamera(async () => { await home(a); await pay(a); await a.press(/^PayNow/); });
  await s.say('A number that is not on PayNow stops here.');
  await a.type(a.page.getByRole('textbox').first(), '80000000');
  await a.press('Check the name');
  await a.look(2600);
  if (await a.button('Continue').isVisible().catch(() => false)) throw new Error('an unknown number could be paid');
}
/** @param {Stage} s */
export async function shopQr(s) {
  const a = await s.person('satish');
  await pay(a);
  await a.film();
  await s.say('A shop QR code. Satish pastes it instead of using the camera.');
  await a.press(/Scan or paste a QR/);
  await a.type(a.page.getByLabel('QR code text'), s.pick('00020101021226370009SG.PAYNOW010120210201912345K03010520400005303702540512.505802SG5919KOPI CORNER PTE LTD6009Singapore63044A40', 'QR-SHOP'));
  await a.press('Read the code');
  await a.see(text(a, /Kopi Corner/i));
  await s.say('The code names the shop and fixes the amount.');
  await a.look(1500);
  await a.press('Continue');
  await a.look(500);
  await a.press(/^Send S\$/);
  await receipt(a);
  await a.look(1800);
}
/** @param {Actor} a */
const openPayee = async (a) => {
  await a.click(nav(a, 'Payees'));
  await a.click(text(a, 'Rohan at DBS'));
  const go = a.button(/^Pay/);
  const five = a.button('5', { exact: true });
  await go.or(five).first().waitFor({ timeout: 10_000 });
  if (!(await five.isVisible().catch(() => false))) await a.click(go);
};
/** Three name checks in a minute reach the bank's own limit: the app says how long to wait, and the wait is cut. @param {Stage} s @param {Actor} a @param {string} button */
async function pressSend(s, a, button) {
  await a.press(button);
  const wait = a.page.getByText(/Too many name checks/);
  if (await wait.waitFor({ timeout: 1200 }).then(() => true, () => false)) {
    await s.offCamera(async () => { for (let i = 0; i < 80 && !(await a.button(button).isEnabled()); i++) await sleep(1000); });
    await a.press(button);
  }
}
/** @param {Stage} s */
export async function newPayee(s) {
  const a = await s.person('satish');
  await a.film();
  await s.say('Satish saves a new payee.');
  await a.click(nav(a, 'Payees'));
  await a.press(/Add a payee/);
  await a.type(a.page.getByLabel(/Name/).first(), 'Rohan at DBS');
  await a.press(/Choose a bank/);
  await a.press('DBS Bank Ltd', { after: 300 });
  await a.type(a.page.getByLabel('Account number'), '5550001112');
  await a.press(/Save payee/);
  await confirm(a);
  await a.see(text(a, 'Rohan at DBS'));
  await a.look(700);
  await s.breathe(4);
  await s.say('The first payment to a new payee asks him to confirm.');
  await openPayee(a);
  await a.digits('30');
  await a.press('Review');
  await a.look(1000);
  await pressSend(s, a, 'Send S$30.00');
  await confirm(a);
  await a.see(done(a));
  await a.look(1000);
  await s.breathe(4);
  await s.offCamera(async () => { await home(a); await openPayee(a); });
  await s.say('The second payment to the same payee does not.');
  await a.digits('31');
  await a.press('Review');
  await pressSend(s, a, 'Send S$31.00');
  await a.see(done(a).or(sheet(a)));
  if (await sheet(a).isVisible().catch(() => false)) throw new Error('the second payment asked for a code');
  await a.look(1800);
}
/** @param {Stage} s */
export async function repeatWarning(s) {
  const a = await s.person('satish');
  if (s.mock) {
    await accountForm(a, '4444444444', 'Rohan Nair');
    await a.digits('31'); await a.press('Review');
  } else {
    await openPayee(a);
    await a.digits('31'); await a.press('Review');
  }
  await a.film();
  await s.say('He sends the same S$31.00 to the same payee again.');
  await a.look(500);
  await pressSend(s, a, 'Send S$31.00');
  await a.see(heading(a, 'This looks like a payment you just made').or(sheet(a)));
  if (await sheet(a).isVisible().catch(() => false)) await confirm(a);
  await a.see(heading(a, 'This looks like a payment you just made'));
  await s.say('The bank stops and asks, with the earlier payment shown.');
  await a.look(1800);
  await a.press(/Don.t send it again/);
  await a.see(text(a, /You chose not to send it again/, false));
  await s.say('He says no. Nothing is sent twice.');
  await a.look(1500);
}
/** @param {Stage} s */
export async function receivePayNow(s) {
  const a = await s.person('satish');
  await a.press('Profile', { exact: true });
  await a.film();
  await s.say('Satish links his mobile number to receive money.');
  await a.press(/Receive with PayNow/);
  await a.type(a.page.getByLabel('Your mobile number or NRIC'), '91234567');
  await a.press('Link it');
  await confirm(a);
  await a.see(text(a, 'PayNow is linked'));
  await a.look(900);
  await s.breathe(5);
  await a.click(done(a));
  const r = await s.person('rohan');
  await pay(r);
  await r.press(/^PayNow/);
  await r.film();
  await s.say('Rohan types that number and sees a masked name.');
  await r.type(r.page.getByRole('textbox').first(), s.pick('91234567', '87654321'));
  await r.press('Check the name');
  await r.see(r.button('Continue'));
  await r.look(1200);
  await r.press('Continue');
  await send(r, '5', 'Send S$5.00');
  await receipt(r);
  await s.say('He pays S$5.00.');
  await r.look(900);
  await s.camera.off();
  await s.breathe(4);
  await a.open('/');
  await a.press('Profile', { exact: true });
  await a.press(/Receive with PayNow/);
  await a.film();
  await s.say('Satish removes the link.');
  await a.press('Remove link');
  await a.see(heading(a, 'Remove this link?').or(text(a, 'Nothing linked yet.')));
  if (await heading(a, 'Remove this link?').isVisible().catch(() => false)) { await a.look(600); await a.press('Remove link'); }
  await a.see(text(a, 'Nothing linked yet.'));
  await a.look(700);
  await s.camera.off();
  await r.open('/');
  await pay(r);
  await r.press(/^PayNow/);
  await r.film();
  await s.say('Now nobody can find him by that number.');
  await r.type(r.page.getByRole('textbox').first(), s.pick('91234567', '80000000'));
  await r.press('Check the name');
  await r.look(2400);
}
/** @param {Stage} s */
export async function largePayment(s) {
  const a = await s.person('satish');
  await accountForm(a);
  await a.film();
  await s.say('A large payment: S$3,000.00.');
  await send(a, '3000', 'Send S$3,000.00');
  await a.see(heading(a, 'Approve this payment'));
  await s.say('He approves this amount and this payee, and nothing else.');
  await a.look(2400);
  await confirm(a);
  await a.see(done(a));
  await a.look(1700);
}
/** @param {Actor} a @param {string} biller @param {string} reference */
async function billForm(a, biller, reference) {
  await pay(a);
  await a.press(/Pay a bill/);
  await a.press(new RegExp(biller));
  await a.type(a.page.getByRole('textbox').first(), reference);
  await a.press('Continue');
  const other = a.button(/Another amount/).or(a.page.getByRole('radio', { name: /Another amount/ })).first();
  const pad = a.button('1', { exact: true });
  await other.or(pad).first().waitFor({ timeout: 20_000 });
  if (await other.isVisible().catch(() => false)) {
    await a.click(other);
    if (await a.button('Continue').isVisible().catch(() => false)) await a.press('Continue');
  }
}
const utility = (/** @type {Stage} */ s) => s.pick(['SP Services', '1234567890'], ['Sunrise Utilities', '4821009317']);
/** @param {Stage} s */
export async function payBill(s) {
  const a = await s.person('satish');
  await a.film();
  await s.say('Satish pays his utility bill in the app.');
  const [biller, ref] = utility(s);
  await billForm(a, biller, ref);
  await send(a, '13', 'Pay S$13.00');
  await receipt(a);
  await s.say('Paid, with the bank reference on the receipt.');
  await a.look(1800);
}
/** The customer half of "a bill refused by a bank limit". @param {Stage} s */
export async function billOverLimit(s) {
  const a = await s.person('satish');
  const [biller, ref] = utility(s);
  await billForm(a, biller, ref);
  await a.film();
  await s.say('Satish tries to pay a bill of S$20.00.');
  const amount = s.pick(['20', 'Pay S$20.00'], ['5500', 'Pay S$5,500.00']);
  await send(a, amount[0], amount[1]);
  await refused(a);
  await s.say('Refused before any money moves, and he is told the limit.');
  await a.look(2200);
}
/** The customer half of the bank cap, AT-07. @param {Stage} s */
export async function overTheCap(s) {
  const a = await s.person('satish');
  await accountForm(a);
  await a.film();
  await s.say('Satish tries S$250.00.');
  const amount = s.pick(['250', 'Send S$250.00'], ['5500', 'Send S$5,500.00']);
  await send(a, amount[0], amount[1]);
  await refused(a);
  await s.say('Refused. He reads the limit and what he can still send.');
  await a.look(2300);
  await s.breathe(4);
  await s.offCamera(async () => { await home(a); await accountForm(a); });
  await s.say('S$15.00 is under the limit.');
  await send(a, '15', 'Send S$15.00');
  await receipt(a);
  await a.look(1500);
}
/** Satish fills in a payment to another bank before the bank stops the type, and leaves it open. Off camera. @param {Stage} s */
export async function startAnyone(s) {
  const a = await s.person('satish');
  await accountForm(a);
  return a;
}
/** He goes on with that payment after the stop. Then the Pay page no longer offers the type. @param {Stage} s @param {Actor} a */
export async function stoppedAnyone(s, a) {
  await a.film();
  await s.say('Satish is about to pay an account at another bank.');
  await s.hold();
  await send(a, s.pick('18', '5500'), s.pick('Send S$18.00', 'Send S$5,500.00'));
  await refused(a);
  await s.say('The bank refuses it. No money moves.');
  await a.look(2400);
  await s.offCamera(async () => {
    // The mock does not know the switch: this stands in for the bank's list, in a dry run only.
    if (s.mock) await a.page.route('**/v1/payments/methods', async (r) => { const b = await (await r.fetch()).json(); for (const m of b.data) if (m.type === 'SG_FAST_ACCOUNT') m.available = false; await r.fulfill({ json: b }); });
    await a.open('/');
    await pay(a);
    await a.see(text(a, 'Not available at your bank'));
  });
  await s.say('His Pay page now says it is not available. The other ways stay.');
  await a.point(a.button(/To an account number/));
  await a.look(2200);
}
/** @param {Stage} s */
export async function resumedAnyone(s) {
  const a = await s.person('satish');
  if (s.mock) { await a.page.unroute('**/v1/payments/methods'); await a.open('/'); }
  await accountForm(a);
  await a.film();
  await s.say('Satish can pay an account again.');
  await send(a, '19', 'Send S$19.00');
  await receipt(a);
  await a.look(1700);
}
/** @param {Stage} s */
export async function heldPayment(s) {
  const a = await s.person('satish');
  await accountForm(a, s.pick('8888000001', '6666666666'));
  await a.film();
  await s.say('Satish sends S$50.00 to someone he has not paid before.');
  await send(a, '50', 'Send S$50.00');
  await a.see(sheet(a).or(heading(a, /We will call you/)));
  if (await sheet(a).isVisible().catch(() => false)) await confirm(a);
  await a.see(heading(a, /We will call you/));
  await s.say('The bank will call him first. No money has left his account.');
  await a.look(2400);
}
/** "number|full name|masked name|bank" of the PayNow payee, given by whoever starts the recording. It is not written in this repository. */
function heldPayee() {
  const [number, name, masked, bank] = (process.env['PAYNOW_CHECK_SAME'] ?? '').split('|');
  if (!number || !name || !masked || !bank) throw new Error('PAYNOW_CHECK_SAME is not set: "number|full name|masked name|bank"');
  return { number, masked };
}
/** A PayNow payment is held, and the bank lets it go after its name check has ended. Nothing on screen or in a caption says why. @param {Stage} s */
export async function heldThenSent(s) {
  const payee = s.mock ? { number: '87654321', masked: 'LIM S** H**' } : heldPayee();
  if (!s.mock) await runStep('held-payment.sh', 'payee');
  let a = await s.person('satish');
  await pay(a);
  await a.press(/^PayNow/);
  // The mock holds payments to one account only, so the dry run adds that account. It does not list a held payment either: another one in a check stands in.
  if (s.mock) await a.page.route('**/v1/payments', (r) => (r.request().method() === 'POST' ? r.continue({ postData: JSON.stringify({ ...r.request().postDataJSON(), creditorAccount: { accountNumber: '3333333333', name: 'Lim Siew Hoon' } }) }) : r.continue()));
  const answer = (/** @type {string} */ path) => a.page.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === path && r.ok(), { timeout: 60_000 }).then((r) => r.json());
  // The number is typed before the picture starts: it stays out of the video.
  await a.type(a.page.getByRole('textbox').first(), payee.number);
  const looked = answer('/v1/payments/proxy-lookups');
  await a.press('Check the name');
  const { expiresAt } = await looked;
  await a.see(text(a, payee.masked));
  await a.film();
  await s.say('Satish pays S$56.00 by PayNow. The bank has checked the name.');
  await a.look(900);
  await a.press('Continue');
  await a.digits('56');
  await a.press('Review');
  await a.look(700);
  const made = answer('/v1/payments');
  await a.press('Send S$56.00', { after: 250 });
  const { paymentId } = await made;
  const since = Date.now();
  // Pictures for whoever repairs this scene: what the app shows after the send, on Home, and in Activity.
  const diag = (/** @type {string} */ n) => s.mock ? Promise.resolve() : a.page.screenshot({ path: resolve(raw, 'real', `held-then-sent-diag-${n}.png`) }).catch(() => {});
  await a.look(1500);
  await diag('A');
  // The list of Activity is read when the page opens, and the new payment is in it a few seconds later: open it again until the row is there.
  const held = s.mock ? /Island Telco/ : /S\$56\.00/;
  let listed = false;
  await s.offCamera(async () => {
    for (let i = 0; i < 4 && !listed; i++) {
      await home(a);
      if (i === 0) await diag('B');
      await a.press('Activity', { exact: true });
      listed = await a.button(held).first().waitFor({ timeout: 6000 }).then(() => true, () => false);
      if (i === 0) await diag('C');
    }
    if (listed) { await a.press(held); await heading(a, 'Checking your payment').waitFor({ timeout: 10_000 }).catch(() => {}); }
    await diag('D');
  });
  await s.say('It is held for a check. No money has moved.');
  if (listed) await a.point(heading(a, 'Checking your payment'));
  await a.look(1500);
  await s.hold();
  await s.forget('satish');
  if (s.mock) await fetch('http://127.0.0.1:18110/__release-hold', { method: 'POST' });
  else {
    // The bank decides only after the name check has ended, which is the harder case: the name is checked again.
    await sleep(Math.max(0, Date.parse(expiresAt) + 5000 - Date.now()));
    await runStep('held-payment.sh', 'release', paymentId);
  }
  await s.gap(since);
  a = await s.person('satish');
  const banner = a.button(/^Confirm (it’s you to send )?S\$56\.00/);
  await banner.waitFor({ timeout: 40_000 });
  let confirmations = 0;
  a.page.on('request', (r) => { if (r.method() === 'POST' && new URL(r.url()).pathname === `/v1/payments/${paymentId}/step-up`) confirmations += 1; });
  await a.film();
  await s.say('The bank let it go. He opens the app again, and Home shows it.');
  await a.point(banner);
  await a.look(1500);
  await s.hold();
  await a.click(banner);
  await a.see(heading(a, 'Waiting for you'));
  await s.say('He sees until when he can confirm.');
  await a.point(text(a, 'Confirm by'));
  await a.look(1300);
  await s.hold();
  await a.press('Confirm it’s you');
  await a.see(sheet(a));
  await s.say('He confirms it with his code.');
  await confirm(a);
  await a.see(a.page.getByRole('heading', { name: 'Sent', exact: true }));
  await s.say('Now it is sent.');
  await a.look(1500);
  const row = s.mock ? /Ben L/ : /S\$56\.00/; // the list of the mock never changes
  await s.offCamera(async () => {
    await sleep(s.mock ? 0 : 10_000);
    await home(a);
    if (await banner.count() > 0) throw new Error('the payment still waits on Home');
    await a.press('Activity', { exact: true });
    await a.button(row).waitFor();
  });
  const rows = await a.page.getByRole('button', { name: row }).count();
  if (rows !== 1 || confirmations !== 1) throw new Error(`sent once is not true: ${rows} rows, ${confirmations} confirmations`);
  await s.say('Sent once: one payment in his activity.');
  await a.point(a.button(row));
  await a.look(1800);
}
/** @param {Stage} s */
export async function ownLimit(s) {
  const a = await s.person('satish');
  await a.press('Profile', { exact: true });
  await a.film();
  await s.say('Satish lowers his own daily limit for bills to S$10.00.');
  await a.press(/^Limits/);
  await a.look(900);
  await a.press(/^Bills/);
  await a.digits('10');
  await a.press('Save limit');
  await a.see(text(a, 'Your new limit is set'));
  await a.look(1300);
  await s.offCamera(async () => { await home(a); const [biller, ref] = utility(s); await billForm(a, biller, ref); });
  await s.say('It applies at once. A bill of S$20.00 is refused.');
  const amount = s.pick(['20', 'Pay S$20.00'], ['5500', 'Pay S$5,500.00']);
  await send(a, amount[0], amount[1]);
  await refused(a);
  await a.look(2200);
}
/** @param {Stage} s */
export async function directDebit(s) {
  const a = await s.person('satish');
  await pay(a);
  await a.film();
  await s.say('An insurer asks to collect from his account.');
  await a.press(/Direct debits/);
  await a.look(700);
  await a.press(s.pick(/Harbour Life|Asks to collect/, /Asks to collect|Greatline/));
  await a.see(text(a, /Most each time/, false));
  await s.say('He sees the most it can take each time, and approves.');
  await a.look(1700);
  await a.press('Approve', { exact: true });
  await confirm(a);
  await a.see(text(a, 'Direct debit approved'));
  await a.look(1900);
}
/** @param {Stage} s */
export async function moneyLock(s) {
  const a = await s.person('satish');
  await a.press('Profile', { exact: true });
  if (s.mock) {
    await a.press(/^Money Lock/);
    await a.film();
    await s.say('S$3,000.00 of his money is locked.');
    await a.look(2000);
    return;
  }
  await a.film();
  await s.say('S$3,000.00 is locked. Unlocking takes 48 hours.');
  await a.press(/^Money Lock/);
  await a.see(text(a, /It unlocks on .* Until then it stays locked\./, false));
  await a.look(2200);
  await s.offCamera(async () => { await home(a); await pay(a); await a.press(/Between my accounts/); await a.press('Continue'); });
  await s.say('He tries to move S$2,500.00.');
  await send(a, '2500', 'Move S$2,500.00');
  await a.see(heading(a, 'Some of your money is locked'));
  await s.say('Locked money cannot leave, not even to his own account.');
  await a.look(2400);
}
/** @param {Stage} s */
export async function pausedCustomer(s) {
  const a = await s.person('satish');
  await pay(a);
  await a.press(/Between my accounts/);
  await a.press('Continue');
  await a.film();
  await s.say('Two operators have paused all payments of Satish.');
  const amount = s.pick(['15', 'Move S$15.00'], ['3500', 'Move S$3,500.00']);
  await send(a, amount[0], amount[1]);
  await refused(a);
  await s.say('He is told, with no reason given. Nothing is sent.');
  await a.look(2200);
}
/** @param {Stage} s */
export async function schedule(s) {
  const a = await s.person('satish');
  const [biller, ref] = utility(s);
  await billForm(a, biller, ref);
  await a.digits('45');
  await a.film();
  await s.say('Satish picks a later date for a bill.');
  await a.press(/^Today/);
  await a.click(a.page.getByRole('radio', { name: /On a date/ }));
  await a.press('Later month');
  await a.click(a.page.locator('.cal button.d').nth(9));
  await a.press('Done');
  await a.look(500);
  await a.press('Review');
  await a.look(1100);
  await a.press(/^Schedule S\$/);
  await a.see(sheet(a).or(heading(a, /^Goes on/)));
  if (await sheet(a).isVisible().catch(() => false)) await confirm(a);
  await a.see(heading(a, /^Goes on/));
  await s.say('It waits for its day. No money moves before that.');
  await a.look(1600);
  await a.press('See upcoming payments');
  await a.look(1900);
}
/** @param {Stage} s */
export async function recallRequest(s) {
  const a = await s.person('satish');
  await a.press('Activity', { exact: true });
  await a.film();
  await s.say('Satish paid the wrong amount and asks for it back.');
  await a.click(a.button(s.pick(/^Lim M/, /Ben L\*\*\*/)));
  await a.look(600);
  await a.press('Ask for it back');
  await a.click(a.page.getByRole('radio', { name: 'I paid the wrong amount' }));
  await a.press('Send request');
  await a.see(sheet(a).or(text(a, 'Request sent')));
  if (await sheet(a).isVisible().catch(() => false)) await confirm(a);
  await a.see(text(a, 'Request sent'));
  await s.say('The request goes to an operator. He can follow it.');
  await a.look(1300);
  await a.press('See your request');
  await a.look(1900);
}
/** @param {Stage} s */
export async function moneyReceived(s) {
  const a = await s.person('satish');
  await a.film();
  await s.say('Money came in from another bank.');
  await a.press(/Alerts/);
  await a.look(900);
  if (!s.mock) await a.point(text(a, /Money received/, false));
  await s.say('One alert, with the sender’s name masked.');
  await a.look(1500);
  await s.offCamera(async () => { await home(a); });
  await s.say('It is in his activity too, read from the bank’s books.');
  await a.press('Activity', { exact: true });
  await a.look(2300);
}
/** @param {Stage} s */
export async function returnedMoney(s) {
  const a = await s.person('satish');
  await a.press(/Alerts/);
  await a.film();
  await s.say('The hub sent a payment back after it was settled.');
  if (!s.mock) await a.point(text(a, /It came back/, false));
  await a.look(2000);
  await s.offCamera(async () => { await home(a); await a.press('Activity', { exact: true }); });
  const checking = text(a, /Checking your payment|In progress/, false);
  if (await checking.isVisible().catch(() => false)) await a.point(checking);
  await s.say('A payment with no answer says so. It never says “sent”.');
  await a.look(1800);
}
/**
 * One payment abroad from the first tap to the end of its tracking. The tracking moves with the clock of the simulated hub, and only
 * tools/demo-m6.sh may move it (it stops when the clock is ahead already). So the payment is sent first, demo-m6 runs off camera while
 * the tracking page stays open, and then the page shows where the money is. @param {Stage} s
 */
export async function overseas(s) {
  const a = await s.person('satish');
  await pay(a);
  await a.film();
  await s.say('Satish sends US$500.00 to the United States.');
  await a.press(/Overseas/);
  await a.press(/United States/);
  const fill = async (/** @type {string} */ label, /** @type {string} */ value) => a.type(a.page.getByLabel(label), value);
  await fill('Full name, as on their account', 'Maria Gonzalez');
  await s.offCamera(async () => {
    await fill('Town or city', 'Miami');
    await fill('Account number', '0012 3456 7890');
    await fill('Bank code (SWIFT)', 'BOFAUS3N');
    await fill('Routing number', '026009593');
  });
  await s.say('He gives the bank details and the purpose.');
  await a.look(1500);
  await a.press('Continue');
  await a.click(a.page.getByRole('radio', { name: 'Education fees' }));
  await s.hold();
  await a.press('Continue');
  await a.digits('500');
  await a.press('Get my rate');
  // From here the rate holds for two minutes, and the bank looks at it again when he approves.
  await a.see(heading(a, 'Your quote'));
  await s.say('He sees the rate, how long it holds, and every fee.');
  await a.look(1500);
  await a.point(text(a, 'Overseas banks'));
  await a.look(1500);
  await a.click(a.page.getByRole('radio', { name: /I pay all the fees/ }));
  await s.say('He chooses to pay all the fees himself.');
  await s.hold();
  await a.press('Continue');
  await a.see(heading(a, 'Check who gets it'));
  await s.say('He checks who gets it. The bank shows only part of the details.');
  await a.point(a.page.locator('.maskedview'));
  await s.hold();
  await a.press('Confirm and pay');
  await a.see(sheet(a));
  await s.say('He approves this payment.');
  await s.hold();
  await confirm(a);
  await a.see(a.button('Track this payment'));
  await s.say('The bank says when it should arrive.');
  await s.hold();
  await a.press('Track this payment');
  const step = (/** @type {string | RegExp} */ title) => a.page.locator('.tline li').filter({ hasText: title }).first();
  await a.see(step(/^Sent/));
  await s.say('He can follow it. First step: sent.');
  await a.look(1800);
  await s.offCamera(async () => {
    if (s.mock) for (let i = 0; i < 2; i++) await fetch('http://127.0.0.1:18110/__m6/advance', { method: 'POST' });
    else { await room(10); await runScript('m6', 'tools/demo-m6.sh'); }
    // The page reads the steps again when the customer comes back to it, as a browser tells it here.
    await a.page.evaluate(() => { window.dispatchEvent(new Event('visibilitychange')); });
    await step(/^Credited/).waitFor({ timeout: 30_000 });
  });
  await s.say('The demo clock moves on two days. The money was credited.');
  await a.point(step(/^Credited/));
  await a.look(2600);
}
/** One payment to India by a PayNow link: the name is shown masked, then the rate, the code and "Arrived". No steps are listed for it, by design. @param {Stage} s */
export async function xbPayNow(s) {
  const a = await s.person('satish');
  await pay(a);
  await a.film();
  await s.say('Satish sends rupees to India with a PayNow link.');
  await a.press(/Overseas/);
  await a.press(/India/);
  await a.press(/PayNow link/);
  await a.type(a.page.getByLabel('Mobile number'), '+919876543210');
  await a.press('Continue');
  const who = a.page.getByTestId('lookup-name');
  await a.see(who);
  await s.say('The bank shows whose number it is, with the name masked.');
  await a.point(who);
  await a.look(1200);
  await a.press('Continue');
  await a.digits('1000');
  await a.press('Get my rate');
  await a.see(heading(a, 'Your quote'));
  await s.say('He sees the rate, held for him, and what he pays.');
  await a.look(1600);
  await a.press('Continue', { exact: true });
  await a.see(heading(a, 'Check who gets it'));
  await a.look(1000);
  await a.press('Confirm and pay');
  await s.say('He approves with his code.');
  await confirm(a);
  const arrived = text(a, 'Arrived', true);
  await a.see(arrived);
  await s.say('Arrived.');
  await a.look(1800);
}
/** The minute's commands are used up before the camera starts, with requests that book nothing. The refusal is the edge's own. @param {Stage} s */
export async function tryAgain(s) {
  const a = await s.person('satish');
  await pay(a);
  await a.press(/Between my accounts/);
  await a.press('Continue');
  await a.digits('20');
  await a.press('Review');
  if (!s.mock) {
    for (let i = 0; i < 14; i++) {
      const r = await a.page.request.post(`${url.customer}/v1/payments/none/duplicate-answer`, { data: {}, headers: { 'Idempotency-Key': `rec-${Date.now()}-${i}` } });
      if (r.status() === 429) break;
      if (i === 13) throw new Error('the edge did not refuse after 14 commands');
    }
  }
  await a.film();
  await s.say('Too many tries in one minute: the bank asks him to wait.');
  await a.press('Move S$20.00', { after: 250 });
  if (s.mock) { await a.see(done(a)); return; }
  await a.see(text(a, /Too many tries/, false));
  await a.look(600);
  const again = a.button(/^Try again/);
  await s.offCamera(async () => { for (let i = 0; i < 90 && !(await again.isEnabled()); i++) await sleep(500); });
  await s.say('When the wait is over he tries again, and it goes through once.');
  await a.look(1000);
  await a.click(again);
  await a.see(done(a));
  await a.look(1700);
}
