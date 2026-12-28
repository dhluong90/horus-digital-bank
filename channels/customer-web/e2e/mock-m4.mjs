// The M4 reads and the recall write of payments-bff (#318 to #322), for the stand-in edge: activity per account, entry, receipt,
// alerts and recall. Shapes follow services/payments openapi 0.19.0 with the BFF's `progress` added. Seeded around the app's pinned
// hour (?hour=12, Singapore time) so "Today" and "Yesterday" are stable.
const sgd = (amountMinor) => ({ currency: 'SGD', amountMinor });
const DAY = 86_400_000;
const SGT = 8 * 3_600_000;
const at = (daysBack, hour, minute = 0) => new Date(Math.floor((Date.now() + SGT) / DAY) * DAY - SGT - daysBack * DAY + (hour * 60 + minute) * 60_000).toISOString();
const pid = (n) => `pmt_${String(n).padStart(26, '0')}`;
const PAGE = 20;

const WORDS = {
  SETTLED: ['Sent', 'The money reached the receiving bank.'],
  UNKNOWN: ['Checking your payment', 'Do not pay again. We will tell you.'],
  SENT: ['On its way', 'The payment network has it. This usually takes a few seconds.'],
  FAILED: ['Not sent', 'The payment was not sent and no money moved.'],
  RETURNED: ['It came back', 'The money is back in your account.'],
  AUTHORISED: ['Checking your payment', 'We are checking it before it goes. No money has moved yet.'],
  SCHEDULED: ['Checking your payment', 'We are checking it before it goes. No money has moved yet.'],
  EXPIRED: ['The time to confirm has passed', 'Nothing was sent.'],
  PENDING_AUTH: ['Waiting for you', 'Confirm it is you to send this payment.'],
  REJECTED: ['Not sent', 'The payment was not sent and no money moved.'],
};
export const progress = (status) => ({ headline: WORDS[status][0], detail: WORDS[status][1] });

/** `made(id)` is a payment made in the app at home, as its receipt tells it.
 *  `abroad()` lists the payments abroad of the M6 stand-in as payments orders: they show in the same activity and receipts. */
