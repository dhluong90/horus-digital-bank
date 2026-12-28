// A stand-in for the edge, customer-bff and payments-bff, used when the real stack is not running.
// It follows experience/*/api/openapi.yaml: cookie session, accounts, idempotent POST /v1/payments (202),
// server-sent events on /v1/payments/stream and the polling resource. Seed data: Satish, SGD 5,000 and SGD 10,000.
// Daily limit SGD 3,000 across the day; a LIMIT_EXCEEDED rejection carries the `limit` object (payments-bff contract).
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import { randomBytes } from 'node:crypto';
import { createM4, progress } from './mock-m4.mjs';
import { createM6, XB_PROXIES } from './mock-m6.mjs';
import { paymentTypeNames, shippedMethodList } from './shipped-methods.mjs';

const PORT = Number(process.env.MOCK_PORT ?? 8099);
const DAILY_LIMIT = 300000;
const DAY_MS = 86_400_000;
const SGT_MS = 8 * 3_600_000;
/** The next midnight in Singapore (UTC+8, no daylight saving), as RFC 3339. */
const nextSgMidnight = () => new Date(Math.floor((Date.now() + SGT_MS) / DAY_MS) * DAY_MS + DAY_MS - SGT_MS).toISOString();
const sgd = (amountMinor) => ({ currency: 'SGD', amountMinor });
const EDGE = 'http://127.0.0.1';
const sgdText = (minor) => `S$${(minor / 100).toLocaleString('en-SG', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
const ulid = () => randomBytes(13).toString('hex').toUpperCase().slice(0, 26);

let accounts;
// Pay anyone (#297): FAST banks as seeded in payments V8, payees, step-up. Step-up proof accepted: STEP_UP_CODE.
const STEP_UP_CODE = '246810';
// The ways to pay come from the shipped payments-bff configuration (#680), so this list cannot offer more than the bank does:
// the names and the way to pay of the types the bank added (#682), and whether it offers direct debits (#681).
const SHIPPED = readFileSync(new URL('../../../experience/payments-bff/src/main/resources/application.yml', import.meta.url), 'utf8');
const PROFILE = readFileSync(new URL('../../../profiles/bank-a/profile.yaml', import.meta.url), 'utf8');
const METHODS = shippedMethodList(SHIPPED, PROFILE);
const NAMES = paymentTypeNames(SHIPPED);
/** The channel types paid like PayNow, and the payment type payments runs each as. */
const PAID_LIKE_PAYNOW = new Map(METHODS.data.filter((m) => m.paidLike === 'PAYNOW_PROXY').map((m) => [m.type, Object.keys(NAMES).find((k) => NAMES[k] === m.displayName)]));
// The limits payments applies to them: the rows of process/payment-process rules/pay-limits.yaml (LIM-FAMILY-ALLOWANCE).
const TYPE_LIMITS = { SG_FAMILY_ALLOWANCE: { perPayment: 50000, daily: 200000 } };
const usedByType = new Map();
// HORUSSGSG regex follows services/payments migration V12 (accepts the core format NNN-NNNNNN-N).
const BANKS = [
  { bankCode: 'DBSSSGSG', bankName: 'DBS Bank Ltd', bic: 'DBSSSGSG', accountFormatRegex: '^[0-9][0-9-]{7,14}[0-9]$', minLength: 9, maxLength: 16, active: true },
  { bankCode: 'OCBCSGSG', bankName: 'OCBC Bank', bic: 'OCBCSGSG', accountFormatRegex: '^[0-9]{10,12}$', minLength: 10, maxLength: 12, active: true },
  { bankCode: 'HORUSSGSG', bankName: 'Horus Digital Bank', bic: 'HORUSSGSG', accountFormatRegex: '^(acc_[0-9A-Z]{26}|[0-9]{10,14}|[0-9]{3}-[0-9]{6}-[0-9])$', minLength: 10, maxLength: 30, active: true },
];
// PayNow and QR (#297 part 2). The stand-in answers like payments-bff: masked names, opaque lookup ids, no account data.
const PROXIES = {
  PAYNOW_MOBILE: { '+6587654321': ['LIM S** H**', '+65 ****4321'], '+6591111111': ['TAN A** B**', '+65 ****1111'], '+6591112222': ['NUR A** S**', '+65 ****2222'] },
  PAYNOW_NRIC: { S1234567D: ['BEN L*M', 'S****567D'] },
  PAYNOW_UEN: { '201912345K': ['MERLION CAFE PTE LTD', '2019****5K'] },
};
const QRS = {
  'QR-SHOP': { merchantName: 'Kopi Corner', amount: sgd(450), reference: 'INV-1001', amountEditable: false },
  'QR-OPEN': { merchantName: 'Ben Lim', amountEditable: true },
};
const lookups = new Map();
/** The PayNow link abroad each name check was made for; the services match it with the payment. */
const xbValues = new Map();
let registrations = [];
const HOLDERS = { 1003000015: 'Rohan N***' };
// What the services ask of a payment to an account (#744). This bank fills in the holder's name itself, from a name check that still counts or
// for a payee the customer saved, and ignores the text of the app. Any other bank's account needs a full name: ExternalCreditor of payment-process.
const OWN_BANK = 'HORUSSGSG';
const TYPED_NAME = /^[\p{L}\p{M}\p{N} .,'/&()-]{1,140}$/u;
const CHECK_COUNTS_MS = 900_000;
const nameChecks = new Map();
function refuseCreditor(b) {
  const to = b.creditorAccount;
  if (!to?.accountNumber || !to.bankCode) return [422, 'VALIDATION_FAILED'];
  if (to.bankCode.toUpperCase() !== OWN_BANK) return TYPED_NAME.test(to.name ?? '') ? null : [422, 'VALIDATION_FAILED'];
  const saved = payees.some((x) => x.payeeId === b.payeeId && x.accountId === to.accountNumber && x.bankCode === OWN_BANK);
  return saved || (nameChecks.get(to.accountNumber) ?? 0) > Date.now() ? null : [422, 'NAME_CHECK_REQUIRED'];
}
let payees = [];
// Money Lock (#308): the stand-in holds the locks and computes Available the way payments does (balance less the active locks).
const UNLOCK_WAIT_HOURS = 48;
let moneyLocks = [];
let releasedLocks = [];
const challenges = new Map();
const tokens = new Set();
/** What each token was confirmed for: the action and its binding. */
const tokenFor = new Map();
const stepUpPaid = new Set();
let usedToday = 0;
// Customer limits (#308, screens 04 to 10): payments computes every figure; the stand-in only holds them. Raising needs a step-up token and waits.
const RAISE_WAIT_HOURS = 24;
const LIMIT_MAX = { SG_P2P: 500000, SG_FAMILY_ALLOWANCE: 200000, SG_FAST: 500000, BILL_PAYMENT: 200000 };
let customerLimits = [];
/** At or above this a payment is signed (the amount and payee shown); below it, and for a new payee, it is a plain step-up. */
const SIGNING_FROM = 300000;
/** The step-up rule set asks for the code from here, also for a known payee. */
const CODE_FROM = 100000;
const COOLING_ACCOUNT = '7777777777';
// Call-back hold (#304): this payee holds the payment for a call (it stays PENDING and carries `hold`); the next one ends it HOLD_CANCELLED.
const HOLD_ACCOUNT = '6666666666';
// Held for a check by the bank's staff (#674): it stays PENDING and carries nothing that says so.
const CHECK_ACCOUNT = '3333333333';
const HOLD_CANCELLED_ACCOUNT = '5555555555';
// Repeat warning (#303): this payee's payments wait for the answer, with the customer's own earlier payment (masked payee, amount, time). A bill with this reference does the same, with the biller in full.
const DUPLICATE_ACCOUNT = '4444444444';
/** As in the services, these outcomes come before the code: the customer is asked for it once, after them. */
const BEFORE_CODE = new Set([COOLING_ACCOUNT, HOLD_ACCOUNT, CHECK_ACCOUNT, HOLD_CANCELLED_ACCOUNT, DUPLICATE_ACCOUNT]);
/** The kind of code a payment still needs once such an outcome is over. */
const codeDue = new WeakMap();
// Bills, pay later, repeats (#310 to #312) and direct debits (#313, #314, contract of #509).
const BILLERS = [
  { billerCode: 'OWN-CARD', billerName: 'Harbour Platinum Card', kind: 'OWN_CARD', referenceRegex: '^[0-9]{16}$', referenceCheck: 'LUHN' },
  { billerCode: 'OWN-LOAN', billerName: 'Harbour Home Loan', kind: 'OWN_LOAN', referenceRegex: '^[0-9]{10}$' },
  { billerCode: 'SUNRISE', billerName: 'Sunrise Utilities', kind: 'UTILITY', referenceRegex: '^[0-9]{10}$' },
  { billerCode: 'ISLAND', billerName: 'Island Telco', kind: 'UTILITY', referenceRegex: '^[A-Z]{2}[0-9]{8}$' },
  { billerCode: 'BAYFRONT', billerName: 'Bayfront Town Council', kind: 'UTILITY', referenceRegex: '^[0-9]{10}$' },
  { billerCode: 'NORTHSHORE', billerName: 'Northshore Water, Gas and Electricity Services', kind: 'UTILITY', referenceRegex: '^[0-9]{10}$' },
];
let instructions = [];
let mandates = [];
/** Direct-debit commands by Idempotency-Key: a replay answers what the first one did, as payments-bff does. */
const mandateKeys = new Map();
const planKeys = new Map();
/** Payment n (from 1) of a plan, before the calendar: counted from the first day asked for, a short month ends on its last day. */
const planDay = (first, frequency, interval, n) => {
  const d = new Date(`${first}T00:00:00Z`);
  const by = (n - 1) * interval;
  if (frequency === 'WEEKLY') { d.setUTCDate(d.getUTCDate() + 7 * by); return d.toISOString().slice(0, 10); }
  const day = d.getUTCDate();
  d.setUTCDate(1);
  d.setUTCMonth(d.getUTCMonth() + by * (frequency === 'YEARLY' ? 12 : 1));
  d.setUTCDate(Math.min(day, new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 0)).getUTCDate()));
  return d.toISOString().slice(0, 10);
};
/** The working day payment n runs, or undefined when the plan has ended before it. */
const planRun = (i, n) => { const day = planDay(i.first, i.frequency, i.interval, n); return (i.count && n > i.count) || (i.endDate && day > i.endDate) ? undefined : workingDay(day); };
const dayIn = (tz) => new Intl.DateTimeFormat('en-CA', { timeZone: tz }).format(new Date());
/** The bank's calendar of the stand-in: Saturday and Sunday go to Monday. */
const workingDay = (iso) => { const d = new Date(`${iso}T00:00:00Z`); while (d.getUTCDay() % 6 === 0) d.setUTCDate(d.getUTCDate() + 1); return d.toISOString().slice(0, 10); };
const MAX_DAYS_AHEAD = 366;
const addDays = (iso, n) => { const d = new Date(`${iso}T00:00:00Z`); d.setUTCDate(d.getUTCDate() + n); return d.toISOString().slice(0, 10); };
/** The first payment of a plan while it still waits for its day: it is the plan's next one, so stop, skip and a new amount reach it. */
const waitingFirst = (i) => { const p = i.nextOccurrence === 1 ? payments.get(i.order) : undefined; return p?.runsOn && p.status === 'PENDING' ? p : undefined; };
const cancelWaiting = (p) => { delete p.runsOn; Object.assign(p, { status: 'REJECTED', reasonCode: 'SCHEDULE_CANCELLED', reasonMessage: 'Cancelled.' }); };
/** Moves a plan past its next payment, as after a skip or a run. */
const advance = (i) => { i.nextOccurrence += 1; const next = planRun(i, i.nextOccurrence); if (next) i.nextRun = next; else { i.status = 'COMPLETED'; delete i.nextRun; } };
/** Like payments: only a day after today waits. A plan dated today makes its first payment at once. */
const waits = (p) => !!p.scheduledFor && workingDay(p.scheduledFor) > dayIn('Asia/Singapore');
/** A payment for a later day waits PENDING with the day it was asked for; a repeat also starts a plan the server lists. */
function markScheduled(p) {
  // Payments refuses the day when it makes the order, so the payment ends REJECTED.
  const today = dayIn('Asia/Singapore');
  const refused = p.scheduledFor < today ? 'EXECUTION_DATE_IN_PAST' : p.scheduledFor > addDays(today, MAX_DAYS_AHEAD) ? 'EXECUTION_DATE_TOO_FAR' : null;
  if (refused) { Object.assign(p, { status: 'REJECTED', reasonCode: refused, reasonMessage: 'Not sent.' }); return push(p); }
  p.status = 'PENDING';
  delete p.authentication;
  if (waits(p)) p.runsOn = workingDay(p.scheduledFor);
  if (p.recurrence) {
    const r = p.recurrence;
    instructions.unshift({ instructionId: `sti_${ulid()}`, status: 'ACTIVE', paymentType: p.type, fromAccountId: p.fromAccountId, amount: p.amount, payeeLabel: p.billerCode ?? `••••${p.creditor.accountNumber.slice(-4)}`, payeeName: BILLERS.find((x) => x.billerCode === p.billerCode)?.billerName ?? maskName(payeeOf(p)), frequency: r.frequency, interval: r.interval ?? 1, ...(r.count ? { count: r.count } : {}), ...(r.endDate ? { endDate: r.endDate } : {}), nextOccurrence: waits(p) ? 1 : 2, first: p.scheduledFor, order: p.paymentId });
    const run = planRun(instructions[0], instructions[0].nextOccurrence);
    if (run) instructions[0].nextRun = run; else instructions[0].status = 'COMPLETED';
  }
  if (!waits(p)) return finishFast(p);
  push(p);
}
const payments = new Map();
const keys = new Map();
const streams = new Set();
let phoneNew = null;
// How often the held list was read since the last reset: the tests count what a screen asks the bank.
let heldReads = 0;
const m6 = createM6({ checkOf: (id) => (lookups.has(id) ? { ...lookups.get(id), value: xbValues.get(id) } : null), push: (p) => push(p), pushTracking: (paymentId) => send('payment.tracking', { paymentId }), tokens, challenges, ulid });
const m4 = createM4({ abroad: () => m6.asOrders(payments), made: (id) => madeHere(payments.get(id)) });
const sessions = new Set();
const maskName = (n) => n?.split(/\s+/).map((w, i) => (i ? `${w[0]}***` : w)).join(' ');
const payeeOf = (p) => p.creditor?.name ?? p.lookup?.payeeNameMasked ?? payees.find((x) => x.payeeId === p.payeeId)?.name;
/** A payment made in the app at home, as payments tells it in its receipt: its own states, the payee masked. */
function madeHere(p) {
  if (!p) return undefined;
  const status = p.expired ? 'EXPIRED' : { PENDING: 'AUTHORISED', COMPLETED: 'SETTLED' }[p.status] ?? p.status;
  const name = maskName(payeeOf(p));
  return { paymentId: p.paymentId, paymentType: p.paymentType ?? { OWN_TRANSFER: 'INTERNAL_TRANSFER', PAYNOW_PROXY: 'SG_P2P', SGQR: 'SG_P2P' }[p.type] ?? p.type, status, pending: false, fromAccountId: p.fromAccountId, ...(p.toAccountId ? { toAccountId: p.toAccountId } : {}), ...(name ? { payeeName: name } : {}), amount: p.amount, createdAt: p.createdAt, ...(p.completedAt ? { settledAt: p.completedAt } : {}), progress: progress(status) };
}
/** How long the customer has for the code (D-155): the normal time, and the longer one after the bank let the payment go on. */
const CONFIRM_MS = 5 * 60_000;
const CONFIRM_AFTER_RELEASE_MS = 2 * 3_600_000;
const askForCode = (p, kind, ms = CONFIRM_MS) => { Object.assign(p, { status: 'PENDING_AUTH', authentication: { kind }, confirmBy: new Date(Date.now() + ms).toISOString() }); push(p); };
/** The payments that wait for the code or ran out of time for it (#716): waiting first, the soonest on top, then the ended, newest first. */
function toConfirm() {
  const item = (state) => (p) => { const name = maskName(payeeOf(p)); return { paymentId: p.paymentId, type: p.type, fromAccountId: p.fromAccountId, ...(p.payeeId ? { payeeId: p.payeeId } : {}), ...(p.channelType ? { channelType: p.channelType } : {}), ...(p.toAccountId ? { toAccountId: p.toAccountId } : {}), ...(name ? { payeeNameMasked: name } : {}), amount: p.amount, createdAt: p.createdAt, confirmBy: p.confirmBy, state }; };
  const all = [...payments.values()].filter((p) => p.confirmBy);
  const by = (a, b) => Date.parse(a.confirmBy) - Date.parse(b.confirmBy);
  return [...all.filter((p) => p.status === 'PENDING_AUTH').sort(by).map(item('WAITING')), ...all.filter((p) => p.expired).sort((a, b) => by(b, a)).map(item('NOT_CONFIRMED'))];
}
function reset() {
  phoneNew = null;
  heldReads = 0;
  accounts = [
    { accountId: '100-200001-1', name: 'Everyday', maskedNumber: '0001', balance: { currency: 'SGD', amountMinor: 500000 }, availableBalance: { currency: 'SGD', amountMinor: 500000 } },
    { accountId: '100-200002-9', name: 'Savings', maskedNumber: '0002', balance: { currency: 'SGD', amountMinor: 1000000 }, availableBalance: { currency: 'SGD', amountMinor: 1000000 } },
  ];
  usedToday = 0;
  usedByType.clear();
  mandateKeys.clear();
  planKeys.clear();
  customerLimits = [
    { limitType: 'SG_P2P', currency: 'SGD', bankMaximum: sgd(LIMIT_MAX.SG_P2P), limit: sgd(200000), used: sgd(25000) },
    { limitType: 'SG_FAMILY_ALLOWANCE', displayName: NAMES.SG_FAMILY_ALLOWANCE, currency: 'SGD', bankMaximum: sgd(LIMIT_MAX.SG_FAMILY_ALLOWANCE), limit: sgd(200000), used: sgd(0) },
    { limitType: 'SG_FAST', currency: 'SGD', bankMaximum: sgd(LIMIT_MAX.SG_FAST), limit: sgd(500000), used: sgd(0) },
    { limitType: 'BILL_PAYMENT', currency: 'SGD', bankMaximum: sgd(LIMIT_MAX.BILL_PAYMENT), limit: sgd(50000), used: sgd(0) },
  ];
  payees = [
    { payeeId: 'pye_01', name: 'Landlord', accountId: '0123456789', bankCode: 'DBSSSGSG', thirdParty: true, addedAt: '2026-12-01T09:00:00Z', newPayee: false },
    { payeeId: 'pye_03', name: 'Ben Lim', proxyType: 'MOBILE', proxyValue: '+6587654321', thirdParty: true, addedAt: '2026-12-02T09:00:00Z', newPayee: false },
    { payeeId: 'pye_02', name: 'Siti Rahman', accountId: '1234567890', bankCode: 'OCBCSGSG', thirdParty: true, addedAt: '2026-12-10T09:00:00Z', newPayee: true },
  ];
  moneyLocks = [];
  releasedLocks = [];
  lookups.clear();
  nameChecks.clear();
  xbValues.clear();
  registrations = [];
  challenges.clear();
  tokens.clear();
  tokenFor.clear();
  stepUpPaid.clear();
  payments.clear();
  keys.clear();
  sessions.clear();
  m4.reset();
  m6.reset();
  instructions = [
    { instructionId: 'sti_01JZ9K3Q7M8T3V5R4N6P2B1CFA', status: 'ACTIVE', paymentType: 'SG_FAST_ACCOUNT', fromAccountId: '100-200001-1', amount: sgd(50000), payeeLabel: '••••6789', frequency: 'MONTHLY', interval: 1, count: 6, nextOccurrence: 1, nextRun: '2026-12-18', first: '2026-12-18' },
    { instructionId: 'sti_01JZ9K3Q7M8T3V5R4N6P2B1CFB', status: 'ACTIVE', paymentType: 'SG_FAST_ACCOUNT', fromAccountId: '100-200001-1', amount: sgd(12000), payeeLabel: '••••4321', payeeName: 'Ben L***', frequency: 'MONTHLY', interval: 1, count: 12, nextOccurrence: 1, nextRun: '2026-12-22', first: '2026-12-22' },
  ];
  mandates = [
    { mandateId: 'mdt_greatline', status: 'PENDING_APPROVAL', accountId: '100-200001-1', billerId: 'GREATLINE', billerName: 'Greatline Insurance', billerReference: 'Policy 8841 2207', requestedLimit: sgd(30000), requestedAt: '2026-12-14T09:00:00Z', requestExpiresAt: '2026-12-21T09:00:00Z', suspended: false, cancelling: false, recentDebits: [] },
    { mandateId: 'mdt_sunrise', status: 'ACTIVE', accountId: '100-200001-1', billerId: 'SUNRISE', billerName: 'Sunrise Utilities', billerReference: 'Account 4821 0093 17', requestedLimit: sgd(50000), perDebitLimit: sgd(50000), requestedAt: '2026-03-01T09:00:00Z', requestExpiresAt: '2026-03-08T09:00:00Z', decidedAt: '2026-03-03T09:00:00Z', suspended: false, cancelling: false, recentDebits: [
      { debitId: 'dbt_3', amount: sgd(9215), outcome: 'ACCEPTED', disputeClaim: false, advisedAt: '2026-12-02T01:00:00Z' },
      { debitId: 'dbt_2', amount: sgd(8840), outcome: 'ACCEPTED', disputeClaim: false, advisedAt: '2026-11-02T01:00:00Z' },
      { debitId: 'dbt_1', amount: sgd(9005), outcome: 'ACCEPTED', disputeClaim: false, advisedAt: '2026-10-02T01:00:00Z' },
    ] },
  ];
}
reset();

// `detail` is the BFF's own sentence for a refusal (RefusalWording); the app shows it as given.
const problem = (res, status, code, title, extra = {}, detail, more = {}) => {
  res.writeHead(status, { 'Content-Type': 'application/problem+json', ...extra });
  res.end(JSON.stringify({ type: 'about:blank', title, status, code, ...(detail ? { detail } : {}), correlationId: ulid(), ...more }));
};
const json = (res, status, body, headers = {}) => {
  res.writeHead(status, { 'Content-Type': 'application/json', ...headers });
  res.end(JSON.stringify(body));
};
// The body is read once per request, so a handler that does not take the request leaves it for the next.
const body = (req) => (req.__body ??= new Promise((ok) => { let d = ''; req.on('data', (c) => (d += c)); req.on('end', () => ok(d ? JSON.parse(d) : {})); }));
const authed = (req) => /(^|;\s*)hb_session=([^;]+)/.test(req.headers.cookie ?? '') && sessions.has(RegExp.$2);

function push(p) {
  // As on the real stream: status and reason only. The limit position is on GET /v1/payments/{id}.
  const { limit: _limit, opensAt: _opensAt, released: _released, expired: _expired, confirmBy: _confirmBy, ...pushed } = p;
  send('payment.status', pushed);
}

function send(event, data) {
  for (const s of streams) {
    try { s.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`); } catch { streams.delete(s); }
  }
}

