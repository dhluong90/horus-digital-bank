// @ts-check
// Scenes in the back office, always with two people: the first asks, the second decides.
/** @typedef {import('./lib/stage.mjs').Stage} Stage @typedef {import('./lib/stage.mjs').Actor} Actor */
import * as customer from './customer.mjs';

const id = (/** @type {Actor} */ a, /** @type {string} */ name) => a.page.getByTestId(name);

/** @param {Stage} s @param {RegExp} title @param {{ reads?: string, sees?: string, then?: string }} [o]  `sees`: a part of the request to point at; `then`: the words after the approval */
async function secondPerson(s, title, { reads = 'The second operator reads what changes, before and after.', sees, then = 'Approved. It works at once.' } = {}) {
  await s.camera.off();
  const c = await s.person('checker', { path: '/approvals' });
  await c.film();
  await s.say(reads);
  await c.click(id(c, 'approval-row').filter({ hasText: title }).first());
  await c.see(id(c, 'diff'));
  if (sees) await c.point(id(c, sees).first());
  await c.look(1900);
  await s.hold();
  await c.click(id(c, 'approve'));
  await c.see(id(c, 'decided'));
  await s.say(then);
  await c.look(700);
  await s.camera.off();
}
/** @param {Stage} s @param {RegExp} type @param {string} daily @param {string} each @param {string} reason */
async function askLimit(s, type, daily, each, reason) {
  const m = await s.person('maker', { path: '/limits' });
  await m.film();
  await m.choose(m.page.locator('#limit-type'), type);
  await m.type(m.page.locator('#limit-daily'), daily);
  await m.type(m.page.locator('#limit-per'), each);
  await m.type(m.page.locator('#limit-reason'), reason);
  await m.click(id(m, 'send-limit'));
  await m.see(id(m, 'sent'));
  return m;
}
/** @param {Stage} s */
export async function bankCap(s) {
  const m0 = await s.person('maker', { path: '/limits' });
  await m0.film();
  await s.say('An operator asks for a lower limit: S$200.00 for one payment.');
  const m = await askLimit(s, /^Pay Anyone/, '5000', '200', 'Lower the limit for one payment');
  await m.look(500);
  await m.open('/approvals');
  await m.click(id(m, 'approval-row').filter({ hasText: /Pay Anyone/ }).first());
  await m.see(id(m, 'own-note'));
  await s.say('She cannot approve her own request.');
  await m.point(id(m, 'own-note'));
  await m.look(1200);
  await secondPerson(s, /Pay Anyone/);
  await customer.overTheCap(s);
}
/** @param {Stage} s */
export async function billCap(s) {
  const m0 = await s.person('maker', { path: '/limits' });
  await m0.film();
  await s.say('The bank sets a limit for bills: S$10.00 for one payment.');
  await askLimit(s, /^Bill/, '5000', '10', 'Limit on bill payments');
  await secondPerson(s, /Bill/);
  await customer.billOverLimit(s);
}
/** @param {Stage} s */
export async function capsByChannel(s) {
  const m = await s.person('maker', { path: '/limits' });
  await m.film();
  await s.say('One payment type can have a limit for each channel. The strictest one wins.');
  await m.point(id(m, 'cap-row').last());
  await m.look(2200);
}
/** @param {Stage} s @param {boolean} stop */
async function askSwitch(s, stop) {
  const m = await s.person('maker', { path: '/limits' });
  await m.film();
  await s.say(stop ? 'An incident. An operator asks to stop payments to accounts at other banks.' : 'The incident is over. She asks to resume them.');
  await m.click(id(m, 'form-switch'));
  await m.choose(m.page.locator('#switch-type'), 'Pay Anyone to an account');
  await m.click(m.page.getByRole('radio', { name: stop ? /Stop this payment type/ : /Resume this payment type/ }));
  if (stop) {
    await s.say('The form says what a stop does not reach.');
    await m.point(id(m, 'stop-leaves').first());
    await m.look(1800);
  }
  await m.type(m.page.locator('#switch-reason'), stop ? 'Payments to other banks are under attack' : 'The incident is closed');
  await m.click(id(m, 'send-switch'));
  await m.see(id(m, 'sent'));
  await m.look(700);
}
/** The words are those of #652. Satish starts his payment before the stop: after it his Pay page no longer offers the type. @param {Stage} s */
export async function payAnyoneSwitch(s) {
  const satish = await customer.startAnyone(s);
  await askSwitch(s, true);
  await secondPerson(s, /Stop: Pay Anyone to an account/, { then: 'Approved. “Pay Anyone to an account” is stopped.' });
  await customer.stoppedAnyone(s, satish);
  await s.breathe(6);
  await askSwitch(s, false);
  await secondPerson(s, /Resume: Pay Anyone to an account/, { reads: 'The second operator sees which stop this lifts, and why it was set.', sees: 'stop-in-force', then: 'Approved. It is running again.' });
  await customer.resumedAnyone(s);
}
/** @param {Stage} s */
export async function repair(s) {
  const row = (/** @type {Actor} */ a) => id(a, 'repair-row').filter({ hasText: s.pick(/SEED01|250\.00/, /125\.00/) }).first();
  const m = await s.person('maker', { path: '/repair' });
  await m.film();
  await s.say('One payment has no answer from the hub. It waits for a person.');
  await m.click(row(m));
  const claim = id(m, 'claim');
  if (await claim.waitFor({ timeout: 3000 }).then(() => true, () => false)) await m.click(claim);
  await s.say('An operator takes it and asks the hub what happened.');
  await m.click(id(m, 'check-hub'));
  await m.see(id(m, 'hub-latest'));
  await m.point(id(m, 'hub-latest'));
  await m.look(1300);
  await m.page.goto(m.page.url());
  await m.click(m.page.getByRole('radio', { name: s.pick(/Release the money/, /Release the money/) }));
  await m.choose(m.page.getByLabel('Reason', { exact: true }), 'Released by operations');
  await m.type(m.page.getByLabel('Note for the checker'), 'The hub has no record of it.');
  await s.say('The hub never had it, so she asks to give the money back.');
  await m.click(id(m, 'send-approval'));
  await m.see(id(m, 'case-waiting'));
  await m.look(900);
  await secondPerson(s, s.pick(/250\.00|Release/i, /125\.00|Release/i));
}
/** @param {Stage} s */
export async function trace(s) {
  const m = await s.person('maker', { path: '/search' });
  await m.film();
  await s.say('Any payment can be found by its reference.');
  await m.type(m.page.getByLabel('Reference'), s.pick('pmt_01JD0000000000000000SEED01', 'pay_01JH0042'));
  await m.click(id(m, 'search-go'));
  await m.see(id(m, 'hit'));
  await m.click(id(m, 'hit').first());
  await m.click(id(m, 'open-trace'));
  await m.see(id(m, 'step'));
  await s.say('Its trace shows each step, who did it and when.');
  await m.look(2200);
  await m.click(id(m, 'export-evidence'));
  const reason = m.page.getByLabel('Reason');
  await m.choose(reason, (await reason.locator('option').allInnerTexts())[1] ?? '');
  await m.click(id(m, 'download'));
  await m.see(id(m, 'fingerprint'));
  await s.say('It exports as one evidence file with a fingerprint.');
  await m.look(1600);
}
/** @param {Stage} s */
export async function match(s) {
  const m = await s.person('maker', { path: '/match' });
  await m.film();
  await s.say('Each day the bank compares its payments with the hub.');
  await m.see(id(m, 'match-row'));
  await m.look(1600);
  await m.click(id(m, 'match-row').first());
  await s.say('Every difference is listed. Nothing changes by itself.');
  await m.look(2400);
}
