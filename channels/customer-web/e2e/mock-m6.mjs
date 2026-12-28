// The M6 overseas reads and writes of payments-bff 0.18.0 (#338), for the stand-in edge: corridors, firm quotes, a payment abroad,
// the masked beneficiary on the read, the step-up bound to `caseVersion`, tracking. Shapes follow experience/payments-bff/api/openapi.yaml.
// Like the real BFF it never returns the beneficiary in clear, nor any digest or reference: the stand-in keeps the typed beneficiary
// only long enough to mask it. Fees are the demo figures of profiles/bank-a (SWIFT OUR 35.00, SHA 15.00, BEN 0.00).
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { progress } from './mock-m4.mjs';
import { shippedPurposes } from './shipped-purposes.mjs';

const sgd = (amountMinor) => ({ currency: 'SGD', amountMinor });
const mask = (name) => String(name).split(/\s+/).filter(Boolean).map((w) => `${w[0]}***`).join(' ');
const last4 = (s) => `***${String(s).slice(-4)}`;
const DEMO_FEES = { OUR: 3500, SHA: 1500, BEN: 0 };
const PAYNOW_FEE = 50;
// Rates in ten-thousandths of an SGD per unit of the foreign currency (USD, GBP) or foreign units per SGD (INR).
// The purposes come from the shipped payments configuration (#691), so the stand-in cannot offer one the bank does not.
const PAYMENTS_YML = readFileSync(new URL('../../../services/payments/src/main/resources/application.yml', import.meta.url), 'utf8');
const swiftPurposes = (country) => shippedPurposes(PAYMENTS_YML, country);
const CORRIDORS = [
  { country: 'IN', name: 'India', currency: 'INR', routes: [
    { route: 'PAYNOW_XB', cap: sgd(100000), purposeRequired: false, purposes: [], beneficiaryFields: [], identifierMethods: ['XB_PROXY', 'XB_VPA'] },
    { route: 'SWIFT', purposeRequired: true, purposes: swiftPurposes('IN'), beneficiaryFields: ['NAME', 'ADDRESS', 'ACCOUNT_NUMBER', 'BANK_BIC', 'BANK_IFSC'], identifierMethods: [] },
  ] },
  { country: 'US', name: 'United States', currency: 'USD', routes: [
    { route: 'SWIFT', purposeRequired: true, purposes: swiftPurposes('US'), beneficiaryFields: ['NAME', 'ADDRESS', 'ACCOUNT_NUMBER', 'BANK_BIC', 'BANK_ABA'], identifierMethods: [] },
  ] },
  { country: 'GB', name: 'United Kingdom', currency: 'GBP', routes: [
    { route: 'SWIFT', purposeRequired: true, purposes: swiftPurposes('GB'), beneficiaryFields: ['NAME', 'ADDRESS', 'IBAN', 'BANK_BIC'], identifierMethods: [] },
  ] },
];

/** A payment abroad reads back with the type of a payment to another bank (#338). */
const READ_TYPE = 'SG_FAST_ACCOUNT';