function finishFast(p) {
  if (p.alreadyConfirmed) { Object.assign(p, { status: 'REJECTED', reasonCode: 'PROXY_LOOKUP_ALREADY_CONFIRMED', reasonMessage: 'Lookup already confirmed.' }); return push(p); }
  const from = accounts.find((a) => a.accountId === p.fromAccountId);
  if (p.lookup?.mismatch) { Object.assign(p, { status: 'REJECTED', reasonCode: 'NAME_MISMATCH', reasonMessage: 'Name does not match.' }); return push(p); }
  if (p.creditor?.accountNumber === '8888888888') Object.assign(p, { status: 'REJECTED', reasonCode: 'NAME_MISMATCH', reasonMessage: 'Name does not match.' });
  else if (p.creditor?.accountNumber === '9999999999') Object.assign(p, { status: 'REJECTED', reasonCode: 'HUB_REJECTED', reasonMessage: 'Rejected by the receiving bank.' });
  else if (p.creditor?.accountNumber === DUPLICATE_ACCOUNT && !p.duplicateAnswered) Object.assign(p, { duplicate: { earlier: { payeeNameMasked: 'Rohan N***', amount: p.amount, createdAt: new Date(Date.now() - 4 * 60_000).toISOString() } } });
  else if (p.billReference === DUPLICATE_ACCOUNT && !p.duplicateAnswered) Object.assign(p, { duplicate: { earlier: { payeeNameMasked: BILLERS.find((x) => x.billerCode === p.billerCode).billerName, amount: p.amount, createdAt: new Date(Date.now() - 4 * 60_000).toISOString() } } });
  else if (p.creditor?.accountNumber === HOLD_ACCOUNT && !p.released) Object.assign(p, { hold: { callBackBy: new Date(Date.now() + 4 * 3_600_000).toISOString(), holdExpiresAt: new Date(Date.now() + 24 * 3_600_000).toISOString(), contact: { phoneMasked: '+65 •••• 0001', bankName: 'Harbour Bank' } } });
  else if (p.creditor?.accountNumber === CHECK_ACCOUNT && !p.released) { p.inCheck = true; return; }
  else if (p.creditor?.accountNumber === HOLD_CANCELLED_ACCOUNT) Object.assign(p, { status: 'REJECTED', reasonCode: 'HOLD_CANCELLED', reasonMessage: 'The bank could not reach you in time.' });
  else if (p.creditor?.accountNumber === COOLING_ACCOUNT) Object.assign(p, { status: 'REJECTED', reasonCode: 'COOLING_OFF_ACTIVE', reasonMessage: 'A new device was bound recently.', opensAt: new Date(Date.now() + 12 * 3_600_000).toISOString() });
  else if (from && p.amount.amountMinor > from.balance.amountMinor) Object.assign(p, { status: 'REJECTED', reasonCode: 'INSUFFICIENT_FUNDS', reasonMessage: 'Not enough.' });
  else {
    from.balance.amountMinor -= p.amount.amountMinor; from.availableBalance.amountMinor -= p.amount.amountMinor;
    Object.assign(p, { status: 'COMPLETED', completedAt: new Date().toISOString() });
    const payee = payees.find((x) => x.payeeId === p.payeeId);
    if (payee) payee.newPayee = false;
  }
  push(p);
}

