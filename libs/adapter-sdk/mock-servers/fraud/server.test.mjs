import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { createFraud } from './server.mjs';

async function withServer(fn) {
  const server = createFraud();
  await new Promise((r) => server.listen(0, r));
  try {
    await fn(`http://localhost:${server.address().port}`);
  } finally {
    server.close();
  }
}

const post = (base, path, key, body) => fetch(`${base}${path}`, {
  method: 'POST',
  headers: { 'content-type': 'application/json', ...(key ? { 'idempotency-key': key } : {}) },
  body: JSON.stringify(body ?? {}),
});
const control = (base, path, body) => post(base, path, null, body);

const risk = (value, overrides = {}) => ({
  partyId: 'C-1001',
  payee: { scheme: 'ACCOUNT', value },
  countryCode: 'SG',
  amount: { currency: 'SGD', amountMinor: 20000 },
  ...overrides,
});

// Contract validation: the shapes in libs/adapter-sdk/api/fraud-adapter.yaml.
const contract = readFileSync(fileURLToPath(new URL('../../api/fraud-adapter.yaml', import.meta.url)), 'utf8');
const schemaBlock = (name) => {
  const m = contract.match(new RegExp(`\\n    ${name}:\\n((?:      .*\\n|\\n)+)`));
  assert.ok(m, `schema ${name} is in the contract`);
  return m[1];
};
const contractProps = (name) => [...schemaBlock(name).matchAll(/^ {8}(\w+):$/gm)].map((x) => x[1]);
const contractEnum = (name) => [...schemaBlock(name).split('x-extensible-enum:')[1].matchAll(/^ {6}- (\w+)$/gm)].map((x) => x[1]);

test('contract: paths and operations are declared under /fraud/v1', () => {
  for (const p of ['/fraud/v1/ping:', '/fraud/v1/mule-checks:', '/fraud/v1/payee-risk-assessments:']) {
    assert.ok(contract.includes(`  ${p}`), p);
  }
  for (const op of ['pingFraudAdapter', 'checkMuleList', 'assessPayeeRisk']) assert.ok(contract.includes(`operationId: ${op}`), op);
});

test('contract: result schemas carry no threshold, band or rule detail', () => {
  assert.deepEqual(contractProps('PayeeRiskResult').sort(), ['assessmentRef', 'checkedAt', 'muleListed', 'score', 'signals']);
  assert.deepEqual(contractProps('MuleCheckResult').sort(), ['checkRef', 'checkedAt', 'listSource', 'listed']);
  for (const n of ['RiskSignal', 'PayeeScheme']) {
    assert.match(schemaBlock(n), /type: string\n/, n);
    assert.ok(!/^ {6}enum:/m.test(schemaBlock(n)), `${n} is an open string, not a closed enum`);
    assert.ok(schemaBlock(n).includes('pattern: ^[A-Z][A-Z0-9_]*$'), n);
  }
  assert.deepEqual(contractEnum('PayeeScheme'), ['ACCOUNT', 'MOBILE', 'NRIC', 'UEN', 'BILLER', 'OVERSEAS']);
  assert.deepEqual(contractEnum('RiskSignal'), ['MULE_LISTED', 'REPORTED_BY_OTHER_BANKS', 'RECENTLY_OPENED_ACCOUNT', 'UNUSUAL_AMOUNT_FOR_PAYEE']);
});

test('ping and health answer like a leaf service', async () => {
  await withServer(async (base) => {
    assert.deepEqual(await (await fetch(`${base}/health`)).json(), { status: 'UP' });
    assert.deepEqual(await (await fetch(`${base}/fraud/v1/ping`)).json(), { service: 'fraud-mock', downstream: [] });
  });
});

