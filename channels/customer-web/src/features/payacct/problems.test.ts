import { describe, expect, it } from 'vitest';
import { ApiError } from '../../api/client';
import { groupTyped } from '../../components/AmountPad';
import { noticeFor } from './problems';

const err = (status: number, code: string, retryAfterSeconds?: number) => new ApiError({ status, code, ...(retryAfterSeconds ? { retryAfterSeconds } : {}) });

describe('plain wording for failures', () => {
  it('a name check that timed out or could not be reached says nothing was sent, in grey', () => {
    for (const code of ['NAME_CHECK_TIMEOUT', 'NAME_CHECK_UNAVAILABLE']) {
      const n = noticeFor(err(code === 'NAME_CHECK_TIMEOUT' ? 504 : 503, code));
      expect(n).toMatchObject({ title: 'We could not check the name', body: 'Nothing was sent. Try again in a moment.', tone: 'wait' });
    }
  });

  it('a rate limit says how long to wait when Retry-After is known', () => {
    expect(noticeFor(err(429, 'RATE_LIMITED', 30)).body).toBe('Wait 30 seconds, then try again.');
    expect(noticeFor(err(429, 'RATE_LIMITED')).body).toBe('Wait a few minutes, then try again.');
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