export function createM4({ abroad = () => [], made = () => undefined } = {}) {
  let orders, entries, alerts, recalls, nextCaseId;

  function reset() {
    const order = (n, status, type, payeeName, minor, created, settled) => ({ paymentId: pid(n), paymentType: type, status, pending: false, payeeName, reference: `HB 0912 0011 ${7000 + n}`, amount: sgd(minor), createdAt: created, ...(settled ? { settledAt: settled } : {}), progress: progress(status) });
    orders = new Map([
      [pid(1), order(1, 'SETTLED', 'SG_P2P', 'Ben L***', 25000, at(1, 20, 44), at(1, 20, 44))],
      [pid(2), order(2, 'RETURNED', 'SG_P2P', 'Siti R***', 12000, at(1, 14, 10), at(1, 14, 40))],
      [pid(3), order(3, 'UNKNOWN', 'SG_P2P', 'Island Telco', 4800, at(0, 9, 18))],
      [pid(4), order(4, 'SETTLED', 'BILL_PAYMENT', 'Sunrise Utilities', 9215, at(1, 9, 2), at(1, 9, 2))],
      [pid(7), order(7, 'REJECTED', 'SG_FAST_ACCOUNT', 'Mei L***', 100300, at(1, 15, 30))],
      [pid(5), order(5, 'REJECTED', 'SG_P2P', 'Ben L***', 8000, at(1, 7))],
      [pid(6), order(6, 'SETTLED', 'SG_P2P', 'Ben L***', 6000, at(6, 12), at(6, 12))],
    ]);
    const e = (id, dir, minor, when, extra = {}) => ({ entryId: id, direction: dir, amount: sgd(minor), postedAt: when, bookingDate: when.slice(0, 10), ...extra });
    entries = {
      '100-200001-1': [
        e('e1', 'CREDIT', 5000, at(0, 9, 19), { reference: 'R-IN-1', counterpartyNameMasked: 'Tan W*** J***', entryType: 'PAYNOW_CREDIT' }),
        e('e2', 'CREDIT', 12000, at(0, 9, 15), { reference: 'R-RET-1', counterpartyNameMasked: 'Siti R***', entryType: 'RETURN', payment: orders.get(pid(2)) }),
        e('e3', 'DEBIT', 25000, at(1, 20, 44), { reference: 'R-OUT-1', payment: orders.get(pid(1)) }),
        e('e4', 'DEBIT', 9215, at(1, 9, 2), { reference: 'R-BILL-1', payment: orders.get(pid(4)) }),
        ...Array.from({ length: 19 }, (_, i) => e(`e${10 + i}`, 'DEBIT', 1000 + i, at(5 + i, 12), { reference: `R-OLD-${i}`, description: `Card purchase ${i + 1}` })),
      ],
      '100-200002-9': [e('s1', 'CREDIT', 342, at(1, 6), { reference: 'R-INT-1', description: 'Savings interest', entryType: 'INTEREST' })],
    };
    alerts = [
      { alertId: 'alt_1', kind: 'CREDIT_RECEIVED', title: 'Money received', body: 'Tan W*** J*** sent you S$50.00.', accountId: '100-200001-1', amount: sgd(5000), counterpartyNameMasked: 'Tan W*** J***', createdAt: at(0, 9, 19) },
      { alertId: 'alt_2', kind: 'PAYMENT_RETURNED', title: 'It came back', body: 'S$120.00 is back in Everyday. The account could not receive it.', paymentId: pid(2), accountId: '100-200001-1', amount: sgd(12000), counterpartyNameMasked: 'Siti R***', createdAt: at(0, 9, 15) },
      { alertId: 'alt_3', kind: 'PAYMENT_RETURNED', topic: 'PLAN_PAYMENT_MISSED', title: 'We did not make a repeating payment', body: 'S$500.00 to Tan W*** M*** was due on 1 Dec 2026. Nothing was sent. If you still want to pay it, make the payment yourself.', accountId: '100-200001-1', createdAt: at(1, 8) },
      { alertId: 'alt_4', kind: 'PAYMENT_RETURNED', topic: 'PLAN_PAYMENT_FAILED', title: 'We could not send a repeating payment', body: 'S$80.00 to Ben L*** was due on 2 Dec 2026. Nothing was sent. If you still want to pay it, make the payment yourself.', paymentId: pid(5), accountId: '100-200001-1', amount: sgd(8000), counterpartyNameMasked: 'Ben L***', createdAt: at(1, 7) },
      { alertId: 'alt_5', kind: 'PAYMENT_RETURNED', topic: 'LIMIT_RAISED', title: 'Your higher limit has started', body: 'Your PayNow limit went up to S$5,000.00 a day. If you did not ask for this, lower it in Limits and contact us.', createdAt: at(2, 9) },
      { alertId: 'alt_6', kind: 'PAYMENT_RETURNED', topic: 'MONEY_LOCK_RELEASED', title: 'Your locked money is available again', body: 'The lock on S$2,000.00 has ended. If you did not ask for this, lock it again in Money Lock and contact us.', accountId: '100-200002-9', amount: sgd(200000), createdAt: at(2, 8) },
      { alertId: 'alt_7', kind: 'PAYMENT_RETURNED', topic: 'LIMIT_RAISE_REQUESTED', title: 'A higher limit was requested', body: 'We received a request to raise your PayNow limit to S$5,000.00 a day. It starts after a waiting time. If this was not you, choose "Keep my current limit" in Limits and contact us.', createdAt: at(3, 9) },
      { alertId: 'alt_8', kind: 'PAYMENT_RETURNED', topic: 'MONEY_LOCK_UNLOCK_REQUESTED', title: 'An unlock of your money was requested', body: 'We received a request to unlock S$2,000.00. It unlocks after a waiting time. If this was not you, choose "Keep it locked" in Money Lock and contact us.', accountId: '100-200002-9', createdAt: at(4, 8) },
      { alertId: 'alt_9', kind: 'PAYMENT_RETURNED', topic: 'RECALL_REFUSED', title: 'We could not get this payment back', body: 'S$60.00 to Ben L***. Nothing was returned. Open the payment to see your request, or contact us if you need help.', paymentId: pid(6), accountId: '100-200001-1', createdAt: at(4, 7) },
      { alertId: 'alt_10', kind: 'PAYMENT_RETURNED', topic: 'MANDATE_REQUESTED', title: 'New direct debit request', body: 'Greatline Insurance asks to take payments from your account. The last day to answer is 21 Dec 2026. If you do not know them, decline it.', accountId: '100-200001-1', createdAt: at(5, 7) },
      { alertId: 'alt_11', kind: 'PAYMENT_RETURNED', topic: 'PLAN_STOPPED', title: 'A repeating payment was stopped', body: 'S$500.00 to Tan W*** M*** will not be sent any more. If this was not you, contact us.', accountId: '100-200001-1', createdAt: at(6, 7) },
      { alertId: 'alt_12', kind: 'PAYMENT_RETURNED', topic: 'PLAN_PAYMENT_SKIPPED', title: 'A repeating payment was skipped', body: 'S$80.00 to Ben L***, due on 18 Dec 2026, will not be sent. No more payments are left in this plan. If this was not you, contact us.', accountId: '100-200001-1', createdAt: at(6, 6) },
      { alertId: 'alt_13', kind: 'PAYMENT_RETURNED', topic: 'SCHEDULED_PAYMENT_CANCELLED', title: 'A scheduled payment was cancelled', body: 'S$120.00 to Siti R***, due on 21 Dec 2026, will not be sent. If this was not you, contact us.', accountId: '100-200001-1', createdAt: at(6, 5) },
      { alertId: 'alt_14', kind: 'PAYMENT_RETURNED', topic: 'PLAN_NOT_SET_UP', title: 'A repeating payment was not set up', body: 'S$500.00 to Tan W*** M*** was not confirmed. Nothing was sent. No later payments will be sent. If you still want this plan, set it up again.', accountId: '100-200001-1', createdAt: at(6, 4) },
    ];
    recalls = new Map([[pid(6), { recallId: 'rcl_0', status: 'REFUSED', caseReference: 'RC-1000', requestedAt: at(5, 12), answeredAt: at(4, 7), reason: 'MISTAKE' }]]);
    nextCaseId = 1;
  }
  reset();

  const view = (r) => ({ recallId: r.recallId, status: r.status, caseReference: r.caseReference, requestedAt: r.requestedAt, ...(r.answeredAt ? { answeredAt: r.answeredAt } : {}) });
  const receipt = (p) => ({ payment: p, fromAccountId: p.fromAccountId ?? '100-200001-1', hubReference: `HUB-${p.paymentId.slice(-4)}`, ...(p.settledAt ? { bookingDate: p.settledAt.slice(0, 10) } : {}), ...(recalls.has(p.paymentId) ? { recall: view(recalls.get(p.paymentId)) } : {}) });

  /** Answers a request, or returns false when the route is not an M4 one. */
  async function handle(req, res, { path, url, json, problem, body }) {
    if (req.method === 'POST' && path === '/__m4/reset') return reset(), json(res, 204, {}), true;
    // Test hook: the receiving bank answers the open recall.
    const hook = path.match(/^\/__m4\/recall-(agreed|refused)$/);
    if (req.method === 'POST' && hook) {
      for (const r of recalls.values()) Object.assign(r, { status: hook[1] === 'agreed' ? 'ACCEPTED' : 'REFUSED', answeredAt: new Date().toISOString() });
      return json(res, 204, {}), true;
    }
    if (req.method === 'GET' && path === '/v1/payments/alerts') return json(res, 200, { data: alerts, hasNext: false }, { 'Cache-Control': 'no-store' }), true;
    let m = path.match(/^\/v1\/payments\/accounts\/([^/]+)\/activity$/);
    if (req.method === 'GET' && m) {
      const far = m[1] === '100-200001-1' ? abroad() : [];
      const booked = far.filter((p) => p.settledAt).map((p) => ({ entryId: `x-${p.paymentId}`, direction: 'DEBIT', amount: p.amount, postedAt: p.settledAt, bookingDate: p.settledAt.slice(0, 10), reference: `HUB-${p.paymentId.slice(-4)}`, payment: p }));
      const all = entries[m[1]] && [...booked, ...entries[m[1]]];
      if (!all) return problem(res, 404, 'ACCOUNT_NOT_FOUND', 'Not found'), true;
      const from = Number(url.searchParams.get('cursor') ?? 0);
      const data = all.slice(from, from + PAGE);
      const more = from + PAGE < all.length;
      const inProgress = from === 0 && m[1] === '100-200001-1' ? [...far.filter((p) => p.status === 'UNKNOWN' || p.status === 'SENT'), orders.get(pid(3))] : [];
      const notSent = from === 0 && m[1] === '100-200001-1' ? [{ at: at(1, 15, 30), payment: orders.get(pid(7)) }] : [];
      return json(res, 200, { data, inProgress, notSent, hasNext: more, ...(more ? { nextCursor: String(from + PAGE) } : {}) }, { 'Cache-Control': 'no-store' }), true;
    }
    m = path.match(/^\/v1\/payments\/accounts\/([^/]+)\/activity\/entry$/);
    if (req.method === 'GET' && m) {
      const found = (entries[m[1]] ?? []).find((x) => x.reference === url.searchParams.get('reference'));
      if (!found) return problem(res, 404, 'ENTRY_NOT_FOUND', 'Not found'), true;
      return json(res, 200, { entry: found, ...(found.entryType === 'PAYNOW_CREDIT' ? { payerNote: 'Dinner' } : {}) }, { 'Cache-Control': 'no-store' }), true;
    }
    m = path.match(/^\/v1\/payments\/(pmt_\w+)\/(receipt|recall)$/);
    if (m) {
      const far = abroad().find((x) => x.paymentId === m[1]);
      const p = far ?? orders.get(m[1]) ?? made(m[1]);
      if (!p) return problem(res, 404, 'PAYMENT_NOT_FOUND', 'Not found'), true;
      if (m[2] === 'receipt' && req.method === 'GET') {
        if (String(req.headers.accept).includes('text/plain')) {
          res.writeHead(200, { 'Content-Type': 'text/plain', 'Content-Disposition': `attachment; filename="receipt-${p.paymentId}.txt"` });
          return res.end(`Payment receipt\nReference: ${p.reference}\nAmount: SGD ${(p.amount.amountMinor / 100).toFixed(2)}\nTo: ${p.payeeName}\n`), true;
        }
        return json(res, 200, { ...receipt(p), ...(far ? { recallOptions: { allowed: false, stepUpRequired: false } } : {}) }, { 'Cache-Control': 'no-store' }), true;
      }
      if (m[2] === 'recall' && req.method === 'GET') {
        const r = recalls.get(p.paymentId);
        return r ? json(res, 200, view(r), { 'Cache-Control': 'no-store' }) : problem(res, 404, 'RECALL_NOT_FOUND', 'Not found'), true;
      }
      if (m[2] === 'recall' && req.method === 'POST') {
        const b = await body(req);
        if (!/^[A-Z_]{1,32}$/.test(b.reason ?? '')) return problem(res, 400, 'VALIDATION_FAILED', 'Invalid'), true;
        if (p.status !== 'SETTLED' || p.paymentType !== 'SG_P2P') return problem(res, 422, 'RECALL_NOT_ALLOWED', 'Not allowed'), true;
        if (recalls.has(p.paymentId)) return problem(res, 409, 'RECALL_ALREADY_OPEN', 'Open'), true;
        const r = { recallId: `rcl_${nextCaseId++}`, status: 'REQUESTED', caseReference: `RC-${1000 + nextCaseId}`, requestedAt: new Date().toISOString(), reason: b.reason };
        recalls.set(p.paymentId, r);
        return json(res, 201, view(r), { 'Cache-Control': 'no-store' }), true;
      }
    }
    return false;
  }
  return { reset, handle };
}