test('mule check: seeded entries are listed, others are not, and the answer matches the contract', async () => {
  await withServer(async (base) => {
    const hit = await post(base, '/fraud/v1/mule-checks', 'm1', { payee: { scheme: 'ACCOUNT', value: '8888000001' } });
    assert.equal(hit.status, 200);
    assert.equal(hit.headers.get('cache-control'), 'no-store');
    const body = await hit.json();
    assert.deepEqual(Object.keys(body).sort(), contractProps('MuleCheckResult').sort());
    assert.equal(body.listed, true);
    assert.equal(body.listSource, 'SEEDED_MULE_LIST');

    const miss = await (await post(base, '/fraud/v1/mule-checks', 'm2', { payee: { scheme: 'ACCOUNT', value: '1234567890' } })).json();
    assert.equal(miss.listed, false);
    assert.equal(miss.listSource, null);

    const mobile = await (await post(base, '/fraud/v1/mule-checks', 'm3', { payee: { scheme: 'MOBILE', value: '+6591110001' } })).json();
    assert.equal(mobile.listed, true);
  });
});

test('risk scoring scenarios: clean, new account, reported, mule listed, large to unknown payee', async () => {
  await withServer(async (base) => {
    const run = async (k, value, overrides) => {
      const r = await post(base, '/fraud/v1/payee-risk-assessments', k, risk(value, overrides));
      assert.equal(r.status, 200);
      const b = await r.json();
      assert.deepEqual(Object.keys(b).sort(), contractProps('PayeeRiskResult').sort());
      for (const s of b.signals) assert.match(s, /^[A-Z][A-Z0-9_]*$/, s);
      assert.ok(Number.isInteger(b.score) && b.score >= 0 && b.score <= 100);
      return b;
    };
    const clean = await run('r1', '1234567890');
    assert.equal(clean.score, 5);
    assert.deepEqual(clean.signals, []);
    assert.equal(clean.muleListed, false);

    const fresh = await run('r2', '6666000001');
    assert.equal(fresh.score, 35);
    assert.deepEqual(fresh.signals, ['RECENTLY_OPENED_ACCOUNT']);

    const reported = await run('r3', '7777000001');
    assert.equal(reported.score, 60);
    assert.deepEqual(reported.signals, ['REPORTED_BY_OTHER_BANKS']);

    const mule = await run('r4', '8888000002');
    assert.equal(mule.score, 95);
    assert.equal(mule.muleListed, true);
    assert.deepEqual(mule.signals, ['MULE_LISTED']);

    const big = await run('r5', '5555000009', { amount: { currency: 'SGD', amountMinor: 2_000_000 } });
    assert.equal(big.score, 35);
    assert.deepEqual(big.signals, ['UNUSUAL_AMOUNT_FOR_PAYEE']);
    const small = await run('r6', '5555000009');
    assert.equal(small.score, 5);

    // A signal code the contract does not list is still a valid answer; the score still stands.
    const newer = await run('r7', '3333000001');
    assert.equal(newer.score, 45);
    assert.deepEqual(newer.signals, ['NEW_DEVICE_LINKED']);
    assert.ok(!contractEnum('RiskSignal').includes('NEW_DEVICE_LINKED'));

    // A scheme the contract does not list (IBAN) is accepted too.
    const iban = await post(base, '/fraud/v1/payee-risk-assessments', 'r8', risk('x', { payee: { scheme: 'IBAN', value: 'GB82WEST12345698765432' } }));
    assert.equal(iban.status, 200);
  });
});

test('every payee kind the payment process sends is scored: mobile, NRIC, UEN, biller, overseas (#717)', async () => {
  await withServer(async (base) => {
    for (const [i, scheme, value] of [[1, 'MOBILE', '+6591234567'], [2, 'NRIC', 'S1234567D'], [3, 'UEN', '201912345K'], [4, 'BILLER', 'SP-SERVICES'], [5, 'OVERSEAS', 'Maria Santos']]) {
      assert.ok(contractEnum('PayeeScheme').includes(scheme), `${scheme} is listed in the contract`);
      const r = await post(base, '/fraud/v1/payee-risk-assessments', `k${i}`, risk('x', { payee: { scheme, value } }));
      assert.equal(r.status, 200, scheme);
      assert.equal((await r.json()).score, 5, scheme);
    }
    // A listed mobile number is scored as the mule it is, as an account would be.
    const mule = await post(base, '/fraud/v1/payee-risk-assessments', 'k6', risk('x', { payee: { scheme: 'MOBILE', value: '+6591110001' } }));
    assert.equal((await mule.json()).muleListed, true);
  });
});

