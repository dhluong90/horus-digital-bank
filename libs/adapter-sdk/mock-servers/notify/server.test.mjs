import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createNotify } from './server.mjs';

async function withServer(fn) {
  const server = createNotify();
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

test('ping answers like a leaf service', async () => {
  await withServer(async (base) => {
    const res = await fetch(`${base}/notify/v1/ping`);
    assert.equal(res.status, 200);
    assert.deepEqual(await res.json(), { service: 'notify-mock', downstream: [] });
  });
});

test('accepts a notification and reads it back filtered by partyId', async () => {
  await withServer(async (base) => {
    const sent = await post(base, '/notify/v1/messages', 'k-1', {
      partyId: 'C-1001',
      channel: 'PUSH_AND_EMAIL',
      event: 'COMPLETED',
      template: 'PAYMENT_COMPLETED',
      message: 'Your payment of SGD 200.00 to Ben L** succeeded.',
      amount: { currency: 'SGD', amountMinor: 20000 },
      payeeNameMasked: 'BEN L**',
      reference: 'pmt_01JD0000000000000000000001',
    });
    assert.equal(sent.status, 201);
    const receipt = await sent.json();
    assert.equal(receipt.status, 'SENT');
    assert.ok(receipt.notificationId.startsWith('NTF-'));
    assert.ok(receipt.sentAt);

    await post(base, '/notify/v1/messages', 'k-2', {
      partyId: 'C-1002',
      channel: 'PUSH',
      message: 'Other party notice',
    });

    const all = await (await fetch(`${base}/notify/v1/messages`)).json();
    assert.equal(all.items.length, 2);

    const satishOnly = await (await fetch(`${base}/notify/v1/messages?partyId=C-1001`)).json();
    assert.equal(satishOnly.items.length, 1);
    assert.equal(satishOnly.items[0].notificationId, receipt.notificationId);
    assert.equal(satishOnly.items[0].payeeNameMasked, 'BEN L**');
  });
});

test('replaying the same idempotency key returns the stored receipt once', async () => {
  await withServer(async (base) => {
    const payload = {
      partyId: 'C-1001',
      channel: 'PUSH',
      message: 'Alert once',
    };
    const first = await post(base, '/notify/v1/messages', 'k-same', payload);
    const second = await post(base, '/notify/v1/messages', 'k-same', payload);
    assert.equal(first.status, 201);
    assert.equal(second.status, 200);
    assert.equal((await first.json()).notificationId, (await second.json()).notificationId);

    const mismatch = await post(base, '/notify/v1/messages', 'k-same', {
      partyId: 'C-1001',
      channel: 'SMS',
      message: 'Different payload',
    });
    assert.equal(mismatch.status, 422);
    assert.equal((await mismatch.json()).code, 'IDEMPOTENCY_KEY_REUSE_MISMATCH');

    const stored = await (await fetch(`${base}/notify/v1/messages`)).json();
    assert.equal(stored.items.length, 1);
  });
});

test('down mode answers 503 and control reset clears state', async () => {
  await withServer(async (base) => {
    await post(base, '/notify/v1/messages', 'k-a', { partyId: 'C-1001', channel: 'PUSH', message: 'Before reset' });
    await fetch(`${base}/control/mode`, {
      method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ mode: 'down' }),
    });
    const downRes = await post(base, '/notify/v1/messages', 'k-b', { partyId: 'C-1001', channel: 'PUSH', message: 'While down' });
    assert.equal(downRes.status, 503);
    assert.equal((await downRes.json()).code, 'NOTIFY_UNAVAILABLE');

    await fetch(`${base}/control/reset`, { method: 'POST' });
    const afterReset = await (await fetch(`${base}/notify/v1/messages`)).json();
    assert.equal(afterReset.items.length, 0);
  });
});
