// A stand-in for Keycloak and `payments` (services/payments/api/openapi.yaml 0.37.0) for the back-office tests and screenshots.
// It signs people in with the authorization code flow and PKCE, checks the bearer token's scope on every call, and holds the
// repair queue, match, trace, limit and switch state in memory. POST /__reset puts the seed back.
import { createServer } from 'node:http';
import { createHash, randomBytes } from 'node:crypto';

const PORT = Number(process.env.MOCK_PORT ?? 8199);
const RE = '/realms/horus-bank/protocol/openid-connect';
const MIN = 60_000;
const HOUR = 3_600_000;
const iso = (ms) => new Date(ms).toISOString();
const sgd = (amountMinor) => ({ currency: 'SGD', amountMinor });

const READ = 'svc:payments.ops.read';
const MAKE = 'svc:payments.ops.make';
const CHECK = 'svc:payments.ops.check';
// Limits, switches, blocks, held payments and recalls: the realm gives these to the maker and the checker, not the viewer (scopeMappings).
const OPERATOR = ['payments:operator', 'svc:payments.callback-ops', 'svc:payments.recall-approve', 'svc:payments.held-decisions'];
// The realm role the API asks for on every call, whatever the scope.
const SESSION = 'payments-operator';
const USERS = {
  aisha: { sub: 'usr_aisha.tan', name: 'Aisha Tan', linked: ['party_siti'], roles: ['payments-ops-maker', SESSION], scope: [READ, MAKE, ...OPERATOR], blurb: 'Maker. Prepares repairs and requests.' },
  daniel: { sub: 'usr_daniel.koh', name: 'Daniel Koh', linked: ['NONE'], roles: ['payments-ops-checker', SESSION], scope: [READ, CHECK, ...OPERATOR], blurb: 'Checker. Approves what a maker prepares.' },
  mei: { sub: 'usr_mei.ong', name: 'Mei Ong', roles: ['payments-ops-viewer', SESSION], scope: [READ], blurb: 'Viewer. Reads and exports masked evidence.' },
};

// The bank profile's failure reasons (payments.ops.repair.failed-reasons); the case detail lists them as `failedReasons`.
const FAILED_REASONS = ['NOT_RECEIVED_BY_HUB', 'REJECTED_BY_HUB', 'CUSTOMER_CANCELLED', 'OPERATOR_RELEASED'];
// The hub's answer to "Check the hub", by case: settled, rejected, or no such order.
const HUB_ANSWER = { rc_0048: { hubStatus: 'RJCT', hubReference: 'HUB-7748-C' }, rc_0050: { hubStatus: 'NOT_FOUND' } };
const SUPPORTS = { RESOLVE_SETTLED: 'ACSC', RELEASE: 'NOT_FOUND' };

