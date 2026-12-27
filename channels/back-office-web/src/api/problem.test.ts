import { describe, expect, it } from 'vitest';
import { ApiError } from './client';
import { problemWords } from './problem';

const validator = 'reasonCode must be one of [NOT_RECEIVED_BY_HUB, REJECTED_BY_HUB, CUSTOMER_CANCELLED, OPERATOR_RELEASED]';

describe('problem words', () => {
  it('never shows the validator text of a refused field; names the field in plain words', () => {
    const e = new ApiError({ status: 422, code: 'VALIDATION_FAILED', title: 'Validation failed', detail: validator, violations: [{ field: 'reasonCode', message: validator }] });
    const w = problemWords(e);
    expect(w).toEqual({ title: 'Not accepted', text: 'Pick a reason from the list.', forbidden: false });
    expect(JSON.stringify(w)).not.toMatch(/reasonCode|NOT_RECEIVED_BY_HUB|Validation failed/);
  });

  it('gives a known problem code its own sentence', () => {
    const e = new ApiError({ status: 422, code: 'HUB_EVIDENCE_REQUIRED', title: 'Hub evidence required', detail: "The hub's stored answer is NOT_FOUND; it does not support resolving as failed." });
    expect(problemWords(e).text).toBe('The hub answer does not support this choice. Check the hub again or pick another.');
  });

  it('falls back on the status class for any other 4xx', () => {
    expect(problemWords(new ApiError({ status: 400, detail: 'x must not be null' })).text).toBe('Some details were not accepted. Check your choices and try again.');
    expect(problemWords(new ApiError({ status: 409, code: 'SOMETHING_NEW', detail: 'raw' })).title).toBe('Changed meanwhile');
    expect(problemWords(new ApiError({ status: 404, detail: 'raw' })).title).toBe('Not found');
  });

  it('reads a 403 as blocked and a network failure as a plain failure', () => {
    expect(problemWords(new ApiError({ status: 403, detail: 'raw' }))).toMatchObject({ title: 'No access', forbidden: true });
    expect(problemWords(new TypeError('Failed to fetch'))).toEqual({ title: 'Something went wrong', text: 'Try again in a moment.', forbidden: false });
  });
});