test('no leaks: a response never carries thresholds, bands or rule detail', async () => {
  await withServer(async (base) => {
    const r = await post(base, '/fraud/v1/payee-risk-assessments', 'leak', risk('8888000001'));
    const text = JSON.stringify(await r.json()).toLowerCase();
    for (const word of ['threshold', 'warn', 'hold', 'band', 'rule', 'weight', 'cutoff']) assert.ok(!text.includes(word), word);
  });
});

test('idempotency: replay returns the original, a different body on the same key is 422', async () => {
  await withServer(async (base) => {
    const first = await (await post(base, '/fraud/v1/payee-risk-assessments', 'k1', risk('1234567890'))).json();
    const replay = await (await post(base, '/fraud/v1/payee-risk-assessments', 'k1', risk('1234567890'))).json();
    assert.deepEqual(replay, first);
    const clash = await post(base, '/fraud/v1/payee-risk-assessments', 'k1', risk('8888000001'));
    assert.equal(clash.status, 422);
    assert.equal((await clash.json()).code, 'IDEMPOTENCY_KEY_REUSE_MISMATCH');

    const m = await post(base, '/fraud/v1/mule-checks', 'k2', { payee: { scheme: 'ACCOUNT', value: '1' } });
    const mReplay = await post(base, '/fraud/v1/mule-checks', 'k2', { payee: { scheme: 'ACCOUNT', value: '1' } });
    assert.deepEqual(await mReplay.json(), await m.json());
    assert.equal((await post(base, '/fraud/v1/mule-checks', 'k2', { payee: { scheme: 'ACCOUNT', value: '2' } })).status, 422);
  });
});

test('bad requests answer 400 with a problem body', async () => {
  await withServer(async (base) => {
    const noKey = await post(base, '/fraud/v1/mule-checks', null, { payee: { scheme: 'ACCOUNT', value: '1' } });
    assert.equal(noKey.status, 400);
    assert.equal(noKey.headers.get('content-type'), 'application/problem+json');
    assert.equal((await noKey.json()).code, 'FRAUD_BAD_REQUEST');
    assert.equal((await post(base, '/fraud/v1/mule-checks', 'b1', { payee: { scheme: 'card 1', value: '1' } })).status, 400);
    assert.equal((await post(base, '/fraud/v1/payee-risk-assessments', 'b2', { partyId: 'C-1' })).status, 400);
    assert.equal((await post(base, '/fraud/v1/payee-risk-assessments', 'b3', risk('1', { amount: { currency: 'sgd', amountMinor: 1 } }))).status, 400);
  });
});

test('control: added mule entry is listed, down mode answers 503, reset restores the seed', async () => {
  await withServer(async (base) => {
    await control(base, '/control/mule-list', { scheme: 'ACCOUNT', value: '4444000001' });
    const listed = await (await post(base, '/fraud/v1/mule-checks', 'c1', { payee: { scheme: 'ACCOUNT', value: '4444000001' } })).json();
    assert.equal(listed.listed, true);

    await control(base, '/control/mode', { mode: 'down' });
    const down = await post(base, '/fraud/v1/mule-checks', 'c2', { payee: { scheme: 'ACCOUNT', value: '1' } });
    assert.equal(down.status, 503);
    assert.equal((await down.json()).code, 'FRAUD_UNAVAILABLE');

    await control(base, '/control/reset');
    const after = await (await post(base, '/fraud/v1/mule-checks', 'c1', { payee: { scheme: 'ACCOUNT', value: '4444000001' } })).json();
    assert.equal(after.listed, false);
    assert.equal(after.checkRef, 'MUL-000001');
  });
});