let S;
function seed() {
  const now = Date.now();
  S = {
    seq: 100,
    missed: [],
    audit: [],
    cases: [
      { caseId: 'rc_0042', paymentId: 'pay_01JH0042', kind: 'PAYMENT_UNKNOWN', reasonCode: 'HUB_NO_ANSWER', reasonText: 'We sent this payment once at 11:02 pm. The hub did not answer within 30 seconds.', status: 'OPEN', amount: sgd(25000), openedAt: iso(now - 10.5 * HOUR), rejectCount: 0, flaggedForSupervisor: false, hubChecks: [], audit: [{ action: 'OPENED', actor: 'system', actorName: 'System', actorRole: 'SYSTEM', at: iso(now - 10.5 * HOUR) }] },
      { caseId: 'rc_0048', paymentId: 'pay_01JH0048', kind: 'PAYMENT_UNKNOWN', reasonCode: 'HUB_NO_ANSWER', status: 'OPEN', amount: sgd(4800), openedAt: iso(now - 65 * MIN), rejectCount: 0, flaggedForSupervisor: false, hubChecks: [], audit: [{ action: 'OPENED', actor: 'system', actorName: 'System', actorRole: 'SYSTEM', at: iso(now - 65 * MIN) }] },
      { caseId: 'rc_0050', paymentId: 'pay_01JH0050', kind: 'PAYMENT_UNKNOWN', reasonCode: 'HUB_NO_ANSWER', reasonText: 'We sent this payment once at 9:40 pm. The hub never acknowledged it.', status: 'OPEN', amount: sgd(12500), openedAt: iso(now - 3 * HOUR), rejectCount: 0, flaggedForSupervisor: false, hubChecks: [], audit: [{ action: 'OPENED', actor: 'system', actorName: 'System', actorRole: 'SYSTEM', at: iso(now - 3 * HOUR) }] },
      { caseId: 'rc_3000', paymentId: 'pay_01JH3000', kind: 'PAYMENT_UNKNOWN', reasonCode: 'HUB_NO_ANSWER', status: 'OPEN', amount: sgd(300000), openedAt: iso(now - 14 * HOUR), claimedBy: 'usr_rina.lau', claimedByName: 'Rina Lau', leaseUntil: iso(now + 12 * MIN), rejectCount: 0, flaggedForSupervisor: false, hubChecks: [], audit: [{ action: 'OPENED', actor: 'system', actorName: 'System', actorRole: 'SYSTEM', at: iso(now - 14 * HOUR) }] },
    ],
    payments: [
      { paymentId: 'pay_01JH0042', paymentType: 'SG_P2P', partyId: 'party_satish', status: 'UNKNOWN', currency: 'SGD', amountMinor: 25000, endToEndId: 'E2E0042', hubReference: 'HB 1215 0011 0042', debtorName: 'Satish K****', creditorName: 'Ben L***', createdAt: iso(now - 10.5 * HOUR), repairCaseId: 'rc_0042' },
      { paymentId: 'pay_01JH0050', paymentType: 'SG_FAST', partyId: 'party_satish', status: 'UNKNOWN', currency: 'SGD', amountMinor: 12500, endToEndId: 'E2E0050', debtorName: 'Satish K****', creditorName: 'Ben L***', createdAt: iso(now - 3 * HOUR), repairCaseId: 'rc_0050' },
      { paymentId: 'pay_01JH0377', paymentType: 'SG_P2P', partyId: 'party_satish', status: 'SENT', currency: 'SGD', amountMinor: 7500, endToEndId: 'E2E0377', hubReference: 'HB 1215 0011 0377', debtorName: 'Satish K****', creditorName: 'Ben L***', createdAt: iso(now - 20 * HOUR) },
      { paymentId: 'pay_01JH0951', paymentType: 'SG_BILL', partyId: 'party_satish', status: 'SETTLED', currency: 'SGD', amountMinor: 4800, endToEndId: 'E2E0951', hubReference: 'HB 1210 0011 0951', debtorName: 'Satish K****', creditorName: 'Island T***', createdAt: iso(now - 5 * 24 * HOUR) },
    ],
    runs: [
      { runId: 'mr_1215', businessDate: '2026-12-15', revision: 2, dayStatus: 'CLOSED_PROVISIONAL', generatedAt: iso(now - 4 * HOUR), ourCount: 1284, hubCount: 1285, matched: 1279, mismatched: 3, hubOnly: 1, oursOnlyExceptions: 1, oursOnlyPending: 0, changedAfterClose: 0, totalsAgree: false, differenceExplained: true, settledAgrees: false, allAgree: false, hubTotals: [], ourTotals: [], totalsDifference: [], createdAt: iso(now - 4 * HOUR) },
      { runId: 'mr_1214', businessDate: '2026-12-14', revision: 1, dayStatus: 'CLOSED_PROVISIONAL', generatedAt: iso(now - 28 * HOUR), ourCount: 1191, hubCount: 1191, matched: 1191, mismatched: 0, hubOnly: 0, oursOnlyExceptions: 0, oursOnlyPending: 0, changedAfterClose: 0, totalsAgree: true, differenceExplained: true, settledAgrees: true, allAgree: true, hubTotals: [], ourTotals: [], totalsDifference: [], createdAt: iso(now - 28 * HOUR) },
    ],
    items: {
      mr_1215: [
        { itemId: 'mi_1', outcome: 'MISMATCH', paymentId: 'pay_01JH0042', endToEndId: 'E2E0042', hubReference: 'HB 1215 0011 0042', ourStatus: 'UNKNOWN', ourClass: 'UNKNOWN', hubStatus: 'ACSC', hubClass: 'SETTLED', amount: sgd(25000), classification: 'EXCEPTION', detail: 'We told the customer nothing final. The hub settled it at 11:02 pm.', needsWork: true },
        { itemId: 'mi_2', outcome: 'MISMATCH', paymentId: 'pay_01JH0231', hubReference: 'HB 1215 0014 0231', ourStatus: 'COMPLETED', hubStatus: 'RJCT', amount: sgd(4800), classification: 'EXCEPTION', needsWork: true },
        { itemId: 'mi_3', outcome: 'MISMATCH', paymentId: 'pay_01JH0316', hubReference: 'HB 1215 0027 0316', ourStatus: 'SENT', hubStatus: 'ACSC', amount: sgd(300000), classification: 'IN_FLIGHT', needsWork: true },
        { itemId: 'mi_4', outcome: 'HUB_ONLY', hubReference: 'HUB-88120', hubStatus: 'ACSC', amount: sgd(12000), classification: 'LATE_ITEM', needsWork: true },
        { itemId: 'mi_5', outcome: 'OURS_ONLY', paymentId: 'pay_01JH0377', hubReference: 'HB 1215 0011 0377', ourStatus: 'SENT', amount: sgd(7500), classification: 'EXCEPTION', needsWork: true },
        { itemId: 'mi_6', outcome: 'MATCHED', paymentId: 'pay_01JH0951', hubReference: 'HB 1210 0011 0951', ourStatus: 'COMPLETED', hubStatus: 'ACSC', amount: sgd(4800), needsWork: false },
      ],
      mr_1214: [{ itemId: 'mi_9', outcome: 'MATCHED', paymentId: 'pay_01JH0900', ourStatus: 'COMPLETED', hubStatus: 'ACSC', amount: sgd(9900), needsWork: false }],
    },
    caps: [
      { limitType: 'SG_P2P', channel: 'ALL', dailyLimit: sgd(500000), perPaymentLimit: sgd(200000), approvedBy: 'usr_daniel.koh', approvedAt: iso(now - 9 * 24 * HOUR) },
      // AT-07: three caps of one payment type, one per channel; the stricter applies.
      { limitType: 'SG_FAST', channel: 'MOBILE', dailyLimit: sgd(100000), perPaymentLimit: sgd(10000), approvedBy: 'usr_daniel.koh', approvedAt: iso(now - 2 * HOUR) },
      { limitType: 'SG_FAST', channel: 'ALL', dailyLimit: sgd(100000), perPaymentLimit: sgd(50000), approvedBy: 'usr_daniel.koh', approvedAt: iso(now - 2 * HOUR) },
      { limitType: 'SG_FAST', channel: 'WEB', dailyLimit: sgd(100000), perPaymentLimit: sgd(20000), approvedBy: 'usr_daniel.koh', approvedAt: iso(now - 2 * HOUR) },
    ],
    limitChanges: [{ changeId: 'lc_1', limitType: 'SG_P2P', channel: 'ALL', dailyLimit: sgd(300000), perPaymentLimit: sgd(200000), status: 'PENDING_APPROVAL', reason: 'Lower limit while the new proxy checks settle in.', proposedBy: 'usr_aisha.tan', proposedAt: iso(now - 20 * HOUR), version: 1 }],
    switches: [],
    switchChanges: [],
    blocks: [{ blockId: 'pb_1', partyId: 'party_siti', status: 'PENDING_APPROVAL', reason: 'Customer reports a lost phone.', createdBy: 'usr_rina.lau', createdByName: 'Rina Lau', partyNameMasked: 'Siti B** R***', createdAt: iso(now - 2 * HOUR), expiresAt: iso(now + 21 * HOUR), version: 1 },
      // Approved blocks, for the list and for a checker to lift (#666).
      { blockId: 'pb_2', partyId: 'C-1001', status: 'APPROVED', orderPaymentType: 'SG_P2P', paymentType: 'SG_P2P', reason: 'Customer did not know the payee.', createdBy: 'usr_aisha.tan', createdByName: 'Aisha Tan', approvedBy: 'usr_daniel.koh', approvedByName: 'Daniel Koh', partyNameMasked: 'Satish K***', createdAt: iso(now - 26 * HOUR), approvedAt: iso(now - 25 * HOUR), expiresAt: iso(now + 24 * HOUR), version: 2 },
      { blockId: 'pb_3', partyId: 'C-4418', status: 'APPROVED', reason: 'Card and phone stolen together.', createdBy: 'usr_rina.lau', createdByName: 'Rina Lau', approvedBy: 'usr_daniel.koh', approvedByName: 'Daniel Koh', partyNameMasked: 'Farah A***', createdAt: iso(now - 6 * 24 * HOUR), approvedAt: iso(now - 6 * 24 * HOUR + HOUR), expiresAt: iso(now + 24 * HOUR), version: 2 },
    ],
    // Requests for money back (#683). mr_ is the match run, so a recall is rcl_.
    recalls: [
      { recallId: 'rcl_1', paymentId: 'pay_01JH0951', partyId: 'party_satish', status: 'REQUESTED', reason: 'MISTAKE', evidence: 'I typed the wrong account', requestedAt: iso(now - 3 * HOUR), amount: sgd(4800), creditorNameMasked: 'Ben L***', paymentType: 'SG_P2P', paidAt: iso(now - 5 * 24 * HOUR) },
      { recallId: 'rcl_2', paymentId: 'pay_01JH0960', partyId: 'party_siti', status: 'REQUESTED', reason: 'WRONG_AMOUNT', requestedAt: iso(now - 1 * HOUR), amount: sgd(125000), creditorNameMasked: 'Tan W*** M***', paymentType: 'SG_FAST_ACCOUNT', paidAt: iso(now - 26 * HOUR) },
    ],
  };
}
seed();