export function createM6({ checkOf, push: pushAll, pushTracking, tokens, challenges, ulid }) {
  let quotes, orders, issued, holdSeconds, slowNetwork, noApproval, callBack, stall, repeat, askAgain, answers;
  /**
   * What payments-bff pushes of a payment abroad: that it waits for the customer, completed or was refused, with the type its read has,
   * and `payment.tracking` with only the payment's id when it passed a step (#659). A late payment and a return are not pushed: an open
   * page learns of them when it reads again.
   */
  const push = (p) => pushAll({ ...p, type: READ_TYPE });
  function reset() {
    quotes = new Map();
    orders = new Map();
    issued = 0;
    holdSeconds = null;
    slowNetwork = false;
    noApproval = false;
    callBack = false;
    stall = false;
    repeat = false;
    askAgain = false;
    answers = [];
  }
  reset();

  // Converted amount in SGD minor units, integer arithmetic. USD: 1 US$ = S$1.3412 (+ S$0.0005 per quote issued, so a new rate moves).
  const convert = (country, creditMinor) => {
    if (country === 'IN') return Math.floor((creditMinor * 100) / 6372); // INR minor -> SGD minor at S$1 = Rs 63.72
    const base = country === 'GB' ? 17000 : 13412;
    return Math.floor((creditMinor * (base + 5 * issued)) / 10000);
  };

  function makeQuote(b) {
    const route = b.paymentType === 'SG_XB_PAYNOW' ? 'PAYNOW_XB' : 'SWIFT';
    const corridor = CORRIDORS.find((c) => c.country === b.country);
    const r = corridor?.routes.find((x) => x.route === route);
    if (!r) return { error: [422, 'CORRIDOR_NOT_AVAILABLE', 'We cannot send there by this route right now. Nothing was sent.'] };
    const converted = convert(b.country, b.creditAmount.amountMinor);
    if (r.cap && converted > r.cap.amountMinor) return { error: [422, 'CORRIDOR_CAP_EXCEEDED', `That is over what you can send to ${corridor.name} in one payment: S$1,000.00. Nothing was sent.`] };
    if (b.country !== 'IN' && b.creditAmount.amountMinor > 500000) return { error: [422, 'CORRIDOR_CAP_EXCEEDED', `That is over what you can send to ${corridor.name} in one payment. Nothing was sent.`] };
    const hold = holdSeconds ?? (route === 'PAYNOW_XB' ? 60 : 120);
    const quotedAt = new Date();
    const rateValue = b.country === 'IN' ? '63.72' : (((b.country === 'GB' ? 17000 : 13412) + 5 * issued) / 10000).toFixed(4);
    const options = route === 'PAYNOW_XB' ? ['SHA'] : ['OUR', 'SHA', 'BEN'];
    const q = {
      quoteId: `fxq_${ulid()}`, paymentType: b.paymentType, country: b.country, creditAmount: b.creditAmount, convertedAmount: sgd(converted), rate: rateValue,
      displayRate: b.country === 'IN' ? { baseCurrency: 'SGD', quoteCurrency: 'INR', value: rateValue } : { baseCurrency: corridor.currency, quoteCurrency: 'SGD', value: rateValue },
      feeOptions: options.map((o) => { const fee = route === 'PAYNOW_XB' ? PAYNOW_FEE : DEMO_FEES[o]; return { chargeBearer: o, fee: sgd(fee), total: sgd(converted + fee), estimate: o === 'BEN' }; }),
      quotedAt: quotedAt.toISOString(), expiresAt: new Date(quotedAt.getTime() + hold * 1000).toISOString(),
    };
    issued += 1;
    quotes.set(q.quoteId, { ...q, used: false });
    return { quote: q };
  }

  const view = (o) => ({ country: o.country, bank: o.bank, nameMasked: o.nameMasked, accountMasked: o.accountMasked, quoteId: o.quoteId, creditAmount: o.creditAmount, caseVersion: o.caseVersion });

  /** The name rule of payment-process (#744): a PayNow link needs its own valid name check and no name, an account needs a full name. */
  function refuseBeneficiary(c) {
    const ben = c.beneficiary ?? {};
    if (!c.proxyLookupId) return /^[\p{L}\p{M}\p{N} .,'/&()\-]{1,140}$/u.test(String(ben.name ?? '').trim()) ? null : 'VALIDATION_FAILED';
    const check = checkOf(c.proxyLookupId);
    if (!check || check.value !== ben.proxy?.value) return 'PROXY_LOOKUP_MISMATCH';
    return Date.parse(check.expiresAt) > Date.now() ? null : 'PROXY_LOOKUP_EXPIRED';
  }

  /** The bank sends the order: the money leaves the account. */
  function submit(o, p, accounts) {
    const from = accounts().find((a) => a.accountId === p.fromAccountId);
    if (from) { from.balance.amountMinor -= p.amount.amountMinor; from.availableBalance.amountMinor -= p.amount.amountMinor; }
    o.steps = o.route === 'SWIFT' ? ['SENT'] : []; // the hub tracks bank transfers only
    if (slowNetwork) { o.network = 'SENT'; return; }
    settle(o, p);
  }

  function place(b, p, accounts) {
    const c = b.creditorAccount;
    const q = quotes.get(c.quoteId);
    const ben = c.beneficiary ?? {};
    const o = {
      paymentId: p.paymentId, route: b.type === 'SG_XB_PAYNOW' ? 'PAYNOW_XB' : 'SWIFT', country: c.country, quoteId: c.quoteId, creditAmount: c.creditAmount,
      bank: c.bank?.bic ?? 'Overseas bank', nameMasked: c.proxyLookupId ? checkOf(c.proxyLookupId).payeeNameMasked : mask(ben.name), accountMasked: ben.accountNumber ? last4(ben.accountNumber) : last4(ben.proxy?.value ?? '0000'),
      caseVersion: randomBytes(16).toString('hex'), steps: [], late: false,
      declined: /declined/i.test(String(ben.name ?? '')),
    };
    orders.set(p.paymentId, o);
    setTimeout(() => {
      if (!q || q.used || Date.parse(q.expiresAt) < Date.now()) {
        Object.assign(p, { status: 'REJECTED', reasonCode: 'FX_QUOTE_EXPIRED', reasonMessage: 'This rate has expired. Nothing was sent. Get a new rate to continue.' });
      } else if (o.declined) {
        Object.assign(p, { status: 'REJECTED', reasonCode: 'PAYMENT_DECLINED', reasonMessage: 'This payment cannot be made right now. Nothing was sent. Contact us if you need help.' });
      } else {
        q.used = true;
        // A repeat of the customer's own earlier payment: it waits for one answer, before any code.
        if (repeat) {
          Object.assign(p, { duplicate: { earlier: { payeeNameMasked: o.nameMasked, amount: p.amount, createdAt: new Date(Date.now() - 4 * 60_000).toISOString() } } });
          return push(p);
        }
        if (noApproval) return submit(o, p, accounts);
        Object.assign(p, { status: 'PENDING_AUTH', authentication: { kind: 'SIGNING' }, confirmBy: new Date(Date.now() + 5 * 60_000).toISOString() });
      }
      push(p);
    }, 400);
  }

  const readable = (p, o) => ({ ...p, type: READ_TYPE, creditor: view(o) });

  /**
   * The same payments as services/payments tells them in activity and receipts: its own states (settled within seconds, long before the
   * money is credited abroad), the true type, and no payee name, because the order of a payment abroad carries none.
   */
  const STATE = { PENDING_AUTH: 'PENDING_AUTH', COMPLETED: 'SETTLED', REJECTED: 'REJECTED' };
  const stateOf = (o, p) => (o.late ? 'UNKNOWN' : o.network ?? STATE[p?.status]);
  const asOrders = (payments) => [...orders.values()].reverse().flatMap((o) => {
    const p = payments.get(o.paymentId);
    const status = stateOf(o, p);
    return status ? [{ paymentId: o.paymentId, paymentType: p.type, status, pending: false, amount: p.amount, createdAt: p.createdAt, ...(status === 'SETTLED' || status === 'RETURNED' ? { settledAt: p.completedAt } : {}), progress: progress(status) }] : [];
  });

  function settle(o, p) {
    delete o.network;
    Object.assign(p, { status: 'COMPLETED', completedAt: new Date().toISOString() });
    push(p);
  }

  /** The network refuses a payment it already had: the money taken for it goes back. */
  function refuse(o, p, accounts) {
    o.network = 'FAILED';
    o.late = false;
    const from = accounts().find((a) => a.accountId === p.fromAccountId);
    if (from) { from.balance.amountMinor += p.amount.amountMinor; from.availableBalance.amountMinor += p.amount.amountMinor; }
    Object.assign(p, { status: 'REJECTED', reasonCode: 'HUB_REJECTED', reasonMessage: 'The receiving bank could not take this payment. No money moved.' });
    push(p);
  }

  async function handle(req, res, { path, url, json, problem, body, payments, keys, accounts }) {
    const m = req.method;
    if (m === 'GET' && path === '/v1/payments/overseas/corridors') return json(res, 200, { data: CORRIDORS }, { 'Cache-Control': 'no-store' }), true;
    if (m === 'POST' && path === '/v1/payments/fx-quotes') {
      const b = await body(req);
      const r = makeQuote(b);
      if (r.error) return problem(res, r.error[0], r.error[1], 'Unprocessable', {}, r.error[2]), true;
      return json(res, 200, r.quote, { 'Cache-Control': 'no-store' }), true;
    }
    if (m === 'POST' && path === '/v1/payments') {
      const b = await body(req);
      if (b.type !== 'SG_SWIFT_OUT' && b.type !== 'SG_XB_PAYNOW') return false;
      const key = req.headers['idempotency-key'];
      if (!key) return problem(res, 400, 'VALIDATION_FAILED', 'Idempotency-Key required'), true;
      const prior = keys.get(key);
      if (prior) return json(res, 202, { paymentId: prior, status: 'PENDING' }, { Location: `/v1/payments/${prior}`, 'Idempotency-Replayed': 'true' }), true;
      if (b.creditorAccount?.kind !== 'OVERSEAS') return problem(res, 422, 'VALIDATION_FAILED', 'Unprocessable'), true;
      const wrong = refuseBeneficiary(b.creditorAccount);
      if (wrong) return problem(res, 422, wrong, 'Unprocessable'), true;
      const paymentId = `pmt_${ulid()}`;
      keys.set(key, paymentId);
      const p = { paymentId, status: 'PENDING', type: b.type, fromAccountId: b.fromAccountId, amount: b.amount, createdAt: new Date().toISOString() };
      payments.set(paymentId, p);
      place(b, p, accounts);
      return json(res, 202, { paymentId, status: 'PENDING' }, { Location: `/v1/payments/${paymentId}` }), true;
    }
    const gm = path.match(/^\/v1\/payments\/(pmt_\w+)$/);
    if (m === 'GET' && gm && orders.has(gm[1])) {
      const p = payments.get(gm[1]);
      return json(res, 200, readable(p, orders.get(gm[1])), p.status === 'PENDING' ? { 'Retry-After': '1' } : {}), true;
    }
    const dm = path.match(/^\/v1\/payments\/(pmt_\w+)\/duplicate-answer$/);
    if (m === 'POST' && dm && orders.has(dm[1])) {
      const b = await body(req);
      const p = payments.get(dm[1]);
      if (p.status !== 'PENDING' || !p.duplicate) return problem(res, 409, 'PAYMENT_NOT_WAITING', 'Not waiting'), true;
      answers.push(b.confirmed);
      delete p.duplicate;
      if (b.confirmed) setTimeout(() => { Object.assign(p, { status: 'PENDING_AUTH', authentication: { kind: 'SIGNING' }, confirmBy: new Date(Date.now() + 5 * 60_000).toISOString() }); push(p); }, 300);
      else { Object.assign(p, { status: 'REJECTED', reasonCode: 'DUPLICATE_DECLINED', reasonMessage: 'You chose not to send it again.' }); push(p); }
      return json(res, 202, { paymentId: p.paymentId, status: p.status }, { Location: `/v1/payments/${p.paymentId}` }), true;
    }
    const tm = path.match(/^\/v1\/payments\/(pmt_\w+)\/tracking$/);
    if (m === 'GET' && tm) {
      const o = orders.get(tm[1]);
      if (!o) return problem(res, 404, 'PAYMENT_NOT_FOUND', 'Not found'), true;
      const WORDS = { SENT: ['Sent', 'Your bank has sent the payment.'], AT_INTERMEDIARY: ['With another bank', 'The payment is with a bank on the way to the recipient.'], CREDITED: ['Credited', "The recipient's bank has credited the payment."] };
      const steps = o.steps.map((s, i) => ({ step: s, sequence: i + 1, title: WORDS[s][0], line: WORDS[s][1], trackedAt: new Date(Date.parse(payments.get(o.paymentId).completedAt ?? payments.get(o.paymentId).createdAt) + i * 1000).toISOString() }));
      return json(res, 200, { paymentId: o.paymentId, status: o.late ? 'SENT' : (stateOf(o, payments.get(o.paymentId)) ?? 'INITIATED'), steps, late: o.late, ...(o.late ? { lateNotice: { title: 'We are looking into it', line: 'This is taking longer than usual. Your money is safe.' } } : {}) }, { 'Cache-Control': 'no-store' }), true;
    }
    if (m === 'POST' && path === '/v1/payments/step-ups') {
      const b = await body(req);
      const o = orders.get(b.binding?.paymentId);
      if (!o) return false;
      if (!b.binding.caseVersion) return problem(res, 422, 'VALIDATION_FAILED', 'Unprocessable'), true;
      if (b.binding.caseVersion !== o.caseVersion) return problem(res, 409, 'CASE_CHANGED', 'Conflict', {}, 'The payment changed. Check it again.'), true;
      const challengeId = `sup_${ulid()}`;
      challenges.set(challengeId, { action: b.action, binding: { paymentId: o.paymentId }, left: 3 });
      return json(res, 201, { challengeId, action: b.action, method: 'SMS_OTP', status: 'PENDING', expiresAt: new Date(Date.now() + 300000).toISOString(), attemptsRemaining: 3 }), true;
    }
    const sm = path.match(/^\/v1\/payments\/(pmt_\w+)\/step-up$/);
    if (m === 'POST' && sm && orders.has(sm[1])) {
      const b = await body(req);
      const p = payments.get(sm[1]);
      const o = orders.get(sm[1]);
      if (p.status !== 'PENDING_AUTH') return problem(res, 409, 'PAYMENT_NOT_PENDING', 'Not pending'), true;
      if (!tokens.has(b.stepUpToken)) return problem(res, 422, 'STEP_UP_INVALID', 'Invalid'), true;
      tokens.delete(b.stepUpToken);
      p.status = 'PENDING';
      o.signed = (o.signed ?? 0) + 1;
      // The bank asks again for another code, once: the payment waits a moment, then waits for the customer again.
      if (askAgain) {
        askAgain = false;
        setTimeout(() => push(p), 100);
        setTimeout(() => {
          o.caseVersion = randomBytes(16).toString('hex');
          Object.assign(p, { status: 'PENDING_AUTH', authentication: { kind: 'SIGNING' }, confirmBy: new Date(Date.now() + 5 * 60_000).toISOString() });
          push(p);
        }, 1500);
        return json(res, 202, { paymentId: p.paymentId, status: 'PENDING' }, { Location: `/v1/payments/${p.paymentId}` }), true;
      }
      // The bank holds the payment for a call before it goes on: it stays PENDING and carries the hold, as at home.
      if (callBack) {
        Object.assign(p, { hold: { callBackBy: new Date(Date.now() + 4 * 3_600_000).toISOString(), holdExpiresAt: new Date(Date.now() + 24 * 3_600_000).toISOString(), contact: { phoneMasked: '+65 •••• 0001', bankName: 'Harbour Bank' } } });
        setTimeout(() => push(p), 300);
        return json(res, 202, { paymentId: p.paymentId, status: 'PENDING' }, { Location: `/v1/payments/${p.paymentId}` }), true;
      }
      // A payment that stays PENDING for another reason: nothing says why, and nothing moves.
      if (stall) return json(res, 202, { paymentId: p.paymentId, status: 'PENDING' }, { Location: `/v1/payments/${p.paymentId}` }), true;
      setTimeout(() => {
        submit(o, p, accounts);
      }, 300);
      return json(res, 202, { paymentId: p.paymentId, status: 'PENDING' }, { Location: `/v1/payments/${p.paymentId}` }), true;
    }
    // Test hooks: a shorter hold, a changed beneficiary, the next tracking step, a late payment, a network that keeps payments in
    // flight, and how those end: settled or refused. A settled one can come back.
    if (m === 'POST' && path === '/__m6/hold') { holdSeconds = Number(url.searchParams.get('seconds')) || null; return json(res, 204, {}), true; }
    if (m === 'POST' && path === '/__m6/change') { for (const o of orders.values()) o.caseVersion = randomBytes(16).toString('hex'); return json(res, 204, {}), true; }
    if (m === 'POST' && path === '/__m6/advance') {
      for (const o of orders.values()) { const next = o.steps.length === 1 ? 'AT_INTERMEDIARY' : o.steps.length === 2 ? 'CREDITED' : null; if (next) { o.steps.push(next); pushTracking(o.paymentId); } }
      return json(res, 204, {}), true;
    }
    // A bank whose rules send a payment abroad without a code; and how many orders the bank holds, and how many of them it sent.
    if (m === 'POST' && path === '/__m6/no-approval') { noApproval = true; return json(res, 204, {}), true; }
    if (m === 'GET' && path === '/__m6/orders') return json(res, 200, { made: orders.size, sent: [...orders.values()].filter((o) => o.network === 'SENT' || payments.get(o.paymentId).status === 'COMPLETED').length }), true;
    // The bank holds the next confirmed payment for a call; then lets it go on, or ends it.
    if (m === 'POST' && path === '/__m6/call-back') { callBack = true; return json(res, 204, {}), true; }
    if (m === 'POST' && path === '/__m6/repeat') { repeat = true; return json(res, 204, {}), true; }
    if (m === 'POST' && path === '/__m6/ask-again') { askAgain = true; return json(res, 204, {}), true; }
    if (m === 'GET' && path === '/__m6/answers') return json(res, 200, { answers, signed: [...orders.values()].map((o) => o.signed ?? 0) }), true;
    if (m === 'POST' && path === '/__m6/stall') { stall = true; return json(res, 204, {}), true; }
    if (m === 'POST' && (path === '/__m6/call-back-release' || path === '/__m6/call-back-cancel')) {
      for (const o of orders.values()) {
        const p = payments.get(o.paymentId);
        if (!p.hold) continue;
        delete p.hold;
        if (path.endsWith('release')) submit(o, p, accounts);
        else { Object.assign(p, { status: 'REJECTED', reasonCode: 'HOLD_CANCELLED', reasonMessage: 'The bank could not reach you in time. Nothing was sent.' }); push(p); }
      }
      return json(res, 204, {}), true;
    }
    if (m === 'POST' && path === '/__m6/slow') { slowNetwork = true; return json(res, 204, {}), true; }
    if (m === 'POST' && (path === '/__m6/settle' || path === '/__m6/refuse')) {
      for (const o of orders.values()) {
        if (o.network !== 'SENT') continue;
        if (path === '/__m6/settle') settle(o, payments.get(o.paymentId));
        else refuse(o, payments.get(o.paymentId), accounts);
      }
      return json(res, 204, {}), true;
    }
    if (m === 'POST' && path === '/__m6/return') {
      for (const o of orders.values()) if (payments.get(o.paymentId).status === 'COMPLETED') o.network = 'RETURNED';
      return json(res, 204, {}), true;
    }
    if (m === 'POST' && path === '/__m6/late') { for (const o of orders.values()) o.late = true; return json(res, 204, {}), true; }
    return false;
  }
  return { handle, reset, asOrders };
}

/** A cross-border PayNow lookup (India, UPI). */
export const XB_PROXIES = { XB_PROXY: { '+919876543210': ['Rahul S***', '+91 ******3210'] }, XB_VPA: { 'rahul@okbank': ['Rahul S***', 'r****@okbank'] } };
