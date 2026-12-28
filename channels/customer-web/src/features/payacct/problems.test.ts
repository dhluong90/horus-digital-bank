import { describe, expect, it } from 'vitest';
import { ApiError, isUnknown, NotSentError } from '../../api/client';
import { groupTyped } from '../../components/AmountPad';
import { lineOf, noticeFor, type Doing } from './problems';

const err = (status: number, code: string, retryAfterSeconds?: number) => new ApiError({ status, code, ...(retryAfterSeconds ? { retryAfterSeconds } : {}) });

const COMMANDS: Doing[] = ['payment', 'order', 'schedule', 'answer', 'save', 'change'];
const CLAIM = /nothing|not sent|not moved/i;

describe('plain wording for failures', () => {
  it('a payment whose name could not be read was not sent, and one without a valid check asks for the check again', () => {
    expect(noticeFor(err(503, 'NAME_CHECK_UNAVAILABLE'), 'payment')).toMatchObject({ body: 'Nothing was sent. Try again in a moment.', tone: 'wait' });
    expect(noticeFor(err(503, 'NAME_CHECK_UNAVAILABLE'), 'payment', { unsure: true }).body).not.toMatch(CLAIM);
    for (const code of ['NAME_CHECK_REQUIRED', 'PROXY_LOOKUP_MISMATCH', 'PROXY_LOOKUP_EXPIRED']) {
      expect(noticeFor(err(422, code), 'payment').title).toBe('Check the name again');
    }
  });

  it('a name check that timed out or could not be reached is calm, and claims nothing about earlier tries', () => {
    for (const code of ['NAME_CHECK_TIMEOUT', 'NAME_CHECK_UNAVAILABLE']) {
      const n = noticeFor(err(code === 'NAME_CHECK_TIMEOUT' ? 504 : 503, code), 'check');
      expect(n).toMatchObject({ title: 'We could not check the name', body: 'Try again in a moment.', tone: 'wait' });
    }
  });

  it('every rate limit says there were too many tries, and speaks only about this one', () => {
    for (const code of ['RATE_LIMITED', 'STEP_UP_RATE_LIMITED', 'FX_QUOTE_RATE_LIMITED']) {
      expect(noticeFor(err(429, code, 30), 'payment')).toEqual({ title: 'Too many tries', body: 'This try did not go through. Wait 30\u00a0seconds, then try again.', tone: 'wait' });
    }
    for (const doing of COMMANDS) expect(lineOf(noticeFor(err(429, 'RATE_LIMITED', 30), doing, { unsure: true }))).not.toMatch(CLAIM);
  });

  it('the wait is rounded up, reads as words, and is never longer than an hour', () => {
    const wait = (seconds?: number) => noticeFor(err(429, 'RATE_LIMITED', seconds), 'change').body.replace('This try did not go through. ', '');
    expect(wait(1)).toBe('Wait 1\u00a0second, then try again.');
    expect(wait(1.2)).toBe('Wait 2\u00a0seconds, then try again.');
    expect(wait(91)).toBe('Wait 2\u00a0minutes, then try again.');
    expect(wait(840)).toBe('Wait 14\u00a0minutes, then try again.');
    expect(wait(999999)).toBe('Wait 60\u00a0minutes, then try again.');
    expect(wait()).toBe('Wait a few minutes, then try again.');
    expect(noticeFor(err(429, 'RATE_LIMITED', 42), 'change', { waited: true }).body).toBe('This try did not go through. You can try again now.');
  });

  it('after a try with no answer, a rate limit still says where to look first', () => {
    expect(noticeFor(err(429, 'RATE_LIMITED', 5), 'payment', { unsure: true }).body).toMatch(/Check Activity before you start a new payment\.$/);
    expect(noticeFor(err(429, 'RATE_LIMITED', 5), 'schedule', { unsure: true }).body).toMatch(/Starting over could schedule it twice\.$/);
  });

  it('a lost answer or a server error on a command is unknown, never "nothing was sent"', () => {
    for (const e of [new TypeError('Failed to fetch'), err(500, 'SOMETHING_ODD'), err(503, 'SERVICE_UNAVAILABLE'), err(409, 'IDEMPOTENCY_IN_FLIGHT')]) {
      for (const doing of COMMANDS) {
        const n = noticeFor(e, doing);
        expect(n.body).toMatch(/^We do not know yet/);
        expect(lineOf(n)).not.toMatch(CLAIM);
      }
    }
  });

  it('a new overseas quote has a new key, so an order never says trying again is safe', () => {
    expect(noticeFor(err(503, 'SERVICE_UNAVAILABLE'), 'order').body).not.toMatch(/safe/);
  });

  it('a device that was offline before sending is certain, unless an earlier try had no answer', () => {
    expect(noticeFor(new NotSentError(), 'payment')).toMatchObject({ title: 'No internet connection', body: 'This try was not sent. Connect, then try again.' });
    expect(lineOf(noticeFor(new NotSentError(), 'payment', { unsure: true }))).not.toMatch(CLAIM);
  });

  it('a check that failed on the network is offline, and no code reaches the screen', () => {
    expect(noticeFor(new TypeError('Failed to fetch'), 'check').title).toBe('No internet connection');
    expect(noticeFor(err(500, 'SOMETHING_ODD'), 'check')).not.toMatchObject({ body: expect.stringContaining('SOMETHING_ODD') });
  });
});

describe('typed amounts', () => {
  it('group thousands without arithmetic', () => {
    expect(groupTyped('1250.5')).toBe('1,250.5');
    expect(groupTyped('1000000')).toBe('1,000,000');
    expect(groupTyped('120')).toBe('120');
  });

  it('a key used with other details is an unknown result: look first, never "did not go through"', () => {
    const e = err(422, 'IDEMPOTENCY_KEY_REUSE_MISMATCH');
    expect(noticeFor(e, 'schedule')).toEqual({ title: 'We are checking', body: 'We are checking if this was scheduled. Look in Upcoming before you try again.', tone: 'wait' });
    expect(noticeFor(e, 'payment').body).toMatch(/Look in Activity/);
    expect(isUnknown(e)).toBe(true);
    for (const doing of ['payment', 'order', 'schedule'] as Doing[]) expect(lineOf(noticeFor(e, doing))).not.toMatch(/did not go through|nothing/i);
  });
});