const sessions = new Map(); // code -> { user, challenge }
const problem = (res, status, code, title, detail, violations) => json(res, status, { type: `urn:horus:problem:${code.toLowerCase()}`, title, status, code, detail, ...(violations ? { violations } : {}) }, { 'Content-Type': 'application/problem+json' });
function json(res, status, body, headers = {}) {
  res.writeHead(status, { 'Content-Type': 'application/json', ...headers });
  res.end(JSON.stringify(body));
}
const b64 = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
function tokenFor(u) {
  return `${b64({ alg: 'none', typ: 'JWT' })}.${b64({ sub: u.sub, name: u.name, scope: u.scope.join(' '), realm_access: { roles: u.roles }, ...(u.linked ? { linked_customer_id: u.linked } : {}), exp: Math.floor(Date.now() / 1000) + 3600 })}.x`;
}
function caller(req) {
  const m = /^Bearer (.+)$/.exec(req.headers.authorization ?? '');
  if (!m) return null;
  try {
    const c = JSON.parse(Buffer.from(m[1].split('.')[1], 'base64url').toString());
    return { sub: c.sub, name: c.name, scopes: new Set(String(c.scope).split(' ')), roles: c.realm_access?.roles ?? [], linked: c.linked_customer_id };
  } catch {
    return null;
  }
}
const readBody = (req) => new Promise((resolve) => {
  let d = '';
  req.on('data', (c) => (d += c));
  req.on('end', () => resolve(d ? JSON.parse(d) : {}));
});
const nextId = (p) => `${p}_${++S.seq}`;
const leaseLive = (c) => c.leaseUntil && Date.parse(c.leaseUntil) > Date.now();
const view = (c) => {
  const { hubChecks, audit, ...rest } = c;
  void hubChecks; void audit;
  return { version: 0, ...rest, ageing: { ageSeconds: Math.floor((Date.now() - Date.parse(c.openedAt)) / 1000), dueAt: iso(Date.parse(c.openedAt) + 24 * HOUR), breached: false } };
};
const logAudit = (c, action, u, role, detail) => {
  c.version = (c.version ?? 0) + 1;
  c.audit.push({ action, actor: u.sub, actorName: u.name, actorRole: role, ...(detail ? { detail } : {}), at: iso(Date.now()) });
};
const roleOf = (u) => (u.scopes.has(CHECK) ? 'CHECKER' : 'MAKER');
const need = (res, u, ...scopes) => {
  if (!u) { problem(res, 401, 'UNAUTHENTICATED', 'Sign in again', 'The token is missing or not valid.'); return false; }
  if (!u.roles.includes(SESSION) || !scopes.some((s) => u.scopes.has(s))) { problem(res, 403, 'FORBIDDEN', 'Not allowed', 'Your role does not open this operation.'); return false; }
  return true;
};
// The realm role the API asks for beside the scope: on limits, switches and blocks (D-150) and on requests for money back (D-152).
const needRole = (res, u, ...roles) => {
  if (roles.some((r) => u.roles.includes(`payments-ops-${r}`))) return true;
  problem(res, 403, 'FORBIDDEN', 'Not allowed', 'Your role does not open this operation.');
  return false;
};
// The customers the lookup knows by number; the name is masked as the API masks it.
const CUSTOMERS = { 'C-2093': 'Mohan R***', party_satish: 'Satish K****', party_siti: 'Siti B** R***', 'C-1001': 'Tan W*** M***' };
// The customer service does not answer for this one: the lookup is a 503 and a block still starts, without a name.
const CUSTOMER_DOWN = 'C-1003';
const replies = new Map(); // Idempotency-Key -> { request, body } of a block that was made
const fourEyes = (res) => problem(res, 422, 'FOUR_EYES_REQUIRED', 'A second person is required', 'The person who prepared this cannot approve it. Another operator must decide.');

