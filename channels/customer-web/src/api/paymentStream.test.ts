import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { FakeEventSource } from '../test/fakeEventSource';
import { closePaymentStream, followPayments } from './paymentStream';

beforeEach(() => {
  vi.useFakeTimers();
  FakeEventSource.reset();
  vi.stubGlobal('EventSource', FakeEventSource);
});
afterEach(() => {
  closePaymentStream();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});
const last = () => FakeEventSource.instances.at(-1);

it('a stream that keeps dropping is opened ever less often, and what was missed is read at most every 20 s (#721)', () => {
  const onOpen = vi.fn();
  followPayments({ onFrame: () => undefined, onOpen });
  let known = 0;
  for (let s = 0; s < 60; s += 1) {
    if (FakeEventSource.instances.length > known) {
      known = FakeEventSource.instances.length;
      const mine = last();
      mine?.open();
      setTimeout(() => mine?.fail(), 3000);
    }
    vi.advanceTimersByTime(1000);
  }
  expect(FakeEventSource.instances.length).toBeLessThanOrEqual(5);
  expect(onOpen.mock.calls.length).toBeLessThanOrEqual(4); // at 0, 20, 40 and 60 s
  expect(onOpen.mock.calls.length).toBeGreaterThan(1);
});

it('after a while without a drop the first pause is short again', () => {
  followPayments({ onFrame: () => undefined });
  for (const pause of [3000, 6000]) {
    last()?.open();
    last()?.fail();
    vi.advanceTimersByTime(pause);
  }
  expect(FakeEventSource.instances).toHaveLength(3);
  last()?.open();
  vi.advanceTimersByTime(31_000);
  last()?.fail();
  vi.advanceTimersByTime(3000);
  expect(FakeEventSource.instances).toHaveLength(4);
});

it('a listener that stops twice does not close the stream of the next one (#716)', () => {
  const stop = followPayments({ onFrame: () => undefined });
  stop();
  closePaymentStream();
  followPayments({ onFrame: () => undefined });
  stop();
  vi.advanceTimersByTime(10_000);
  expect(last()?.closed).toBe(false);
});

it('opens for a page that starts to listen after the pause ended with nobody there (#721)', () => {
  const stop = followPayments({ onFrame: () => undefined });
  last()?.fail();
  vi.advanceTimersByTime(2000);
  stop();
  vi.advanceTimersByTime(2000);
  followPayments({ onFrame: () => undefined });
  expect(FakeEventSource.instances).toHaveLength(2);
});
