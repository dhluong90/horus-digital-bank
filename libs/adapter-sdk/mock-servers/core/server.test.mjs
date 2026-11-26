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

test('ping answers like a leaf service', async () => {
  await withServer(async (base) => {
    const body = await (await fetch(`${base}/core/v1/ping`)).json();
    assert.deepEqual(body, { service: 'core-mock', downstream: [] });
  });
});

test('seeded account has the demo balance', async () => {
  await withServer(async (base) => {
    const body = await (await fetch(`${base}/core/v1/accounts/100-200001-1`)).json();
    assert.equal(body.balanceMinor, 500000);
    assert.equal(body.currency, 'SGD');
  });
});

test('unknown account is 404', async () => {
  await withServer(async (base) => {
    assert.equal((await fetch(`${base}/core/v1/accounts/nope`)).status, 404);
  });
});