async function api(req, res, url) {
  const u = caller(req);
  const path = url.pathname;
  const method = req.method;
  const q = url.searchParams;
  let m;

  // ---- repair
  if (path === '/api/v1/repair-cases' && method === 'GET') {
    if (!need(res, u, READ) || !needRole(res, u, 'maker', 'checker')) return;
    const st = q.get('status');
    const data = S.cases.filter((c) => !st || c.status === st).map(view);
    return json(res, 200, { data });
  }
  if ((m = /^\/api\/v1\/repair-cases\/([^/:]+)(?::([a-z-]+))?$/.exec(path))) {
    const c = S.cases.find((x) => x.caseId === m[1]);
    const verb = m[2];
    if (!verb && method === 'GET') {
      if (!need(res, u, READ) || !needRole(res, u, 'maker', 'checker')) return;
      if (!c) return problem(res, 404, 'REPAIR_CASE_NOT_FOUND', 'Not found', 'No such repair case.');
      return json(res, 200, { repairCase: view(c), hubChecks: c.hubChecks, audit: c.audit, failedReasons: FAILED_REASONS });
    }
    if (verb && method === 'POST') {
      const body = await readBody(req);
      if (!c) return problem(res, 404, 'REPAIR_CASE_NOT_FOUND', 'Not found', 'No such repair case.');
      if (verb === 'claim') {
        if (!need(res, u, MAKE)) return;
        if (c.claimedBy && c.claimedBy !== u.sub && leaseLive(c)) return problem(res, 409, 'REPAIR_CASE_HELD', 'Case is held', `Held by ${c.claimedByName} until ${c.leaseUntil}.`);
        Object.assign(c, { claimedBy: u.sub, claimedByName: u.name, leaseUntil: iso(Date.now() + 15 * MIN) });
        logAudit(c, 'CLAIMED', u, 'MAKER');
        return json(res, 200, view(c));
      }
      if (verb === 'release-lease') {
        if (!need(res, u, MAKE, CHECK)) return;
        if (c.claimedBy !== u.sub && leaseLive(c)) return problem(res, 409, 'REPAIR_CASE_HELD', 'Case is held', 'Only a lease that has run out may be released by someone else.');
        delete c.claimedBy; delete c.claimedByName; delete c.leaseUntil;
        logAudit(c, 'RELEASED_LEASE', u, roleOf(u));
        return json(res, 200, view(c));
      }
      if (verb === 'check-hub') {
        if (!need(res, u, MAKE)) return;
        const answer = HUB_ANSWER[c.caseId] ?? { hubStatus: 'ACSC', hubReference: 'HUB-7731-A' };
        const found = answer.hubStatus !== 'NOT_FOUND';
        const check = { checkId: nextId('chk'), ...answer, ...(found ? { hubStatusAt: iso(Date.now() - 9 * HOUR) } : {}), submissionSeen: found, finalStatus: true, checkedAt: iso(Date.now()), checkedBy: u.sub, source: 'OPERATOR_CHECK' };
        c.hubChecks.push(check);
        return json(res, 200, check);
      }
      if (verb === 'prepare') {
        if (!need(res, u, MAKE)) return;
        if (c.claimedBy !== u.sub || !leaseLive(c)) return problem(res, 409, 'REPAIR_STATE_CONFLICT', 'Claim the case first', 'You do not hold this case.');
        // As `payments` does: the stored hub answer must support the action, and a release or a failed resolution names a reason.
        const last = c.hubChecks[c.hubChecks.length - 1];
        if (last && SUPPORTS[body.action] && last.hubStatus !== SUPPORTS[body.action]) return problem(res, 422, 'HUB_EVIDENCE_REQUIRED', 'Hub evidence required', `The hub's stored answer is ${last.hubStatus}; it does not support this action.`);
        if (['RELEASE', 'RESOLVE_FAILED'].includes(body.action) && !FAILED_REASONS.includes(body.reasonCode)) {
          const detail = `reasonCode must be one of [${FAILED_REASONS.join(', ')}]`;
          return problem(res, 422, 'VALIDATION_FAILED', 'Validation failed', detail, [{ field: 'reasonCode', code: 'INVALID', message: detail }]);
        }
        Object.assign(c, { status: 'AWAITING_APPROVAL', preparedAction: body.action, ...(body.reasonCode ? { preparedReasonCode: body.reasonCode } : {}), preparedBy: u.sub, preparedByName: u.name, preparedAt: iso(Date.now()), preparedNote: body.note, preparedCheckId: body.hubCheckId });
        logAudit(c, 'PREPARED', u, 'MAKER', `${body.action}${body.reasonCode ? ` ${body.reasonCode}` : ''}`);
        return json(res, 200, view(c));
      }
      if (verb === 'approve') {
        if (!need(res, u, CHECK)) return;
        if (outOfDate(req, c)) return problem(res, 412, 'VERSION_CONFLICT', 'Out of date', 'The case changed after it was read.');
        if (c.status !== 'AWAITING_APPROVAL') return problem(res, 409, 'REPAIR_STATE_CONFLICT', 'Nothing to approve', 'This case is not waiting for approval.');
        if (c.preparedBy === u.sub) return fourEyes(res);
        const outcome = { RESOLVE_SETTLED: 'SETTLED', RESOLVE_FAILED: 'FAILED', RELEASE: 'RELEASED', RAISE_MONEY_CASE: 'MONEY_CASE_RAISED' }[c.preparedAction];
        Object.assign(c, { status: 'DONE', outcome, decidedBy: u.sub, decidedByName: u.name, decidedAt: iso(Date.now()) });
        logAudit(c, 'APPROVED', u, 'CHECKER', `${c.preparedAction}${body.note ? `: ${body.note}` : ''}`);
        const p = S.payments.find((x) => x.paymentId === c.paymentId);
        if (p) p.status = outcome === 'SETTLED' ? 'SETTLED' : outcome === 'FAILED' ? 'FAILED' : p.status;
        return json(res, 200, view(c));
      }
      if (verb === 'reject') {
        if (!need(res, u, CHECK)) return;
        if (!body.reason) return problem(res, 400, 'VALIDATION_FAILED', 'A reason is required', 'reason must not be empty');
        if (outOfDate(req, c)) return problem(res, 412, 'VERSION_CONFLICT', 'Out of date', 'The case changed after it was read.');
        if (c.status !== 'AWAITING_APPROVAL') return problem(res, 409, 'REPAIR_STATE_CONFLICT', 'Nothing to decide', 'This case is not waiting for approval.');
        if (c.preparedBy === u.sub) return fourEyes(res);
        Object.assign(c, { status: 'OPEN', rejectCount: c.rejectCount + 1, lastRejectReason: body.reason, lastRejectedAt: iso(Date.now()) });
        for (const k of ['preparedAction', 'preparedReasonCode', 'preparedBy', 'preparedByName', 'preparedAt', 'claimedBy', 'claimedByName', 'leaseUntil']) delete c[k];
        logAudit(c, 'REJECTED', u, 'CHECKER', body.reason);
        return json(res, 200, view(c));
      }
    }
  }

  // ---- search, trace, evidence
  if (path === '/api/v1/ops/payments' && method === 'GET') {
    if (!need(res, u, READ)) return;
    const ref = q.get('reference'); const party = q.get('partyId'); const amt = q.get('amountMinor');
    const data = S.payments.filter((p) => (!ref || [p.paymentId, p.endToEndId, p.hubReference].some((x) => x?.replace(/\s/g, '').toLowerCase().includes(ref.replace(/\s/g, '').toLowerCase()))) && (!party || p.partyId === party) && (!amt || String(p.amountMinor) === amt));
    return json(res, 200, { data });
  }
  if ((m = /^\/api\/v1\/ops\/payments\/([^/:]+)\/trace$/.exec(path)) && method === 'GET') {
    if (!need(res, u, READ)) return;
    const p = S.payments.find((x) => x.paymentId === m[1]);
    if (!p) return problem(res, 404, 'PAYMENT_NOT_FOUND', 'Not found', 'No such payment.');
    return json(res, 200, traceOf(p, u.scopes.has(MAKE) || u.scopes.has(CHECK), u.scopes.has(MAKE) || u.scopes.has(CHECK)));
  }
  if ((m = /^\/api\/v1\/ops\/payments\/([^/:]+):export-evidence$/.exec(path)) && method === 'POST') {
    if (!need(res, u, READ)) return;
    const body = await readBody(req);
    const p = S.payments.find((x) => x.paymentId === m[1]);
    if (!p) return problem(res, 404, 'PAYMENT_NOT_FOUND', 'Not found', 'No such payment.');
    if (body.unmasked && !u.scopes.has(CHECK)) return problem(res, 403, 'UNMASKED_EXPORT_FORBIDDEN', 'Forbidden', 'Only a checker may export unmasked names.');
    if (!body.reason || body.reason.length < 3) return problem(res, 400, 'VALIDATION_FAILED', 'A reason is required', 'reason must be 3 to 200 characters');
    const trace = traceOf(p, Boolean(body.unmasked), false);
    const fingerprint = createHash('sha256').update(JSON.stringify(trace)).digest('hex');
    const role = u.roles[0] ?? '';
    S.audit.push({ action: 'EXPORTED_EVIDENCE', paymentId: p.paymentId, actor: u.sub, reason: body.reason, unmasked: Boolean(body.unmasked), actorName: u.name, actorRole: u.scopes.has(MAKE) || u.scopes.has(CHECK) ? roleOf(u) : 'VIEWER', at: iso(Date.now()) });
    return json(res, 200, { fileName: `${p.paymentId}-evidence.json`, notice: 'Internal to the bank. Do not give to the customer.', paymentId: p.paymentId, exportedAt: iso(Date.now()), exportedBy: u.name, exportedByRole: role.includes('viewer') ? 'Viewer' : role.includes('checker') ? 'Checker' : 'Maker', reason: body.reason, unmasked: Boolean(body.unmasked), trace, fingerprint });
  }

  // ---- match
  if (path === '/api/v1/ops/match-days/missed' && method === 'GET') {
    if (!need(res, u, READ)) return;
    if (S.missedFails) return problem(res, 500, 'INTERNAL', 'Something went wrong', 'The days that did not run could not be read.');
    return json(res, 200, { data: S.missed });
  }
  if (path === '/api/v1/ops/match-runs' && method === 'GET') {
    if (!need(res, u, READ)) return;
    return json(res, 200, { data: S.runs });
  }
  if (path === '/api/v1/ops/match-runs' && method === 'POST') {
    if (!need(res, u, MAKE, CHECK)) return;
    const body = await readBody(req);
    S.missed = S.missed.filter((d) => d.businessDate !== body.businessDate);
    let run = S.runs.find((r) => r.businessDate === body.businessDate);
    if (!run) {
      run = { runId: nextId('mr'), businessDate: body.businessDate, revision: 1, dayStatus: 'OPEN', generatedAt: iso(Date.now()), ourCount: 10, hubCount: 10, matched: 10, mismatched: 0, hubOnly: 0, oursOnlyExceptions: 0, oursOnlyPending: 0, changedAfterClose: 0, totalsAgree: true, differenceExplained: true, settledAgrees: true, allAgree: true, hubTotals: [], ourTotals: [], totalsDifference: [], createdAt: iso(Date.now()) };
      S.runs.unshift(run);
      S.items[run.runId] = [];
    }
    return json(res, 201, run);
  }
  if ((m = /^\/api\/v1\/ops\/match-runs\/([^/]+)\/items$/.exec(path)) && method === 'GET') {
    if (!need(res, u, READ)) return;
    const all = S.items[m[1]] ?? [];
    return json(res, 200, { data: q.get('needsWorkOnly') === 'true' ? all.filter((i) => i.needsWork) : all });
  }
  if ((m = /^\/api\/v1\/ops\/match-items\/([^/:]+):(open-repair|open-money-case)$/.exec(path)) && method === 'POST') {
    if (!need(res, u, MAKE)) return;
    const item = Object.values(S.items).flat().find((i) => i.itemId === m[1]);
    if (!item) return problem(res, 404, 'MATCH_ITEM_NOT_FOUND', 'Not found', 'No such line.');
    if (m[2] === 'open-money-case') {
      item.moneyCaseId = nextId('mc');
      return json(res, 200, { item, moneyCase: { moneyCaseId: item.moneyCaseId, source: 'MATCH', sourceRef: item.itemId, owner: 'Payments Operations', financeInvolved: true, dueAt: iso(Date.now() + 48 * HOUR), securityRaised: false, raisedBy: u.sub, createdAt: iso(Date.now()) } });
    }
    let c = S.cases.find((x) => x.paymentId === item.paymentId && x.status !== 'DONE');
    if (!c) {
      c = { caseId: nextId('rc'), paymentId: item.paymentId, kind: 'MATCH_DIFFERENCE', reasonCode: 'MATCH_DIFFERENCE', reasonText: 'The hub report and our order differ.', status: 'OPEN', amount: item.amount, openedAt: iso(Date.now()), rejectCount: 0, flaggedForSupervisor: false, hubChecks: [], audit: [{ action: 'OPENED', actor: u.sub, actorName: u.name, actorRole: 'MAKER', at: iso(Date.now()) }] };
      S.cases.push(c);
    }
    item.repairCaseId = c.caseId;
    return json(res, 200, { item, repairCase: view(c) });
  }

  // ---- M2 controls
  if (path === '/api/v1/bank-limit-caps' && method === 'GET') { if (!need(res, u, 'payments:operator')) return; return json(res, 200, { data: S.caps }); }
  if (path === '/api/v1/kill-switches' && method === 'GET') { if (!need(res, u, 'payments:operator') || !needRole(res, u, 'maker', 'checker')) return; return json(res, 200, { data: S.switches, paymentTypes: ['INTERNAL_TRANSFER', 'SG_BILL', 'SG_FAMILY_ALLOWANCE', 'SG_FAST_ACCOUNT', 'SG_P2P', 'SG_SWIFT_OUT', 'SG_XB_PAYNOW'] }); }
  if (path === '/api/v1/payment-blocks' && method === 'GET') { if (!need(res, u, 'payments:operator') || !needRole(res, u, 'maker', 'checker')) return; const st = q.get('status')?.split(','); return json(res, 200, { data: S.blocks.filter((b) => (!st || st.includes(b.status)) && (!q.get('partyId') || b.partyId === q.get('partyId'))) }); }
  if ((m = /^\/api\/v1\/payment-blocks\/([^/:]+)$/.exec(path)) && method === 'GET') {
    if (!need(res, u, 'payments:operator') || !needRole(res, u, 'maker', 'checker')) return;
    const b = S.blocks.find((x) => x.blockId === m[1]);
    return b ? json(res, 200, b, { ETag: `"${b.version}"` }) : problem(res, 404, 'NOT_FOUND', 'Not found', 'No such block.');
  }
  if ((m = /^\/api\/v1\/payment-blocks\/customers\/([^/:]+)(:block)?$/.exec(path)) && method === (m[2] ? 'POST' : 'GET')) {
    if (!need(res, u, 'payments:operator') || !needRole(res, u, 'maker')) return;
    const partyId = decodeURIComponent(m[1]);
    if (!/^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(partyId)) return problem(res, 422, 'VALIDATION_FAILED', 'Validation failed', 'The request is not valid.', [{ field: 'partyId', message: 'is not a customer number' }]);
    const name = CUSTOMERS[partyId];
    const missing = 'No customer has this number. Check it again.';
    if (!m[2]) {
      if (partyId === CUSTOMER_DOWN) return problem(res, 503, 'CUSTOMER_UNAVAILABLE', 'Service unavailable', "The customer's name could not be checked.");
      return name ? json(res, 200, { partyId, nameMasked: name }) : problem(res, 404, 'CUSTOMER_NOT_FOUND', 'Not found', missing);
    }
    const key = req.headers['idempotency-key'];
    if (!key) return problem(res, 400, 'VALIDATION_FAILED', 'Bad request', 'Idempotency-Key is required.');
    const body = await readBody(req);
    if (!body.reason?.trim() || body.reason.length > 200) return problem(res, 422, 'VALIDATION_FAILED', 'Validation failed', 'The request is not valid.', [{ field: 'reason', message: 'reason is required' }]);
    if (Object.keys(body).some((k) => !['paymentType', 'reason', 'lapseAfterSeconds'].includes(k))) return problem(res, 422, 'VALIDATION_FAILED', 'Validation failed', 'The request is not valid.', [{ field: 'body', message: 'has a field this request does not take' }]);
    const request = JSON.stringify([partyId, body.paymentType, body.reason, body.lapseAfterSeconds]);
    const before = replies.get(key);
    if (before) {
      if (before.request !== request) return problem(res, 422, 'IDEMPOTENCY_KEY_REUSE_MISMATCH', 'Key used before', 'This key was used for another request.');
      return json(res, 200, before.body, { ETag: '"1"', 'Idempotency-Replayed': 'true' });
    }
    if (body.lapseAfterSeconds !== undefined && !(body.lapseAfterSeconds >= 1 && body.lapseAfterSeconds <= 86_400)) return problem(res, 422, 'VALIDATION_FAILED', 'Validation failed', 'The request is not valid.', [{ field: 'lapseAfterSeconds', message: 'must be between 1 and 86400' }]);
    if (!name && partyId !== CUSTOMER_DOWN) return problem(res, 422, 'CUSTOMER_NOT_FOUND', 'Unknown customer', missing);
    const inForce = (b) => b.partyId === partyId && ['PENDING_APPROVAL', 'APPROVED'].includes(b.status) && (!b.orderPaymentType || b.orderPaymentType === body.paymentType);
    if (S.blocks.some(inForce)) return problem(res, 409, 'BLOCK_ALREADY_IN_FORCE', 'Conflict', 'This customer is already blocked for this.');
    const b = { blockId: nextId('pb'), partyId, ...(name ? { partyNameMasked: name } : {}), ...(body.paymentType ? { orderPaymentType: body.paymentType } : {}), status: 'PENDING_APPROVAL', reason: body.reason.trim(), createdBy: u.sub, createdByName: u.name, createdAt: iso(Date.now()), expiresAt: iso(Date.now() + (body.lapseAfterSeconds ?? 86_400) * 1000), version: 1 };
    S.blocks.push(b);
    replies.set(key, { request, body: { ...b } });
    return json(res, 201, b, { ETag: '"1"' });
  }
  if (path === '/api/v1/payment-recalls/queue' && method === 'GET') {
    if (!need(res, u, 'svc:payments.recall-approve') || !needRole(res, u, 'maker', 'checker')) return;
    return json(res, 200, { data: S.recalls.filter((r) => r.status === q.get('status')) });
  }
  if ((m = /^\/api\/v1\/payment-recalls\/([^/:]+)(\/case|:approve|:reject)$/.exec(path)) && method === (m[2] === '/case' ? 'GET' : 'POST')) {
    if (!need(res, u, 'svc:payments.recall-approve') || !needRole(res, u, 'maker', 'checker')) return;
    const r = S.recalls.find((x) => x.recallId === m[1]);
    if (!r) return problem(res, 404, 'RECALL_NOT_FOUND', 'Not found', 'No such request.');
    if (m[2] === '/case') return json(res, 200, r);
    const body = await readBody(req);
    // The linked-customer claim (D-152): a token without it is refused, and a person is never the customer of the request they answer.
    if (!u.linked) return problem(res, 403, 'FOUR_EYES_IDENTITY_UNKNOWN', 'Identity unknown', 'The token carries no linked-customer claim.');
    if (u.linked.includes(r.partyId)) return fourEyes(res);
    if (r.status !== 'REQUESTED') return problem(res, 409, 'RECALL_STATE_CONFLICT', 'Already decided', 'This request was already decided.');
    if (m[2] === ':reject' && !body.reason?.trim()) return problem(res, 422, 'VALIDATION_FAILED', 'Validation failed', 'The request is not valid.', [{ field: 'reason', message: 'reason is required' }]);
    Object.assign(r, { status: m[2] === ':approve' ? 'SENT' : 'REJECTED', checkerId: u.sub, decidedAt: iso(Date.now()), ...(m[2] === ':approve' ? { sentAt: iso(Date.now()) } : {}), ...(body.reason ? { decisionReason: body.reason } : {}) });
    return json(res, 200, r);
  }
  for (const [base, list, idKey, scope] of [['bank-limit-changes', 'limitChanges', 'changeId', 'payments:operator'], ['kill-switch-changes', 'switchChanges', 'changeId', 'payments:operator']]) {
    if (path === `/api/v1/${base}` && method === 'GET') {
      if (!need(res, u, scope)) return;
      const st = q.get('status');
      return json(res, 200, { data: S[list].filter((c) => !st || c.status === st) });
    }
    if (path === `/api/v1/${base}` && method === 'POST') {
      if (!need(res, u, scope)) return;
      const body = await readBody(req);
      const c = { ...body, [idKey]: nextId(base === 'bank-limit-changes' ? 'lc' : 'ks'), status: 'PENDING_APPROVAL', proposedBy: u.sub, proposedAt: iso(Date.now()), version: 1, ...(base === 'bank-limit-changes' ? { channel: body.channel ?? 'ALL' } : body.killSwitch ? {} : { liftsChangeIds: stopsOf(body.paymentType).map((x) => x.changeId) }) };
      S[list].push(c);
      return json(res, 201, c, { ETag: '"1"' });
    }
    if ((m = new RegExp(`^/api/v1/${base}/([^/:]+)$`).exec(path)) && method === 'GET') {
      if (!need(res, u, scope)) return;
      const c = S[list].find((x) => x[idKey] === m[1]);
      return c ? json(res, 200, c, { ETag: `"${c.version}"` }) : problem(res, 404, 'NOT_FOUND', 'Not found', 'No such request.');
    }
    if ((m = new RegExp(`^/api/v1/${base}/([^/:]+):(approve|reject)$`).exec(path)) && method === 'POST') {
      if (!need(res, u, scope) || !needRole(res, u, 'checker')) return;
      const c = S[list].find((x) => x[idKey] === m[1]);
      if (!c) return problem(res, 404, 'NOT_FOUND', 'Not found', 'No such request.');
      const im = req.headers['if-match'];
      if (!im) return problem(res, 428, 'PRECONDITION_REQUIRED', 'Precondition required', 'If-Match is required.');
      if (im !== `"${c.version}"`) return problem(res, 412, 'VERSION_CONFLICT', 'Out of date', 'Someone changed this request. Reload it.');
      const body = await readBody(req);
      if (c.proposedBy === u.sub) return fourEyes(res);
      if (c.status !== 'PENDING_APPROVAL') return problem(res, 409, 'STATE_CONFLICT', 'Already decided', 'This request was already decided.');
      if (m[2] === 'approve' && c.liftsChangeIds && String([...c.liftsChangeIds].sort()) !== String(stopsOf(c.paymentType).map((x) => x.changeId).sort())) {
        return problem(res, 409, 'KILL_SWITCH_CHANGED', 'Conflict', 'The stops in force are not the ones this request was made to lift.');
      }
      c.status = m[2] === 'approve' ? 'APPROVED' : 'REJECTED';
      Object.assign(c, { decidedBy: u.sub, decidedAt: iso(Date.now()), version: c.version + 1, ...(body.reason ? { decisionReason: body.reason } : {}) });
      if (m[2] === 'approve' && base === 'bank-limit-changes') {
        S.caps = S.caps.filter((x) => !(x.limitType === c.limitType && x.channel === c.channel));
        S.caps.push({ limitType: c.limitType, channel: c.channel, dailyLimit: c.dailyLimit, perPaymentLimit: c.perPaymentLimit, changeId: c.changeId, approvedBy: u.sub, approvedAt: c.decidedAt });
      }
      if (m[2] === 'approve' && base === 'kill-switch-changes') {
        const stops = c.killSwitch ? [{ changeId: c.changeId, reason: c.reason, proposedBy: c.proposedBy, approvedBy: u.sub, approvedAt: c.decidedAt }, ...stopsOf(c.paymentType)] : [];
        S.switches = S.switches.filter((x) => x.paymentType !== c.paymentType);
        S.switches.push({ paymentType: c.paymentType, killSwitch: c.killSwitch, reason: c.reason, changeId: c.changeId, approvedBy: u.sub, approvedAt: c.decidedAt, stops });
      }
      return json(res, 200, c, { ETag: `"${c.version}"` });
    }
  }
  if ((m = /^\/api\/v1\/payment-blocks\/([^/:]+):(approve|lift)$/.exec(path)) && method === 'POST') {
    if (!need(res, u, 'payments:operator') || !needRole(res, u, 'checker')) return;
    const b = S.blocks.find((x) => x.blockId === m[1]);
    if (!b) return problem(res, 404, 'NOT_FOUND', 'Not found', 'No such block.');
    const im = req.headers['if-match'];
    if (!im) return problem(res, 428, 'PRECONDITION_REQUIRED', 'Precondition required', 'If-Match is required.');
    if (im !== `"${b.version}"`) return problem(res, 412, 'VERSION_CONFLICT', 'Out of date', 'Reload the block.');
    const body = await readBody(req);
    if (u.linked?.includes(b.partyId)) return fourEyes(res); // nobody decides on their own account
    if (m[2] === 'approve' && b.createdBy === u.sub) return fourEyes(res);
    if (m[2] === 'lift' && b.status === 'APPROVED' && b.createdBy === u.sub) return fourEyes(res); // the asker may lift only a waiting one
    if (m[2] === 'lift' && !body.reason?.trim()) return problem(res, 422, 'VALIDATION_FAILED', 'Validation failed', 'The request is not valid.', [{ field: 'reason', message: 'reason is required' }]);
    Object.assign(b, m[2] === 'approve' ? { status: 'APPROVED', approvedBy: u.sub, approvedByName: u.name, approvedAt: iso(Date.now()) } : { status: 'LIFTED', liftedBy: u.sub, liftedByName: u.name, liftedAt: iso(Date.now()), liftedReason: body.reason }, { version: b.version + 1 });
    return json(res, 200, b, { ETag: `"${b.version}"` });
  }
  return problem(res, 404, 'NOT_FOUND', 'Not found', `${method} ${path} is not part of the stand-in.`);
}

