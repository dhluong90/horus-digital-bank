import { closePaymentStream } from '../api/paymentStream';

/** Minimal EventSource stand-in so tests can push frames the way the payments stream does. */
export class FakeEventSource {
  static instances: FakeEventSource[] = [];
  onmessage: ((e: MessageEvent<string>) => void) | null = null;
  onopen: (() => void) | null = null;
  onerror: (() => void) | null = null;
  closed = false;
  private listeners = new Map<string, Array<(e: MessageEvent<string>) => void>>();
  constructor(readonly url: string, readonly init?: EventSourceInit) {
    FakeEventSource.instances.push(this);
  }
  addEventListener(type: string, fn: (e: MessageEvent<string>) => void) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), fn]);
  }
  close() {
    this.closed = true;
  }
  /** Delivers a named `payment.status` event, as the real stream does. An event with no name arrives as `message`. */
  emit(data: unknown, type = 'payment.status') {
    const e = new MessageEvent(type, { data: JSON.stringify(data) });
    for (const fn of this.listeners.get(type) ?? []) fn(e);
    if (type === 'message') this.onmessage?.(e);
  }
  open() {
    this.onopen?.();
  }
  fail() {
    this.onerror?.();
  }
  static reset() {
    closePaymentStream();
    FakeEventSource.instances = [];
  }
}
