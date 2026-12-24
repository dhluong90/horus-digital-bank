import { describe, expect, it } from 'vitest';
import { ApiError } from '../../api/client';
import { groupTyped } from '../../components/AmountPad';
import { noticeFor, tooManyLine } from './problems';

const err = (status: number, code: string, retryAfterSeconds?: number) => new ApiError({ status, code, ...(retryAfterSeconds ? { retryAfterSeconds } : {}) });

describe('plain wording for failures', () => {
  it('a name check that timed out or could not be reached says nothing was sent, in grey', () => {
    for (const code of ['NAME_CHECK_TIMEOUT', 'NAME_CHECK_UNAVAILABLE']) {
      const n = noticeFor(err(code === 'NAME_CHECK_TIMEOUT' ? 504 : 503, code));
      expect(n).toMatchObject({ title: 'We could not check the name', body: 'Nothing was sent. Try again in a moment.', tone: 'wait' });
    }
  });

  it('every rate limit says there were too many tries, that nothing changed and when to try again', () => {
    for (const code of ['RATE_LIMITED', 'STEP_UP_RATE_LIMITED', 'FX_QUOTE_RATE_LIMITED']) {
      expect(noticeFor(err(429, code, 30))).toMatchObject({ title: 'Too many tries', body: 'Nothing was sent or changed. Wait 30 seconds, then try again.', tone: 'wait', retryAfterSeconds: 30 });
    }
    expect(noticeFor(err(429, 'RATE_LIMITED', 1)).body).toBe('Nothing was sent or changed. Wait 1 second, then try again.');
    expect(noticeFor(err(429, 'RATE_LIMITED', 840)).body).toBe('Nothing was sent or changed. Wait 14 minutes, then try again.');
    expect(noticeFor(err(429, 'RATE_LIMITED')).body).toBe('Nothing was sent or changed. Wait a few minutes, then try again.');
  });

  it('the one-line form is only for a rate limit', () => {
    expect(tooManyLine(err(429, 'RATE_LIMITED', 42))).toBe('Too many tries. Nothing was sent or changed. Wait 42 seconds, then try again.');
    expect(tooManyLine(err(409, 'LIMIT_CHANGED'))).toBeNull();
  });

  it('a network failure is offline, and no code reaches the screen', () => {
    expect(noticeFor(new TypeError('Failed to fetch')).title).toBe('No internet connection');
    expect(noticeFor(err(500, 'SOMETHING_ODD'))).not.toMatchObject({ body: expect.stringContaining('SOMETHING_ODD') });
  });
});

describe('typed amounts', () => {
  it('group thousands without arithmetic', () => {
    expect(groupTyped('1250.5')).toBe('1,250.5');
    expect(groupTyped('1000000')).toBe('1,000,000');
    expect(groupTyped('120')).toBe('120');
  });
});
