// @ts-check
// The video as a list: which clips follow which card, and in which run each clip is recorded.
import * as c from './customer.mjs';
import * as b from './backoffice.mjs';

/** @typedef {{ id: string, run: string, ids: string, play: (s: import('./lib/stage.mjs').Stage) => Promise<void>, optional?: boolean, check?: string, group?: string }} Scene */
/**
 * UI scenes in recording order. Each run starts on its own fresh stack. `group` lets run-all.sh record a few scenes between two scripts.
 * With the bank's own settings a sixth payment of one customer to a new payee within 24 hours is held for a call. So no run has more than
 * five before a payment that must go through; moves between a customer's own accounts and payments that wait for a date do not count there.
 * The number after a scene is how many payments of Satish it makes.
 * @type {Scene[]}
 */
export const scenes = [
  { id: 'own-transfer', run: 'R1', ids: 'AT-01', play: c.ownTransfer },
  { id: 'another-bank', run: 'R1', ids: 'AT-02', play: c.anotherBank }, // 1
  { id: 'new-payee', run: 'R1', ids: 'AT-05', play: c.newPayee }, // 2; the second needs no code, which holds for the first five only
  { id: 'repeat-warning', run: 'R1', ids: 'AT-10', play: c.repeatWarning, optional: true }, // 1
  { id: 'paynow', run: 'R1', ids: 'AT-03', play: c.payNow }, // 1
  { id: 'shop-qr', run: 'R2', ids: 'AT-04', play: c.shopQr }, // 1
  { id: 'receive-paynow', run: 'R2', ids: 'AT-06', play: c.receivePayNow }, // 0, Rohan pays
  { id: 'large-payment', run: 'R2', ids: 'AT-09', play: c.largePayment }, // 1
  { id: 'repair', run: 'R2', ids: 'AT-19', play: b.repair },
  { id: 'trace', run: 'R2', ids: 'AT-20', play: b.trace },
  { id: 'pay-bill', run: 'R2', ids: 'AT-13', play: c.payBill }, // 1
  { id: 'bill-cap', run: 'R2', ids: 'AT-13', play: b.billCap, check: 'the words of the refusal' }, // 1
  { id: 'held-payment', run: 'R2', ids: 'AT-10', play: c.heldPayment, optional: true }, // 1
  { id: 'try-again', run: 'R2', ids: 'AT-16', play: c.tryAgain, check: 'the refusal and the countdown come from the real edge' },
  { id: 'type-switch', run: 'R3', ids: 'AT-11', play: b.payAnyoneSwitch, check: 'the refusal of the open payment, and the Pay page without the type' }, // 2
  { id: 'direct-debit', run: 'R3', ids: 'AT-15', play: c.directDebit },
  { id: 'bank-cap', run: 'R3', ids: 'AT-07', play: b.bankCap }, // 2
  { id: 'own-limit', run: 'R3', ids: 'AT-08', play: c.ownLimit }, // 1
  { id: 'money-lock', run: 'R6', ids: 'AT-12', play: c.moneyLock, group: 'lock' },
  { id: 'paused-customer', run: 'R6', ids: 'AT-11', play: c.pausedCustomer, group: 'block' },
  { id: 'caps-by-channel', run: 'R7', ids: 'AT-07', play: b.capsByChannel },
  { id: 'money-received', run: 'R8', ids: 'AT-18', play: c.moneyReceived },
  { id: 'returned-money', run: 'R8', ids: 'AT-24, AT-26', play: c.returnedMoney },
  { id: 'recall-request', run: 'R9', ids: 'AT-17', play: c.recallRequest, optional: true },
  { id: 'match', run: 'R9', ids: 'AT-20', play: b.match },
  { id: 'schedule', run: 'R10', ids: 'AT-14', play: c.schedule, optional: true }, // scored on its day, not now
  { id: 'xb-paynow', run: 'R11', ids: 'AT-21', play: c.xbPayNow }, // 1, before the clock of the hub moves
  { id: 'held-then-sent', run: 'R11', ids: 'AT-10', play: c.heldThenSent, check: 'the words while it is held, and that the wait was longer than the name check' }, // 1
  { id: 'overseas', run: 'R11', ids: 'AT-21', play: c.overseas, check: 'the words of the tracking, and that demo-m6 passed while its page was open' }, // 1, and 2 of demo-m6
];