/** A repair decision names the version that was read; without the header the present case is decided, as `payments` does. */
function outOfDate(req, c) {
  const im = req.headers['if-match'];
  return im !== undefined && im !== `"${c.version ?? 0}"`;
}

function stopsOf(type) {
  return S.switches.find((x) => x.paymentType === type)?.stops ?? [];
}

/** `notes`: the reader gets the text a colleague wrote; otherwise "note recorded" stands in its place, as `payments` does (D-158). */
function traceOf(p, notes, assessment) {
  const detailOf = (a) => {
    if (notes || !a.detail) return a.detail;
    if (a.action === 'REJECTED') return 'note recorded';
    return a.action === 'APPROVED' ? a.detail.replace(/: .*$/s, ': note recorded') : a.detail;
  };
  const t0 = Date.parse(p.createdAt);
  const rule = (n, stage, ruleSet, ver, summary, published) => ({ at: iso(t0 + n * 1000), kind: 'RULE', title: `${stage}: passed`, detail: { stage, ruleSet, ruleSetVersion: ver, outcome: 'PASSED', summary, publishedAt: published } });
  // The result of the screening step is on the screen of a maker and a checker only, as in `payments`.
  const screening = rule(2, 'SCREENING', 'payment-risk', 9, 'Risk is low', '2026-11-28T02:00:00Z');
  if (!assessment) {
    screening.title = 'SCREENING';
    delete screening.detail.outcome;
    delete screening.detail.summary;
  }
  const steps = [
    { at: iso(t0), kind: 'PROCESS', title: 'Order created', detail: { paymentType: p.paymentType, debtorName: p.debtorName, creditorName: p.creditorName } },
    rule(1, 'Eligibility check', 'payment-eligibility', 7, 'Payment eligibility', '2026-11-20T02:00:00Z'),
    rule(2, 'Limits check', 'pay-anyone-limits', 14, 'Within the daily limit', '2026-12-02T02:00:00Z'),
    screening,
    { at: iso(t0 + 4000), kind: 'HUB', title: 'Handed to the hub', detail: { submissionState: 'ACCEPTED', endToEndId: p.endToEndId } },
    { at: iso(t0 + 34000), kind: 'PROCESS', title: 'No answer in 30 seconds', detail: { status: 'UNKNOWN', previousStatus: 'SENT' } },
  ];
  const c = S.cases.find((x) => x.paymentId === p.paymentId);
  for (const a of c?.audit ?? []) steps.push({ at: a.at, kind: 'AUDIT', title: a.action.charAt(0) + a.action.slice(1).toLowerCase().replace(/_/g, ' '), actor: a.actorName, detail: { trail: 'repair', role: a.actorRole, ...(a.detail ? { detail: detailOf(a) } : {}) } });
  for (const a of S.audit.filter((x) => x.action === 'EXPORTED_EVIDENCE' && x.paymentId === p.paymentId)) steps.push({ at: a.at, kind: 'AUDIT', title: 'Exported evidence', actor: a.actorName, detail: { trail: 'ops', role: a.actorRole, detail: notes ? a.reason : 'note recorded' } });
  steps.sort((a, b) => a.at.localeCompare(b.at));
  return { paymentId: p.paymentId, status: p.status, currency: p.currency, amountMinor: p.amountMinor, hubReference: p.hubReference, steps };
}

