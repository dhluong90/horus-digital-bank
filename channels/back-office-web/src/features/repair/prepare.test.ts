import { describe, expect, it } from 'vitest';
import { canSend, prepareBody } from './prepare';

describe('repair prepare body', () => {
  it('sends the reason the maker picked with a release', () => {
    expect(prepareBody('RELEASE', 'NOT_RECEIVED_BY_HUB', '  Hub has no record.  ', 'chk_1')).toEqual({
      action: 'RELEASE',
      reasonCode: 'NOT_RECEIVED_BY_HUB',
      note: 'Hub has no record.',
      hubCheckId: 'chk_1',
    });
  });

  it('drops a reason left over from an earlier choice when the action takes none', () => {
    expect(prepareBody('RESOLVE_SETTLED', 'NOT_RECEIVED_BY_HUB', '', 'chk_1')).toEqual({ action: 'RESOLVE_SETTLED', hubCheckId: 'chk_1' });
  });

  it('holds Send until a release or a failed resolution has a reason', () => {
    expect(canSend(null, '')).toBe(false);
    expect(canSend('RELEASE', '')).toBe(false);
    expect(canSend('RESOLVE_FAILED', '')).toBe(false);
    expect(canSend('RELEASE', 'CUSTOMER_CANCELLED')).toBe(true);
    expect(canSend('RESOLVE_SETTLED', '')).toBe(true);
    expect(canSend('RAISE_MONEY_CASE', '')).toBe(true);
  });
});