createServer(async (req, res) => {
  const url = new URL(req.url, EDGE);
  const path = url.pathname;
  if (req.method === 'POST' && path === '/__reset') { reset(); return json(res, 204, {}); }
  if (req.method === 'POST' && path === '/__release-locks') {
    // The wait ended: the lock is gone and its amount is available again.
    for (const l of moneyLocks.filter((x) => x.status === 'UNLOCKING')) accounts.find((a) => a.accountId === l.accountId).availableBalance.amountMinor += l.amount.amountMinor;
    releasedLocks.push(...moneyLocks.filter((x) => x.status === 'UNLOCKING').map((x) => ({ ...x, status: 'RELEASED' })));
    moneyLocks = moneyLocks.filter((x) => x.status !== 'UNLOCKING');
    return json(res, 204, {});
  }
  // Test hooks: the bank reached the customer and let the held payments go, so each waits for the code; and the time for the code ran out.
  // This phone was set up too recently to confirm a payment that another one started; `minutes` until it can, or no time at all.
  if (req.method === 'POST' && path === '/__phone-new') {
    const minutes = Number(url.searchParams.get('minutes'));
    phoneNew = minutes ? { opensAt: new Date(Date.now() + minutes * 60_000).toISOString() } : {};
    return json(res, 204, {});
  }
  if (req.method === 'GET' && path === '/__held-reads') return json(res, 200, { reads: heldReads });
  if (req.method === 'POST' && path === '/__release-hold') {
    for (const p of payments.values()) if (p.hold || p.inCheck) { delete p.hold; delete p.inCheck; p.released = true; if (p.amount.amountMinor === Number(new URL(req.url, EDGE).searchParams.get('savings')) * 100) p.fromAccountId = accounts[1].accountId; askForCode(p, 'STEP_UP', CONFIRM_AFTER_RELEASE_MS); }
    return json(res, 204, {});
  }
  // Test hook: the exchange rate of a payment that waits for the code has ended, so the bank ends the payment.
  if (req.method === 'POST' && path === '/__end-rate') {
    for (const p of payments.values()) if (p.status === 'PENDING_AUTH') { delete p.authentication; delete p.confirmBy; Object.assign(p, { status: 'REJECTED', reasonCode: 'FX_QUOTE_EXPIRED', reasonMessage: 'The rate has run out. Nothing was sent. Get a new rate and confirm again.' }); push(p); }
    return json(res, 204, {});
  }
  if (req.method === 'POST' && path === '/__expire-code') {
    // `?codes=1`: ended by too many wrong codes. The receipt reads the same; only the payment has the reason, and it is not listed.
    const codes = new URL(req.url, EDGE).searchParams.has('codes');
    for (const p of payments.values()) if (p.status === 'PENDING_AUTH') { delete p.authentication; Object.assign(p, { expired: true, confirmBy: new Date().toISOString(), status: 'REJECTED', ...(codes ? { confirmBy: undefined, reasonCode: 'STEP_UP_ATTEMPTS_EXCEEDED', reasonMessage: 'Too many wrong confirmations. No money moved. Start the payment again.' } : { reasonCode: 'STEP_UP_EXPIRED', reasonMessage: 'The time to confirm has passed. No money moved. Start the payment again.' }) }); push(p); }
    return json(res, 204, {});
  }
  if (req.method === 'POST' && path === '/v1/sessions') {
    const b = await body(req);
    if (b.username === 'satish' && b.password === 'Satish-demo-1') {
      const sid = ulid();
      sessions.add(sid);
      return json(res, 201, { displayName: 'Satish' }, { 'Set-Cookie': `hb_session=${sid}; HttpOnly; SameSite=Lax; Path=/` });
    }
    return problem(res, 401, 'INVALID_CREDENTIALS', 'Unauthorized');
  }
  if (req.method === 'DELETE' && path === '/v1/sessions/current') {
    res.writeHead(204, { 'Set-Cookie': 'hb_session=; Max-Age=0; Path=/' });
    return res.end();
  }
  if (path.startsWith('/__m6/') && await m6.handle(req, res, { path, url, json, problem, body, payments, keys, accounts: () => accounts })) return;
  if (path.startsWith('/__m4/')) { await m4.handle(req, res, { path, url, json, problem, body }); return; }
  // Test hook: the bank's day comes. Every waiting payment and every plan due by then is sent; the answer lists what went out.
  if (req.method === 'POST' && path === '/__run-day') {
    const day = new URL(req.url, EDGE).searchParams.get('date') ?? '';
    const sent = [];
    const plans = instructions.filter((i) => i.order && i.status === 'ACTIVE' && i.nextRun <= day);
    for (const p of [...payments.values()].filter((x) => x.runsOn && x.runsOn <= day && x.status === 'PENDING')) { if (p.amountOnDay) p.amount = p.amountOnDay; delete p.amountOnDay; delete p.runsOn; delete p.scheduledFor; sent.push({ paymentId: p.paymentId, amount: p.amount }); finishFast(p); }
    for (const i of plans) { if (i.nextOccurrence > 1) sent.push({ instructionId: i.instructionId, amount: i.amount }); advance(i); }
    return json(res, 200, { sent });
  }
  // Test hook: the day a scheduled payment runs and a check refuses it.
  if (req.method === 'POST' && path === '/__refuse-scheduled') {
    const last = [...payments.values()].reverse().find((p) => p.scheduledFor && p.status === 'PENDING');
    if (last) delete last.runsOn;
    if (last) Object.assign(last, { status: 'REJECTED', reasonCode: new URL(req.url, EDGE).searchParams.get('reason') === 'funds' ? 'INSUFFICIENT_FUNDS' : 'LIMIT_EXCEEDED', reasonMessage: 'Not sent.', limit: { daily: sgd(20000), usedToday: sgd(0), remaining: sgd(20000), resetsAt: nextSgMidnight() } });
    return json(res, 204, {});
  }
  if (!path.startsWith('/v1/')) { res.writeHead(404); return res.end(); }
  if (!authed(req)) return problem(res, 401, 'UNAUTHENTICATED', 'Unauthorized');
  if (await m4.handle(req, res, { path, url, json, problem, body })) return;
  if (await m6.handle(req, res, { path, url, json, problem, body, payments, keys, accounts: () => accounts })) return;

  if (path === '/v1/home') return json(res, 200, { displayName: 'Satish', accounts });
  if (path === '/v1/accounts') return json(res, 200, { data: accounts, hasNext: false });
  if (path === '/v1/payments/stream') {
    res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache', Connection: 'keep-alive' });
    res.write(': keep-alive\n\n');
    streams.add(res);
    res.on('error', () => streams.delete(res));
    req.on('close', () => streams.delete(res));
    return;
  }
  const asked = path.match(/^\/v1\/payments\/requests\/([^/]+)$/);
  if (req.method === 'GET' && asked) {
    // What became of a request key (#768).
    const paymentId = keys.get(decodeURIComponent(asked[1]));
    return json(res, 200, paymentId ? { state: 'STARTED', paymentId } : { state: 'NONE' }, { 'Cache-Control': 'no-store' });
  }
  if (req.method === 'POST' && path === '/v1/payments') {
    const key = req.headers['idempotency-key'];
    if (!key) return problem(res, 400, 'VALIDATION_FAILED', 'Idempotency-Key required');
    const b = await body(req);
    const prior = keys.get(key);
    if (prior) return json(res, 202, { paymentId: prior, status: 'PENDING' }, { Location: `/v1/payments/${prior}`, 'Idempotency-Replayed': 'true' });
    const rec = b.recurrence;
    if (rec && (!rec.frequency || !b.requestedExecutionDate || (rec.count && rec.endDate) || (rec.count !== undefined && (rec.count < 1 || rec.count > 999)) || (rec.interval !== undefined && (rec.interval < 1 || rec.interval > 12)))) return problem(res, 400, 'VALIDATION_FAILED', 'Validation failed');
    if (rec?.endDate && rec.endDate < b.requestedExecutionDate) return problem(res, 422, 'VALIDATION_FAILED', 'Validation failed', {}, undefined, { violations: [{ field: 'schedule.recurrence.endDate', code: 'INVALID' }] });
    const wrong = b.type === 'SG_FAST_ACCOUNT' ? refuseCreditor(b) : null;
    if (wrong) return problem(res, wrong[0], wrong[1], 'Unprocessable');
    const paymentId = `pmt_${ulid()}`;
    keys.set(key, paymentId);
    const proxied = b.type === 'PAYNOW_PROXY' || b.type === 'SGQR' || PAID_LIKE_PAYNOW.has(b.type);
    const lk = proxied ? lookups.get(b.lookupId) : null;
    if (proxied && !lk) { keys.delete(key); return problem(res, 409, 'PROXY_LOOKUP_EXPIRED', 'Lookup expired'); }
    const fast = b.type === 'SG_FAST_ACCOUNT' || proxied || b.type === 'BILL';
    const p = { paymentId, status: 'PENDING', type: b.type ?? 'OWN_TRANSFER', fromAccountId: b.fromAccountId, toAccountId: b.toAccountId, amount: b.amount, createdAt: new Date().toISOString(), ...(b.billerCode ? { billerCode: b.billerCode } : {}), ...(b.requestedExecutionDate ? { scheduledFor: b.requestedExecutionDate, recurrence: b.recurrence } : {}) };
    payments.set(paymentId, p);
    const typeLimit = TYPE_LIMITS[PAID_LIKE_PAYNOW.get(b.type)];
    if (typeLimit) {
      // A type the bank added runs as PayNow with its own limits (pay-limits), refused before anything is sent.
      Object.assign(p, { type: 'PAYNOW_PROXY', channelType: b.type, paymentType: PAID_LIKE_PAYNOW.get(b.type) });
      const used = usedByType.get(p.paymentType) ?? 0;
      const amount = b.amount.amountMinor;
      const limit = { daily: sgd(typeLimit.daily), usedToday: sgd(used), remaining: sgd(typeLimit.daily - used), resetsAt: nextSgMidnight(), perPayment: sgd(typeLimit.perPayment), sendable: sgd(Math.min(typeLimit.perPayment, typeLimit.daily - used)) };
      const refused = amount > typeLimit.perPayment ? 'PER_PAYMENT_LIMIT_EXCEEDED' : used + amount > typeLimit.daily ? 'LIMIT_EXCEEDED' : null;
      if (refused) {
        setTimeout(() => { Object.assign(p, { status: 'REJECTED', reasonCode: refused, reasonMessage: 'Over the limit for this type of payment.', limit }); push(p); }, 400);
        return json(res, 202, { paymentId, status: 'PENDING' }, { Location: `/v1/payments/${paymentId}` });
      }
      usedByType.set(p.paymentType, used + amount);
    }
    if (fast) {
      // A payment to a new payee (or a large one) waits for "Confirm it's you"; the mock stands in for the step-up rule set. A payee is
      // known when it is saved and has already had a confirmed payment; a scanned code never is. Bills follow their own rule.
      const payee = b.type === 'SGQR' ? undefined : payees.find((x) => x.payeeId === b.payeeId);
      const needs = (b.type !== 'BILL' && (!payee || payee.newPayee)) || b.amount.amountMinor >= CODE_FROM;
      p.creditor = b.creditorAccount;
      p.billReference = b.billReference;
      p.lookup = lk;
      // Like payment-process: the pay confirms the lookup; a lookup that is already confirmed ends the payment REJECTED.
      if (lk) { p.alreadyConfirmed = lk.confirmed === true; lk.confirmed = true; lk.status = 'CONFIRMED'; }
      p.payeeId = b.payeeId;
      setTimeout(() => {
        const kind = b.amount.amountMinor >= SIGNING_FROM ? 'SIGNING' : 'STEP_UP';
        if (needs && (BEFORE_CODE.has(b.creditorAccount?.accountNumber) || BEFORE_CODE.has(b.billReference))) codeDue.set(p, kind);
        else if (needs) { askForCode(p, kind); return; }
        if (p.scheduledFor) markScheduled(p);
        else finishFast(p);
      }, 400);
      return json(res, 202, { paymentId, status: 'PENDING' }, { Location: `/v1/payments/${paymentId}` });
    }
    setTimeout(() => {
      const from = accounts.find((a) => a.accountId === b.fromAccountId);
      const to = accounts.find((a) => a.accountId === b.toAccountId);
      if (usedToday + b.amount.amountMinor > DAILY_LIMIT) {
        const limit = { daily: sgd(DAILY_LIMIT), usedToday: sgd(usedToday), remaining: sgd(DAILY_LIMIT - usedToday), resetsAt: nextSgMidnight() };
        Object.assign(p, { status: 'REJECTED', reasonCode: 'LIMIT_EXCEEDED', reasonMessage: "This payment would take today's total above your daily limit.", limit });
      } else if (from && to && b.amount.amountMinor > from.availableBalance.amountMinor && b.amount.amountMinor <= from.balance.amountMinor) {
        Object.assign(p, { status: 'REJECTED', reasonCode: 'FUNDS_LOCKED', reasonMessage: 'This payment needs money you have locked. No money moved. Lower the amount or unlock the money first.' });
      } else if (from && to && b.amount.amountMinor > from.balance.amountMinor) {
        Object.assign(p, { status: 'REJECTED', reasonCode: 'INSUFFICIENT_FUNDS', reasonMessage: 'Your account does not have enough for this.' });
      } else if (from && to) {
        for (const [a, sign] of [[from, -1], [to, 1]]) { a.balance.amountMinor += sign * b.amount.amountMinor; a.availableBalance.amountMinor += sign * b.amount.amountMinor; }
        usedToday += b.amount.amountMinor;
        Object.assign(p, { status: 'COMPLETED', completedAt: new Date().toISOString() });
      }
      push(p);
    }, Number(process.env.MOCK_DELAY_MS ?? 1200));
    return json(res, 202, { paymentId, status: 'PENDING' }, { Location: `/v1/payments/${paymentId}` });
  }
  const m = path.match(/^\/v1\/payments\/(pmt_\w+)$/);
  if (m && req.method === 'GET') {
    const p = payments.get(m[1]);
    if (!p) return problem(res, 404, 'PAYMENT_NOT_FOUND', 'Not found');
    const { inCheck: _inCheck, released: _released, expired: _expired, confirmBy: _confirmBy, ...read } = p;
    // The day shows once nothing is left to confirm, as payment-process does it.
    if (waits(p) && !p.runsOn && p.status === 'PENDING') delete read.scheduledFor;
    return json(res, 200, read, p.status === 'PENDING' ? { 'Retry-After': '1' } : {});
  }
  // Held for a call-back (#304): newest first, with the words the BFF fixes. The payee is not named.
  if (path === '/v1/payments/held' && req.method === 'GET') {
    heldReads += 1;
    const data = [...payments.values()].filter((p) => p.status === 'PENDING' && p.hold).reverse().map((p) => ({ paymentId: p.paymentId, status: p.status, type: p.type, amount: p.amount, createdAt: p.createdAt ?? new Date().toISOString(), hold: p.hold, title: 'A payment is on hold', notice: 'If we cannot reach you by {holdExpiresAt}, we will cancel it' }));
    return json(res, 200, { data, toConfirm: toConfirm() });
  }
  if (path === '/v1/payments/methods' && req.method === 'GET') return json(res, 200, METHODS, { 'Cache-Control': 'no-store' });
  if (path === '/v1/payments/fast-participants') return json(res, 200, { data: BANKS });
  const holder = path.match(/^\/v1\/payments\/own-bank-accounts\/([^/]+)\/holder-name$/);
  if (holder) {
    const n = holder[1];
    if (n === '1003000024') return problem(res, 504, 'NAME_CHECK_TIMEOUT', 'Name check timed out');
    if (n === '1003000033') return problem(res, 503, 'NAME_CHECK_UNAVAILABLE', 'Unavailable', { 'Retry-After': '5' });
    if (n === '1003000042') return problem(res, 429, 'RATE_LIMITED', 'Too many', { 'Retry-After': '30' });
    const name = HOLDERS[n];
    if (name) nameChecks.set(n, Date.now() + CHECK_COUNTS_MS);
    return name ? json(res, 200, { accountNumber: n, holderName: name }, { 'Cache-Control': 'no-store' }) : problem(res, 422, 'ACCOUNT_NAME_UNAVAILABLE', 'Unavailable');
  }
  if (req.method === 'POST' && path === '/v1/payments/proxy-lookups') {
    const b = await body(req);
    const v = b.value;
    if (b.method === 'SGQR') {
      const code = String(b.qrPayload ?? '');
      if (code === 'QR-TYPE') return problem(res, 422, 'QR_PROXY_TYPE_UNSUPPORTED', 'Unsupported');
      if (code === 'QR-OLD') return problem(res, 422, 'QR_EXPIRED', 'Expired');
      const qr = QRS[code];
      if (!qr) return problem(res, 422, 'QR_PAYLOAD_INVALID', 'Invalid');
      const l = { lookupId: `pxl_${ulid()}`, method: 'SGQR', proxyType: 'UEN', proxyValueMasked: '2019****5K', payeeNameMasked: qr.merchantName, onUs: false, status: 'PENDING', qr: { resolvedMethod: 'PAYNOW_UEN', ...qr }, expiresAt: new Date(Date.now() + 900000).toISOString(), createdAt: new Date().toISOString() };
      lookups.set(l.lookupId, l);
      return json(res, 200, l);
    }
    if (v === '+6590000001') return problem(res, 504, 'NAME_CHECK_TIMEOUT', 'Timeout');
    if (v === '+6590000002') return problem(res, 429, 'RATE_LIMITED', 'Too many', { 'Retry-After': '30' });
    if (XB_PROXIES[b.method]) {
      const xb = XB_PROXIES[b.method][v];
      if (!xb) return problem(res, 422, 'PROXY_NOT_FOUND', 'Not found', {}, 'We could not find this on UPI. Check it and try again.');
      const l = { lookupId: `pxl_${ulid()}`, method: b.method, proxyType: 'FOREIGN', proxyValueMasked: xb[1], payeeNameMasked: xb[0], onUs: false, status: 'PENDING', expiresAt: new Date(Date.now() + 900000).toISOString(), createdAt: new Date().toISOString() };
      lookups.set(l.lookupId, l);
      xbValues.set(l.lookupId, v);
      return json(res, 200, l);
    }
    const hit = PROXIES[b.method]?.[v];
    if (!hit) return problem(res, 422, 'PROXY_NOT_FOUND', 'Not found');
    const l = { lookupId: `pxl_${ulid()}`, method: b.method, proxyType: b.method.replace('PAYNOW_', ''), proxyValueMasked: hit[1], payeeNameMasked: hit[0], onUs: false, status: 'PENDING', mismatch: v === '+6591111111', expiresAt: new Date(Date.now() + 900000).toISOString(), createdAt: new Date().toISOString() };
    lookups.set(l.lookupId, l);
    return json(res, 200, l);
  }
  if (path === '/v1/payments/proxy-registrations' && req.method === 'GET') return json(res, 200, { registrations });
  if (path === '/v1/payments/proxy-registrations' && req.method === 'POST') {
    const b = await body(req);
    if (!tokens.has(b.stepUpToken)) return problem(res, 422, 'STEP_UP_INVALID', 'Invalid');
    tokens.delete(b.stepUpToken);
    if (b.proxyValue === '+6590000009') return problem(res, 409, 'PROXY_REGISTERED_AT_OTHER_BANK', 'Elsewhere');
    if (registrations.some((r) => r.proxyValue === b.proxyValue)) return problem(res, 409, 'PROXY_ALREADY_REGISTERED', 'Registered');
    const reg = { registrationId: `ppr_${ulid()}`, proxyType: b.proxyType, proxyValue: b.proxyValue, maskedProxy: `****${b.proxyValue.slice(-4)}`, accountId: b.accountId, maskedName: 'S***** K****', registeredAt: new Date().toISOString() };
    registrations.push(reg);
    const { proxyValue: _v, ...shown } = reg;
    return json(res, 200, shown);
  }
  const rm = path.match(/^\/v1\/payments\/proxy-registrations\/(ppr_\w+)$/);
  if (rm && req.method === 'DELETE') {
    if (!registrations.some((r) => r.registrationId === rm[1])) return problem(res, 404, 'PROXY_REGISTRATION_NOT_FOUND', 'Not found');
    registrations = registrations.filter((r) => r.registrationId !== rm[1]);
    res.writeHead(204);
    return res.end();
  }
  // Limits (#308): the routes of payments-bff, with its own refusal wording in `detail`.
  if (path === '/v1/payments/limits' && req.method === 'GET') return json(res, 200, { limits: customerLimits }, { 'Cache-Control': 'no-store' });
  const lm = path.match(/^\/v1\/payments\/limits\/([A-Z0-9_]+):(set|cancel-raise)$/);
  if (lm && req.method === 'POST') {
    const l = customerLimits.find((x) => x.limitType === lm[1]);
    if (!l) return problem(res, 404, 'LIMIT_TYPE_UNKNOWN', 'Unknown');
    if (lm[2] === 'cancel-raise') {
      if (!l.pendingLimit) return problem(res, 409, 'LIMIT_NO_RAISE_WAITING', 'Conflict', {}, 'There is no higher limit waiting to start.');
      delete l.pendingLimit; delete l.pendingEffectiveAt; delete l.pendingRequestedAt;
      return json(res, 200, l);
    }
    const b = await body(req);
    const want = b.limit.amountMinor;
    if (want > l.bankMaximum.amountMinor) return problem(res, 422, 'LIMIT_ABOVE_BANK_MAXIMUM', 'Too much', {}, 'That is more than the bank allows. Nothing was changed. Choose a lower limit.');
    if (want <= l.limit.amountMinor) { l.limit = sgd(want); delete l.pendingLimit; delete l.pendingEffectiveAt; delete l.pendingRequestedAt; return json(res, 200, l); }
    if (!b.stepUpToken) return problem(res, 422, 'STEP_UP_REQUIRED', 'Step-up required');
    if (!tokens.has(b.stepUpToken)) return problem(res, 422, 'STEP_UP_INVALID', 'Invalid');
    tokens.delete(b.stepUpToken);
    const at = Date.now();
    Object.assign(l, { pendingLimit: sgd(want), pendingRequestedAt: new Date(at).toISOString(), pendingEffectiveAt: new Date(at + RAISE_WAIT_HOURS * 3_600_000).toISOString() });
    return json(res, 200, l);
  }
  // Money Lock (#308): the routes of payments-bff, with its own refusal wording in `detail`.
  const lockView = (l) => {
    const a = accounts.find((x) => x.accountId === l.accountId);
    return { ...l, balance: { ...a.balance }, availableBalance: { ...a.availableBalance } };
  };
  if (path === '/v1/payments/money-locks' && req.method === 'GET') {
    // Pages as the BFF does: limit (default 20) and an opaque cursor, here the offset.
    const limit = Number(url.searchParams.get('limit') ?? 20);
    const from = Number(url.searchParams.get('cursor') ?? 0);
    const page = moneyLocks.slice(from, from + limit).map(lockView);
    return json(res, 200, { locks: page, ...(from + limit < moneyLocks.length ? { nextCursor: String(from + limit) } : {}) }, { 'Cache-Control': 'no-store' });
  }
  if (path === '/v1/payments/money-locks/availability' && req.method === 'GET') {
    const a = accounts.find((x) => x.accountId === url.searchParams.get('accountId'));
    if (!a) return problem(res, 404, 'ACCOUNT_NOT_FOUND', 'Not found', {}, 'There is no such account for you.');
    return json(res, 200, { accountId: a.accountId, balance: { ...a.balance }, availableBalance: { ...a.availableBalance } }, { 'Cache-Control': 'no-store' });
  }
  if (path === '/v1/payments/money-locks/policy' && req.method === 'GET') return json(res, 200, { unlockWaitHours: UNLOCK_WAIT_HOURS });
  const one = path.match(/^\/v1\/payments\/money-locks\/(lck_[\w-]+)$/);
  if (one && req.method === 'GET') {
    const l = [...moneyLocks, ...releasedLocks].find((x) => x.lockId === one[1]);
    if (!l) return problem(res, 404, 'MONEY_LOCK_NOT_FOUND', 'Not found', {}, 'There is no such Money Lock for you.');
    return json(res, 200, l, { 'Cache-Control': 'no-store' });
  }
  if (path === '/v1/payments/money-locks' && req.method === 'POST') {
    const b = await body(req);
    const a = accounts.find((x) => x.accountId === b.accountId);
    if (!a) return problem(res, 404, 'ACCOUNT_NOT_FOUND', 'Not found');
    if (moneyLocks.some((l) => l.accountId === a.accountId)) return problem(res, 409, 'MONEY_LOCK_ALREADY_ON', 'Already on', {}, 'Money Lock is already on for this account.');
    if (b.amount.amountMinor > a.availableBalance.amountMinor) return problem(res, 422, 'MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE', 'Too much', {}, 'That is more than you have available. Nothing was locked. Choose a smaller amount.');
    const lock = { lockId: `lck_${ulid()}${ulid().slice(0, 4)}`, accountId: a.accountId, amount: b.amount, status: 'LOCKED', lockedAt: new Date().toISOString() };
    moneyLocks.push(lock);
    a.availableBalance.amountMinor -= b.amount.amountMinor;
    return json(res, 201, lockView(lock), { Location: `/v1/payments/money-locks/${lock.lockId}` });
  }
  const mlm = path.match(/^\/v1\/payments\/money-locks\/(lck_[\w-]+):(request-unlock|cancel-unlock)$/);
  if (mlm && req.method === 'POST') {
    const lock = moneyLocks.find((l) => l.lockId === mlm[1]);
    if (!lock) return problem(res, 404, 'MONEY_LOCK_NOT_FOUND', 'Not found', {}, 'There is no such Money Lock for you.');
    if (mlm[2] === 'request-unlock') {
      const b = await body(req);
      if (!b.stepUpToken) return problem(res, 422, 'STEP_UP_REQUIRED', 'Step-up required');
      if (!tokens.has(b.stepUpToken)) return problem(res, 422, 'STEP_UP_INVALID', 'Invalid');
      tokens.delete(b.stepUpToken);
      if (lock.status !== 'LOCKED') return problem(res, 409, 'MONEY_LOCK_STATE_CONFLICT', 'Conflict', {}, 'This Money Lock has changed. Open Money Lock to see where it stands.');
      const at = Date.now();
      Object.assign(lock, { status: 'UNLOCKING', unlockRequestedAt: new Date(at).toISOString(), unlockAt: new Date(at + UNLOCK_WAIT_HOURS * 3_600_000).toISOString() });
    } else {
      if (lock.status !== 'UNLOCKING') return problem(res, 409, 'MONEY_LOCK_STATE_CONFLICT', 'Conflict', {}, 'This Money Lock has changed. Open Money Lock to see where it stands.');
      lock.status = 'LOCKED';
      delete lock.unlockAt;
      delete lock.unlockRequestedAt;
    }
    return json(res, 200, lockView(lock));
  }
  if (path === '/v1/payments/payees' && req.method === 'GET') return json(res, 200, { data: payees });
  const guard = () => {
    const tok = req.headers['x-step-up-token'];
    if (!tok) return problem(res, 422, 'STEP_UP_REQUIRED', 'Step-up required'), false;
        if (!tokens.has(tok)) return problem(res, 422, 'STEP_UP_INVALID', 'Invalid'), false;
    tokens.delete(tok);
    return true;
  };
  if (path === '/v1/payments/payees' && req.method === 'POST') {
    const b = await body(req);
    if (!guard()) return;
    if (payees.some((x) => (b.proxyValue ? x.proxyValue === b.proxyValue : x.accountId === b.accountNumber && x.bankCode === b.bankCode))) return problem(res, 409, 'PAYEE_EXISTS', 'Exists');
    const payee = { payeeId: `pye_${ulid()}`, name: b.name, accountId: b.accountNumber, bankCode: b.bankCode, proxyType: b.proxyType, proxyValue: b.proxyValue, thirdParty: true, addedAt: new Date().toISOString(), newPayee: true };
    payees.push(payee);
    return json(res, 201, payee);
  }
  const pm = path.match(/^\/v1\/payments\/payees\/([^/:]+)(:rename)?$/);
  if (pm) {
    const payee = payees.find((x) => x.payeeId === pm[1]);
    if (!payee) return problem(res, 404, 'PAYEE_NOT_FOUND', 'Not found');
    if (req.method === 'GET') return json(res, 200, payee);
    if (pm[2] && req.method === 'POST') {
      const b = await body(req);
      if (!guard()) return;
      payee.name = b.name;
      return json(res, 200, payee);
    }
    if (req.method === 'DELETE') {
      if (!guard()) return;
      payees = payees.filter((x) => x !== payee);
      return json(res, 200, payee);
    }
  }
  if (req.method === 'POST' && path === '/v1/payments/step-ups') {
    const b = await body(req);
    const challengeId = `sup_${ulid()}`;
    challenges.set(challengeId, { action: b.action, binding: b.binding, left: 3 });
    return json(res, 201, { challengeId, action: b.action, method: 'SMS_OTP', status: 'PENDING', expiresAt: new Date(Date.now() + 300000).toISOString(), attemptsRemaining: 3 });
  }
  const vm = path.match(/^\/v1\/payments\/step-ups\/(sup_\w+)\/verify$/);
  if (vm && req.method === 'POST') {
    const b = await body(req);
    const c = challenges.get(vm[1]);
    if (!c) return problem(res, 404, 'STEP_UP_NOT_FOUND', 'Not found');
    if (b.proof === '429429') return problem(res, 429, 'STEP_UP_RATE_LIMITED', 'Too many', { 'Retry-After': '8' });
    if (b.proof !== STEP_UP_CODE) return problem(res, 422, 'STEP_UP_PROOF_INVALID', 'Wrong', {});
    const stepUpToken = `sut_${ulid()}`;
    tokens.add(stepUpToken);
    tokenFor.set(stepUpToken, { action: c.action, binding: c.binding });
    return json(res, 200, { challengeId: vm[1], status: 'VERIFIED', stepUpToken, authMethod: 'SMS_OTP', tokenExpiresAt: new Date(Date.now() + 120000).toISOString() });
  }
  const sm = path.match(/^\/v1\/payments\/(pmt_\w+)\/step-up$/);
  if (sm && req.method === 'POST') {
    const b = await body(req);
    const p = payments.get(sm[1]);
    if (!p) return problem(res, 404, 'PAYMENT_NOT_FOUND', 'Not found');
    if (p.status !== 'PENDING_AUTH') return problem(res, 409, 'PAYMENT_NOT_PENDING', 'Not pending');
    if (phoneNew) return problem(res, 409, 'DEVICE_NOT_ALLOWED_YET', 'Conflict', {}, undefined, phoneNew.opensAt ? { opensAt: phoneNew.opensAt } : {});
    if (!tokens.has(b.stepUpToken)) return problem(res, 422, 'STEP_UP_INVALID', 'Invalid');
    tokens.delete(b.stepUpToken);
    p.status = 'PENDING';
    delete p.confirmBy;
    setTimeout(() => (p.scheduledFor ? markScheduled(p) : finishFast(p)), 300);
    return json(res, 202, { paymentId: p.paymentId, status: 'PENDING' }, { Location: `/v1/payments/${p.paymentId}` });
  }
  const dm = path.match(/^\/v1\/payments\/(pmt_\w+)\/duplicate-answer$/);
  if (dm && req.method === 'POST') {
    const b = await body(req);
    const p = payments.get(dm[1]);
    if (!p) return problem(res, 404, 'PAYMENT_NOT_FOUND', 'Not found');
    if (p.status !== 'PENDING' || !p.duplicate) return problem(res, 409, 'PAYMENT_NOT_WAITING', 'Not waiting');
    delete p.duplicate;
    if (b.confirmed) { p.duplicateAnswered = true; setTimeout(() => (codeDue.has(p) ? askForCode(p, codeDue.get(p)) : finishFast(p)), 300); }
    else { Object.assign(p, { status: 'REJECTED', reasonCode: 'DUPLICATE_DECLINED', reasonMessage: 'You chose not to send it again.' }); push(p); }
    return json(res, 202, { paymentId: p.paymentId, status: p.status }, { Location: `/v1/payments/${p.paymentId}` });
  }

  // ---- Bills (#310) ----
  if (path === '/v1/payments/billers' && req.method === 'GET') return json(res, 200, { data: BILLERS });
  const bm = path.match(/^\/v1\/payments\/billers\/([\w-]+):(check-reference|read-figures)$/);
  if (bm && req.method === 'POST') {
    const b = await body(req);
    const biller = BILLERS.find((x) => x.billerCode === bm[1]);
    if (!biller) return problem(res, 404, 'BILLER_NOT_FOUND', 'Not found');
    if (typeof b.reference === 'string' && b.reference.endsWith('00')) return problem(res, 422, 'BILLER_REFERENCE_INVALID', 'Invalid');
    if (bm[2] === 'check-reference') { res.writeHead(204); return res.end(); }
    if (biller.kind === 'OWN_CARD') return json(res, 200, { statementBalance: sgd(124000), minimumDue: sgd(5000), dueDate: '2026-12-28' });
    if (biller.kind === 'OWN_LOAN') return json(res, 200, { instalment: sgd(186000), dueDate: '2027-01-01' });
    res.writeHead(204); return res.end();
  }
  // ---- Scheduled and repeating payments (#311, #312) ----
  const cm = path.match(/^\/v1\/payments\/(pmt_\w+):cancel$/);
  if (cm && req.method === 'POST') {
    const p = payments.get(cm[1]);
    if (!p) return problem(res, 404, 'PAYMENT_NOT_FOUND', 'Not found');
    if (!p.runsOn || p.status !== 'PENDING') return problem(res, 409, 'PAYMENT_NOT_SCHEDULED', 'Not scheduled');
    cancelWaiting(p);
    res.writeHead(204); return res.end();
  }
  const pub = ({ first: _f, order: _o, skipped: _s, ...i }) => i;
  /** The answer to a change of a plan, kept for the same key. */
  const done = (idem, i, cancelledOccurrence) => {
    const answer = { ...pub(i), ...(cancelledOccurrence ? { cancelledOccurrence } : {}) };
    planKeys.set(idem, structuredClone(answer));
    return json(res, 200, answer);
  };
  // The single payments that wait, soonest first: the payee masked, a biller in full.
  if (path === '/v1/payments/scheduled' && req.method === 'GET') {
    const query = new URL(req.url, EDGE).searchParams;
    const limit = Number(query.get('limit') ?? 20);
    if (!Number.isInteger(limit) || limit < 1 || limit > 100) return problem(res, 400, 'VALIDATION_FAILED', 'Validation failed');
    const place = (p) => `${p.runsOn}|${p.paymentId}`;
    const after = Buffer.from(query.get('cursor') ?? '', 'base64url').toString();
    const left = [...payments.values()].filter((p) => p.runsOn && !p.recurrence && p.status === 'PENDING').sort((a, b) => place(a).localeCompare(place(b))).filter((p) => place(p).localeCompare(after) > 0);
    const page = left.slice(0, limit);
    const data = page.map((p) => ({ paymentId: p.paymentId, paymentType: p.type, status: 'SCHEDULED', fromAccountId: p.fromAccountId, amount: p.amount, payeeName: BILLERS.find((x) => x.billerCode === p.billerCode)?.billerName ?? maskName(payeeOf(p)), runsOn: p.runsOn, createdAt: p.createdAt, progress: progress('SCHEDULED') }));
    const hasNext = left.length > limit;
    return json(res, 200, { data, hasNext, ...(hasNext ? { nextCursor: Buffer.from(place(page.at(-1))).toString('base64url') } : {}) }, { 'Cache-Control': 'no-store' });
  }
  const am = path.match(/^\/v1\/payments\/standing-instructions\/(sti_\w+):change-amount$/);
  if (am && req.method === 'POST') {
    const b = await body(req);
    const idem = req.headers['idempotency-key'];
    if (!idem) return problem(res, 400, 'VALIDATION_FAILED', 'Idempotency-Key required');
    if (planKeys.has(idem)) return json(res, 200, planKeys.get(idem), { 'Idempotency-Replayed': 'true' });
    const i = instructions.find((x) => x.instructionId === am[1]);
    if (!i) return problem(res, 404, 'STANDING_INSTRUCTION_NOT_FOUND', 'Not found');
    if (b.amount.currency !== i.amount.currency) return problem(res, 400, 'VALIDATION_FAILED', 'Validation failed');
    if (i.status !== 'ACTIVE') return problem(res, 409, 'STANDING_INSTRUCTION_STATE_CONFLICT', 'Conflict');
    if (b.amount.amountMinor > i.amount.amountMinor) {
      if (!b.stepUpToken) return problem(res, 422, 'STEP_UP_REQUIRED', 'Step-up required');
      const made = tokens.has(b.stepUpToken) ? tokenFor.get(b.stepUpToken) : undefined;
      const wanted = { instructionId: i.instructionId, currency: b.amount.currency, amountMinor: String(b.amount.amountMinor) };
      const fits = made?.action === 'STANDING_INSTRUCTION_AMOUNT_RAISE' && Object.keys(made.binding ?? {}).length === 3 && Object.entries(wanted).every(([k, v]) => made.binding[k] === v);
      if (!fits) return problem(res, 422, 'STEP_UP_INVALID', 'Invalid');
      tokens.delete(b.stepUpToken);
    }
    i.amount = b.amount;
    // The payment's own page tells the old amount until its day; the plan tells the new one, and that is what goes.
    const first = waitingFirst(i);
    if (first) first.amountOnDay = b.amount;
    return done(idem, i);
  }
  if (path === '/v1/payments/standing-instructions' && req.method === 'GET') return json(res, 200, { data: instructions.map(pub) });
  const im = path.match(/^\/v1\/payments\/standing-instructions\/(sti_\w+):(skip|stop)$/);
  if (im && req.method === 'POST') {
    const { occurrence } = await body(req);
    const idem = req.headers['idempotency-key'];
    if (!idem) return problem(res, 400, 'VALIDATION_FAILED', 'Idempotency-Key required');
    if (planKeys.has(idem)) return json(res, 200, planKeys.get(idem), { 'Idempotency-Replayed': 'true' });
    const i = instructions.find((x) => x.instructionId === im[1]);
    if (!i) return problem(res, 404, 'STANDING_INSTRUCTION_NOT_FOUND', 'Not found');
    const stopping = im[2] === 'stop';
    if (stopping && i.status === 'STOPPED') return done(idem, i);
    // The payment the customer saw has started, or was skipped before: the next one is not touched. Only a skip made before is named.
    if (!stopping && occurrence < i.nextOccurrence) return done(idem, i, i.skipped?.includes(occurrence) ? occurrence : undefined);
    if (i.status !== 'ACTIVE' || (!stopping && occurrence > i.nextOccurrence)) return problem(res, 409, 'STANDING_INSTRUCTION_STATE_CONFLICT', 'Conflict');
    const first = waitingFirst(i);
    if (first) cancelWaiting(first);
    // A stop names only a first payment that it cancelled.
    if (stopping) { i.status = 'STOPPED'; delete i.nextRun; return done(idem, i, first ? 1 : undefined); }
    const skipped = i.nextOccurrence;
    i.skipped = [...(i.skipped ?? []), skipped];
    advance(i);
    return done(idem, i, skipped);
  }
  // ---- Direct debits (#313, #314): the contract of pull request #509 ----
  if (path === '/v1/payments/direct-debits' && req.method === 'GET') return json(res, 200, { directDebits: mandates });
  const gm = path.match(/^\/v1\/payments\/direct-debits\/(mdt_\w+)(?::(approve|reject|set-limit|cancel))?$/);
  if (gm) {
    const d = mandates.find((x) => x.mandateId === gm[1]);
    if (!d) return problem(res, 404, 'MANDATE_NOT_FOUND', 'Not found');
    if (req.method === 'GET') return json(res, 200, d);
    // Like payments-bff: every command needs an Idempotency-Key, and a replay answers what the first one did.
    const idem = req.headers['idempotency-key'];
    if (!idem) return problem(res, 400, 'VALIDATION_FAILED', 'Idempotency-Key required');
    const replay = mandateKeys.get(idem);
    if (replay) return json(res, 200, replay, { 'Idempotency-Replayed': 'true' });
    const b = await body(req);
    const token = () => { if (!b.stepUpToken || !tokens.has(b.stepUpToken)) return false; tokens.delete(b.stepUpToken); return true; };
    const wantMinor = b.perDebitLimit?.amountMinor;
    if (gm[2] === 'approve') {
      if (d.status !== 'PENDING_APPROVAL') return problem(res, 409, 'MANDATE_STATE_CONFLICT', 'Conflict');
      if (!token()) return problem(res, 422, 'STEP_UP_INVALID', 'Invalid');
      if (wantMinor > d.requestedLimit.amountMinor) return problem(res, 422, 'MANDATE_LIMIT_EXCEEDS_REQUEST', 'Too much');
      Object.assign(d, { status: 'ACTIVE', perDebitLimit: b.perDebitLimit, decidedAt: new Date().toISOString() });
    } else if (gm[2] === 'reject') {
      if (d.status !== 'PENDING_APPROVAL') return problem(res, 409, 'MANDATE_STATE_CONFLICT', 'Conflict');
      Object.assign(d, { status: 'REJECTED', endedBy: 'CUSTOMER', decidedAt: new Date().toISOString() });
    } else if (gm[2] === 'set-limit') {
      if (d.status !== 'ACTIVE') return problem(res, 409, 'MANDATE_STATE_CONFLICT', 'Conflict');
      if (wantMinor > d.requestedLimit.amountMinor) return problem(res, 422, 'MANDATE_LIMIT_EXCEEDS_REQUEST', 'Too much');
      if (wantMinor > d.perDebitLimit.amountMinor && !token()) return problem(res, 400, 'VALIDATION_FAILED', 'Step-up needed');
      d.perDebitLimit = b.perDebitLimit;
    } else if (gm[2] === 'cancel') {
      if (d.status !== 'ACTIVE') return problem(res, 409, 'MANDATE_STATE_CONFLICT', 'Conflict');
      if (!token()) return problem(res, 400, 'VALIDATION_FAILED', 'Step-up needed');
      Object.assign(d, { status: 'CANCELLED', endedBy: 'CUSTOMER' });
    }
    mandateKeys.set(idem, structuredClone(d));
    return json(res, 200, d);
  }
  problem(res, 404, 'NOT_FOUND', 'Not found');
}).listen(PORT, '127.0.0.1', () => console.log(`mock edge on :${PORT}`));