createServer(async (req, res) => {
  const url = new URL(req.url, `http://127.0.0.1:${PORT}`);
  try {
    if (url.pathname === '/__missed-day') { S.missed.push({ businessDate: url.searchParams.get('date'), dueAt: '2026-12-28T06:00:00+08:00', attempts: 9, reason: 'HUB_REPORT_INCOMPLETE', gaveUpAt: '2026-12-28T08:00:00+08:00' }); res.writeHead(204); return res.end(); }
    if (url.pathname === '/__missed-fail') { S.missedFails = true; res.writeHead(204); return res.end(); }
    if (url.pathname === '/__reset') { seed(); sessions.clear(); replies.clear(); res.writeHead(204); return res.end(); }
    // Test hooks: another person answers a request or a block before the one under test does.
    if (url.pathname === '/__answer-recall') { const r = S.recalls.find((x) => x.recallId === url.searchParams.get('id')); Object.assign(r, { status: 'REJECTED', checkerId: 'usr_x', decidedAt: iso(Date.now()), decisionReason: url.searchParams.get('reason') ?? '' }); res.writeHead(204); return res.end(); }
    if (url.pathname === '/__set-block') { const b = S.blocks.find((x) => x.blockId === url.searchParams.get('id')); Object.assign(b, { status: url.searchParams.get('status'), version: b.version + 1, liftedByName: 'Daniel Koh' }); res.writeHead(204); return res.end(); }
    // A block from before the update has no customer number and stops every customer; the checker asked for it and it still waits.
    if (url.pathname === '/__add-old-block') { S.blocks.push({ blockId: 'pb_old', status: 'PENDING_APPROVAL', reason: 'Fraud ring at one merchant.', createdBy: 'usr_daniel.koh', createdByName: 'Daniel Koh', createdAt: iso(Date.now() - HOUR), expiresAt: iso(Date.now() + 20 * HOUR), version: 1 }); res.writeHead(204); return res.end(); }
    if (url.pathname === '/config.json') return json(res, 200, { tenantName: 'Harbour Bank' });
    // ---- Keycloak stand-in: account chooser, then code and token with PKCE
    if (url.pathname === `${RE}/auth`) {
      const cookie = /kc_user=(\w+)/.exec(req.headers.cookie ?? '')?.[1];
      const go = (user) => {
        const code = randomBytes(8).toString('hex');
        sessions.set(code, { user, challenge: url.searchParams.get('code_challenge') });
        res.writeHead(302, { Location: `${url.searchParams.get('redirect_uri')}?code=${code}&state=${url.searchParams.get('state')}`, 'Set-Cookie': `kc_user=${user}; Path=/` });
        res.end();
      };
      const pick = url.searchParams.get('user');
      if (pick && USERS[pick]) return go(pick);
      // `prompt=login` always asks again, whoever Keycloak still knows.
      if (cookie && USERS[cookie] && url.searchParams.get('prompt') !== 'login') return go(cookie);
      res.writeHead(200, { 'Content-Type': 'text/html' });
      const links = Object.entries(USERS).map(([k, u]) => `<li><a data-user="${k}" href="?${new URLSearchParams({ ...Object.fromEntries(url.searchParams), user: k })}">${u.name}</a> <small>${u.blurb}</small></li>`).join('');
      return res.end(`<!doctype html><title>Keycloak</title><h1>Sign in to horus-bank</h1><ul>${links}</ul>`);
    }
    if (url.pathname === `${RE}/token` && req.method === 'POST') {
      let d = '';
      for await (const c of req) d += c;
      const f = new URLSearchParams(d);
      const s = sessions.get(f.get('code'));
      sessions.delete(f.get('code'));
      const verifier = f.get('code_verifier') ?? '';
      if (!s || createHash('sha256').update(verifier).digest('base64url') !== s.challenge) return json(res, 400, { error: 'invalid_grant' });
      return json(res, 200, { access_token: tokenFor(USERS[s.user]), id_token: `idtoken-${s.user}`, token_type: 'Bearer', expires_in: 3600 });
    }
    if (url.pathname === `${RE}/logout`) {
      res.writeHead(302, { Location: url.searchParams.get('post_logout_redirect_uri') ?? '/', 'Set-Cookie': 'kc_user=; Path=/; Max-Age=0' });
      return res.end();
    }
    if (url.pathname.startsWith('/api/v1/')) return await api(req, res, url);
    res.writeHead(404);
    res.end();
  } catch (e) {
    json(res, 500, { title: 'Stand-in error', status: 500, detail: String(e) });
  }
}).listen(PORT, '127.0.0.1');
