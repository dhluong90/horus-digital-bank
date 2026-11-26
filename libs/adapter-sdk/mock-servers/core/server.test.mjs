import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createCore } from './server.mjs';

async function withServer(fn) {
  const server = createCore();
  await new Promise((r) => server.listen(0, r));
  try {
    await fn(`http://localhost:${server.address().port}`);
  } finally {
    server.close();
  }
}

const post = (base, path, key, body) => fetch(`${base}${path}`, {
  method: 'POST', headers: { 'content-type': 'application/json', 'idempotency-key': key }, body: JSON.stringify(body ?? {}),
});
const sgd = (amountMinor) => ({ currency: 'SGD', amountMinor });

test('ping answers like a leaf service', async () => {
  await withServer(async (base) => {
    assert.deepEqual(await (await fetch(`${base}/core/v1/ping`)).json(), { service: 'core-mock', downstream: [] });
  });
});

test('seeded account has the demo balance as Money', async () => {
  await withServer(async (base) => {
    const body = await (await fetch(`${base}/core/v1/accounts/100-200001-1`)).json();
    assert.deepEqual(body.balance, sgd(500000));
    assert.deepEqual(body.availableBalance, sgd(500000));
  });
});

test('unknown account is 404', async () => {
  await withServer(async (base) => {
    assert.equal((await fetch(`${base}/core/v1/accounts/nope`)).status, 404);
  });
});

test('a hold lowers the available balance and a posting consumes it', async () => {
  await withServer(async (base) => {
    const hold = await (await post(base, '/core/v1/holds', 'h1', { accountId: '100-200001-1', amount: sgd(20000) })).json();
    let account = await (await fetch(`${base}/core/v1/accounts/100-200001-1`)).json();
    assert.deepEqual(account.balance, sgd(500000));
    assert.deepEqual(account.availableBalance, sgd(480000));
    const posting = await post(base, '/core/v1/postings', 'p1', {
      debitAccountId: '100-200001-1', creditAccountId: '100-200002-9', amount: sgd(20000), holdId: hold.holdId });
    assert.equal(posting.status, 201);
    account = await (await fetch(`${base}/core/v1/accounts/100-200001-1`)).json();
    assert.deepEqual(account.balance, sgd(480000));
    assert.deepEqual(account.availableBalance, sgd(480000));
    const savings = await (await fetch(`${base}/core/v1/accounts/100-200002-9`)).json();
    assert.deepEqual(savings.balance, sgd(1020000));
  });
});

test('the same posting key moves money once', async () => {
  await withServer(async (base) => {
    const body = { debitAccountId: '100-200001-1', creditAccountId: '100-200002-9', amount: sgd(10000) };
    const first = await post(base, '/core/v1/postings', 'p-same', body);
    const second = await post(base, '/core/v1/postings', 'p-same', body);
    assert.equal(first.status, 201);
    assert.equal(second.status, 200);
    assert.equal((await first.json()).postingId, (await second.json()).postingId);
    const account = await (await fetch(`${base}/core/v1/accounts/100-200001-1`)).json();
    assert.deepEqual(account.balance, sgd(490000));
  });
});

test('a hold above the available balance is refused and nothing is held', async () => {
  await withServer(async (base) => {
    const res = await post(base, '/core/v1/holds', 'h-big', { accountId: '100-300001-5', amount: sgd(40000) });
    assert.equal(res.status, 422);
    assert.equal((await res.json()).code, 'CORE_INSUFFICIENT_FUNDS');
    const account = await (await fetch(`${base}/core/v1/accounts/100-300001-5`)).json();
    assert.deepEqual(account.availableBalance, sgd(30000));
  });
});

test('a released hold frees the available balance; a down core answers 503', async () => {
  await withServer(async (base) => {
    const hold = await (await post(base, '/core/v1/holds', 'h2', { accountId: '100-200001-1', amount: sgd(1000) })).json();
    assert.equal((await post(base, `/core/v1/holds/${hold.holdId}:release`, 'r2')).status, 200);
    const account = await (await fetch(`${base}/core/v1/accounts/100-200001-1`)).json();
    assert.deepEqual(account.availableBalance, sgd(500000));
    await post(base, '/control/mode', 'm', { mode: 'down' });
    assert.equal((await fetch(`${base}/core/v1/accounts/100-200001-1`)).status, 503);
  });
});