/** @typedef {{ id: string, log: string, command: string, ids: string, title: string, caption: string, lines: [RegExp, string][] }} Checks */
/** Check pages. Each line must be found as a passed check in the log of the real run, or the assembly stops.
 * The words on screen are plain; they may say less than the check, never more. @type {Checks[]} */
export const checks = [
  { id: 'c-step-up', log: 'step-up', command: 'tools/demo-step-up.sh', ids: 'AT-09', title: 'What an approval covers', caption: 'An approval that comes too late sends nothing.', lines: [
    [/1 confirmed.*COMPLETED/, 'S$1,000.00 is approved with Face ID and sent'],
    [/2 expired.*STEP_UP_EXPIRED/, 'With no approval in time the payment ends and nothing is sent'] ] },
  { id: 'c-caps', log: 'm2', command: 'tools/demo-m2.sh', ids: 'AT-07', title: 'Limits by channel', caption: 'The same rules, checked at the bank’s own interface.', lines: [
    [/the proposer cannot approve their own cap|a maker cannot approve a cap/, 'The person who asks for a limit cannot approve it'],
    [/three caps in force after the second person approved/, 'Three limits work once a second person has approved them'],
    [/refused by the WEB cap on SG_FAST/, 'S$250.00 on the web is refused by the web limit'],
    [/the MOBILE S\$100\.00 cap does not apply to the web/, 'S$150.00 passes: the mobile limit does not count on the web'] ] },
  { id: 'c-own-limit', log: 'm2', command: 'tools/demo-m2.sh', ids: 'AT-08', title: 'Lower at once, raise after a wait', caption: 'A thief with the phone cannot raise the limit and pay.', lines: [
    [/lowering my own FAST limit to S\$30\.00 applies at once/, 'He lowers his limit to S$30.00 and it applies at once'],
    [/a limit above the bank maximum is refused/, 'A limit above the bank’s maximum is refused'],
    [/a raise to S\$80\.00 is accepted but waits/, 'He asks for S$80.00 and it waits'],
    [/S\$50\.00 is still refused while the raise waits/, 'S$50.00 is still refused while he waits'] ] },
  { id: 'c-checks', log: 'm2', command: 'tools/demo-m2.sh', ids: 'AT-10', title: 'Checks before the money leaves', caption: 'The bank slows some payments down, and does not say why.', lines: [
    [/a payment to a new payee in the cooling-off is refused/, 'A new device cannot pay a new payee yet'],
    [/about 12 hours from now/, 'He is told when payments open again: in about 12 hours'],
    [/a payment to an? .*account is held for a call-back/, 'A payment can be held until the bank has called'],
    [/the customer read names no reason/, 'The customer is not shown a reason'],
    [/the operator releases the hold/, 'An operator can release it'],
    [/an unanswered hold is cancelled by expiry/, 'With no answer the payment is cancelled'] ] },
  { id: 'c-screening', log: 'm2', command: 'tools/demo-m2.sh', ids: 'AT-11', title: 'Stop and check', caption: 'Every one of these changes is in the audit trail.', lines: [
    [/the maker cannot approve their own change|a maker cannot approve the change/, 'Nobody can stop a payment type alone'],
    [/switching it back on needs the second person too/, 'Switching it on again takes two people too'],
    [/a true screening hit is refused/, 'After a check, a payment can be refused'],
    [/a possible hit waits for review/, 'Or it waits until a person has looked'],
    [/every control change is in the audit trail/, 'Every change is recorded with who made it'] ] },
  { id: 'c-lock', log: 'money-lock', command: 'tools/demo-money-lock.sh', ids: 'AT-12', title: 'Locked means locked', caption: 'The money stays locked during the whole wait.', lines: [
    [/S\$10\.00 inside the available money completes/, 'Money that is not locked can still be sent'],
    [/refused as locked money/, 'A payment that needs locked money is refused'],
    [/no step-up, no unlock/, 'Without a check of who he is, nothing unlocks'],
    [/the wait is 48 hours/, 'Then it takes 48 hours'],
    [/the money stays locked during the wait/, 'Until then the money stays locked'] ] },
  { id: 'c-bills', log: 'm3', command: 'tools/demo-m3.sh', ids: 'AT-13', title: 'Bills', caption: 'A wrong bill number is caught before the money leaves.', lines: [
    [/a SINGTEL bill with a valid reference is paid/, 'A phone bill is paid'],
    [/the bank's own card is paid as a biller/, 'The bank’s own credit card is paid the same way'],
    [/check-reference refuses a wrong reference/, 'A wrong bill number is refused while he types'],
    [/a bill with a wrong reference (is refused when it is placed|ends REJECTED)/, 'It is refused again when the payment is made'] ] },
  { id: 'c-later', log: 'm3', command: 'tools/demo-m3.sh', ids: 'AT-14', title: 'Later, and every month', caption: 'The limit on the day of the payment counts.', lines: [
    [/a payment dated .* waits \(PENDING/, 'A payment for a Saturday waits for its day'],
    [/the SG_FAST cap is lowered to S\$30\.00 by maker and checker/, 'Meanwhile the bank lowers the limit to S$30.00'],
    [/the S\$60\.00 order ran on its day and was refused/, 'On its day the S$60.00 payment is refused by the new limit'],
    [/skip cancels the first payment and the second is next/, 'One month of a monthly payment can be skipped'],
    [/stop ends the plan/, 'And the whole plan can be stopped'] ] },
  { id: 'c-debit', log: 'm3', command: 'tools/demo-m3.sh', ids: 'AT-15', title: 'Direct debit, from start to end', caption: 'The customer stays in charge of who may collect.', lines: [
    [/the customer approves the request with step-up and the mandate is ACTIVE/, 'He approves the request with a check of who he is'],
    [/the debit shows under the direct debit and alerts the customer/, 'He is alerted when money is collected'],
    [/the customer cancels the mandate/, 'He cancels the direct debit'],
    [/a later debit is refused/, 'The next collection is refused'] ] },
  { id: 'c-lost', log: 'm0', command: 'tools/demo-m0.sh', ids: 'AT-16', title: 'An answer gets lost', caption: 'The bank asks again. It never pays again.', lines: [
    [/3 lost.*COMPLETED by a status query/, 'The hub’s answer is lost, so the bank asks for the outcome'],
    [/4 pending.*COMPLETED after PDNG/, 'A payment the hub first calls pending ends as completed'] ] },
  { id: 'c-window', log: 'm4', command: 'tools/demo-m4.sh', ids: 'AT-16', title: 'The hub is closed for a while', caption: 'He is told not to pay again, so nobody pays twice.', lines: [
    [/the hub is in a stand-in window/, 'The hub is in a maintenance window'],
    [/has not confirmed it and not to pay again/, 'The receipt says it is not confirmed yet, and not to pay again'],
    [/the window closes and releases the held payment/, 'The window ends and the payment goes on'],
    [/once the hub settles it the receipt reads Sent/, 'Now the receipt reads “Sent”'] ] },
  { id: 'c-recall', log: 'm4', command: 'tools/demo-m4.sh', ids: 'AT-17', title: 'Money comes back', caption: 'Money comes back once, and the customer hears about it once.', lines: [
    [/the recall request is accepted as a case/, 'The customer’s request becomes a case'],
    [/an operator approves the recall/, 'An operator approves it'],
    [/the recall went to the hub and the hub accepted it/, 'The hub accepts the recall'],
    [/one RETURN entry of S\$.* is booked/, 'The money is booked back once'],
    [/the customer is alerted once: PAYMENT_RETURNED/, 'The customer gets one alert'] ] },
  { id: 'c-credit', log: 'm4', command: 'tools/demo-m4.sh', ids: 'AT-18', title: 'Money comes in', caption: 'The same message twice does not count twice.', lines: [
    [/CREDIT_RECEIVED with the sender masked/, 'The customer is alerted, with the sender’s name masked'],
    [/the same hub message again leaves one alert and one entry/, 'The same message again adds no money and no alert'] ] },
  { id: 'c-ops', log: 'm5', command: 'tools/demo-m5.sh', ids: 'AT-19, AT-20', title: 'Operations with two people', caption: 'Finding a difference never changes a payment.', lines: [
    [/the maker cannot approve their own preparation/, 'The person who prepares a repair cannot approve it'],
    [/nothing was sent to the hub again/, 'The repair sends nothing to the hub again'],
    [/the trace shows the rule decisions with rule set and version/, 'The trace shows which version of the rules decided'],
    [/a mismatch opens a repair case/, 'A difference can be turned into a repair case'],
    [/opening the case changed no order/, 'Opening the case changes no payment'] ] },
  { id: 'c-overseas', log: 'm6', command: 'tools/demo-m6.sh', ids: 'AT-21', title: 'Pay abroad', caption: 'A rate that has run out is never used.', lines: [
    [/1 SWIFT\s+USD 1,000\.00 quoted/, 'US$1,000.00 is quoted with a firm rate and all fees'],
    [/2 PayNow INR 50,000\.00 quoted/, 'INR 50,000.00 to India by PayNow is quoted too'],
    [/3 cap.*CORRIDOR_CAP_EXCEEDED/, 'Above the limit for India it is refused'],
    [/5 expired.*FX_QUOTE_EXPIRED/, 'An expired quote is refused'],
    [/6 track .*after the hub clock moved two days/, 'The customer can follow the payment until it arrives'] ] },
  { id: 'c-new-type', log: 'at-22', command: 'demos/payments/recording/at-22.sh', ids: 'AT-22', title: 'A new payment type: Family allowance', caption: 'The bank added this type in its settings, not in code.', lines: [
    [/the app offers Family allowance/, 'The app is offered the new type'],
    [/the bank's settings file passes its checks/, 'It is a few lines in the bank’s settings, and they pass their checks'],
    [/S\$500\.00 is sent/, 'S$500.00 is sent'],
    [/S\$600\.00 is over the limit for one payment/, 'S$600.00 is over its limit for one payment'],
    [/S\$470\.00 is over the limit for the day/, 'After four payments S$470.00 is over its limit for the day'] ] },
  { id: 'c-change', log: 'config-change', command: 'tools/demo-payments.sh scene config-change', ids: 'AT-23', title: 'Change a rule while the bank runs', caption: 'No new build and no restart.', lines: [
    [/before the change: S\$.* goes through/, 'Before the change the payment goes through'],
    [/maker imports the changed rule set as a draft/, 'One person drafts a new limit of S$10.00 a day'],
    [/checker approves what maker requested/, 'A second person approves it'],
    [/the next payment follows the new version: refused/, 'The next payment is refused under the new version'],
    [/the original pay-limits is back in force/, 'The old rules are put back'],
    [/after the restore the same kind of payment goes through again/, 'And the payment goes through again'] ] },
  { id: 'c-fails', log: 'scenes', command: 'demos/payments/recording/faults.sh', ids: 'AT-24, AT-25, AT-26', title: 'When the hub fails', caption: 'In each case the customer reads the truth.', lines: [
    [/the customer is not told it was sent/, 'No answer: the customer is not told it was sent'],
    [/the payment lands in the repair queue/, 'It waits for an operator'],
    [/the customer sees the payment rejected/, 'Refused by the hub: he sees that it was not paid'],
    [/one RETURN entry is booked/, 'Sent back later: the money is booked back once'],
    [/the receipt reads the returned state in words/, 'His receipt says that it came back'] ] },
];

/** Clips after each card of ../cards.md, in the order of the video. @type {Record<number, string[]>} */
export const video = {
  1: ['own-transfer', 'another-bank'], 2: ['paynow', 'shop-qr'], 3: ['new-payee'], 4: ['receive-paynow'],
  5: ['bank-cap', 'caps-by-channel', 'c-caps'], 6: ['own-limit', 'c-own-limit'], 7: ['large-payment', 'c-step-up'],
  8: ['repeat-warning', 'held-payment', 'held-then-sent', 'c-checks'], 9: ['type-switch', 'paused-customer', 'c-screening'], 10: ['money-lock', 'c-lock'],
  11: ['pay-bill', 'bill-cap', 'c-bills'], 12: ['schedule', 'c-later'], 13: ['direct-debit', 'c-debit'],
  14: ['c-lost', 'c-window', 'try-again'], 15: ['recall-request', 'c-recall'], 16: ['money-received', 'c-credit'],
  17: ['repair', 'trace', 'match', 'c-ops'], 18: ['overseas', 'xb-paynow', 'c-overseas'], 19: ['c-new-type', 'c-change'], 20: ['returned-money', 'c-fails'],
};
