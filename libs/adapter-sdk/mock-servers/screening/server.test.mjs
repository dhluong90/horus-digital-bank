import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createScreening } from './server.mjs';

async function withServer(fn) {
  const server = createScreening();
  await new Promise((r) => server.listen(0, r));
  try {
    await fn(`http://localhost:${server.address().port}`);
  } finally {
    server.close();
  }
}

const post = (base, path, key, body) => fetch(`${base}${path}`, {
  method: 'POST',
  headers: {
    'content-type': 'application/json',
    ...(key ? { 'idempotency-key': key } : {}),
  },
  body: JSON.stringify(body ?? {}),
});

const basePayload = (counterpartyName, overrides = {}) => ({
  partyId: 'C-1001',
  direction: 'OUTBOUND',
  counterpartyName,
  countryCode: 'SG',
  remittance: 'Invoice 1042',
  amount: { currency: 'SGD', amountMinor: 20000 },
  ...overrides,
});

test('ping and health answer like a leaf service', async () => {
  await withServer(async (base) => {
    const health = await fetch(`${base}/health`);
    assert.equal(health.status, 200);
    assert.deepEqual(await health.json(), { status: 'UP' });

    const ping = await fetch(`${base}/screening/v1/ping`);
    assert.equal(ping.status, 200);
    assert.deepEqual(await ping.json(), { service: 'screening-mock', downstream: [] });
  });
});

test('returns deterministic CLEAR, POSSIBLE_HIT, TRUE_HIT and 503 answers by counterpartyName', async () => {
  await withServer(async (base) => {
    const clearRes = await post(base, '/screening/v1/screen', 'scr-clear', basePayload('Alice Tan'));
    assert.equal(clearRes.status, 200);
    const clearBody = await clearRes.json();
    assert.ok(clearBody.screeningRef.startsWith('SCR-'));
    assert.equal(clearBody.status, 'CLEAR');
    assert.equal(clearBody.matchedList, null);
    assert.equal(clearBody.score, 0);
    assert.ok(clearBody.checkedAt);

    const possibleRes = await post(base, '/screening/v1/screen', 'scr-possible', basePayload('fuzzy match test'));
    assert.equal(possibleRes.status, 200);
    const possibleBody = await possibleRes.json();
    assert.equal(possibleBody.status, 'POSSIBLE_HIT');
    assert.equal(possibleBody.matchedList, 'MAS_WATCHLIST');
    assert.equal(possibleBody.score, 75);

    const possibleRes2 = await post(base, '/screening/v1/screen', 'scr-possible-2', basePayload('Possible Hit Co'));
    assert.equal(possibleRes2.status, 200);
    assert.equal((await possibleRes2.json()).status, 'POSSIBLE_HIT');

    const hitRes = await post(base, '/screening/v1/screen', 'scr-hit', basePayload('sanctions target', { direction: 'INBOUND' }));
    assert.equal(hitRes.status, 200);
    const hitBody = await hitRes.json();
    assert.equal(hitBody.status, 'TRUE_HIT');
    assert.equal(hitBody.matchedList, 'OFAC_SDN');
    assert.equal(hitBody.score, 100);

    const hitRes2 = await post(base, '/screening/v1/screen', 'scr-hit-2', basePayload('TRUE_HIT Entity'));
    assert.equal(hitRes2.status, 200);
    assert.equal((await hitRes2.json()).status, 'TRUE_HIT');

    const downRes = await post(base, '/screening/v1/screen', 'scr-down', basePayload('screening down test'));
    assert.equal(downRes.status, 503);
    assert.equal(downRes.headers.get('content-type'), 'application/problem+json');
    assert.equal((await downRes.json()).code, 'SCREENING_UNAVAILABLE');

    const unavailableRes = await post(base, '/screening/v1/screen', 'scr-unavail', basePayload('UNAVAILABLE Provider'));
    assert.equal(unavailableRes.status, 503);
    assert.equal((await unavailableRes.json()).code, 'SCREENING_UNAVAILABLE');
  });
});

test('replaying the same idempotency key returns the stored result and rejects mismatches', async () => {
  await withServer(async (base) => {
    const payload = basePayload('Alice Tan');
    const first = await post(base, '/screening/v1/screen', 'k-same', payload);
    const second = await post(base, '/screening/v1/screen', 'k-same', payload);
    assert.equal(first.status, 200);
    assert.equal(second.status, 200);
    assert.deepEqual(await first.json(), await second.json());

    const mismatch = await post(base, '/screening/v1/screen', 'k-same', basePayload('Bob Lim'));
    assert.equal(mismatch.status, 422);
    assert.equal((await mismatch.json()).code, 'IDEMPOTENCY_KEY_REUSE_MISMATCH');
  });
});

test('validates required fields and Idempotency-Key', async () => {
  await withServer(async (base) => {
    const missingKey = await post(base, '/screening/v1/screen', null, basePayload('Alice Tan'));
    assert.equal(missingKey.status, 400);
    assert.equal((await missingKey.json()).code, 'SCREENING_BAD_REQUEST');

    const badBody = await post(base, '/screening/v1/screen', 'k-bad', { partyId: 'C-1001' });
    assert.equal(badBody.status, 400);
    assert.equal((await badBody.json()).code, 'SCREENING_BAD_REQUEST');
  });
});

test('down mode answers 503 and control reset clears state', async () => {
  await withServer(async (base) => {
    const first = await post(base, '/screening/v1/screen', 'k-a', basePayload('Alice Tan'));
    assert.equal(first.status, 200);
    const firstRef = (await first.json()).screeningRef;

    await fetch(`${base}/control/mode`, {
      method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ mode: 'down' }),
    });
    const downRes = await post(base, '/screening/v1/screen', 'k-b', basePayload('Alice Tan'));
    assert.equal(downRes.status, 503);
    assert.equal((await downRes.json()).code, 'SCREENING_UNAVAILABLE');

    await fetch(`${base}/control/reset`, { method: 'POST' });
    const afterReset = await post(base, '/screening/v1/screen', 'k-a', basePayload('Bob Lim'));
    assert.equal(afterReset.status, 200);
    assert.equal((await afterReset.json()).screeningRef, firstRef);
  });
});
