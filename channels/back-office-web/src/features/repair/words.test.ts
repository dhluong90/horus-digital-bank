import { describe, expect, it } from 'vitest';
import { auditDetail, hubSentence } from './words';
import { personName } from '../../labels';

describe('repair timeline in words', () => {
  it('reads the opening code as words', () => {
    expect(auditDetail('OPENED', 'UNKNOWN_OUTCOME: OUTCOME_UNKNOWN')).toBe('Outcome unknown');
  });

  it('reads a lease as a time of day, never an instant', () => {
    const text = auditDetail('CLAIMED', 'lease until 2026-12-23T13:36:15.408891Z') ?? '';
    expect(text).toMatch(/^Held until \d{1,2}:\d{2} [ap]m$/);
  });

  it('reads a hub answer as a sentence', () => {
    expect(auditDetail('HUB_CHECKED', 'hub says NOT_FOUND')).toBe('The hub has no record of this payment.');
    expect(auditDetail('HUB_CHECKED', 'hub says ACSC HUB-7731-A')).toBe('The hub says settled, reference HUB-7731-A.');
    expect(auditDetail('PREPARED', 'RELEASE NOT_RECEIVED_BY_HUB')).toBe('Release the money. The hub never received it');
  });

  it('shows no detail for an action it does not know', () => {
    expect(auditDetail('SOMETHING_NEW', 'RAW_CODE')).toBeUndefined();
  });

  it('names the time of a stored "no record"', () => {
    expect(hubSentence({ hubStatus: 'NOT_FOUND' }, new Date().toISOString())).toMatch(/^The hub has no record of this payment, checked today, /);
  });
});

describe('a checker never sees an account id', () => {
  it('treats a name that is the id as no name', () => {
    const id = '35ba89ee-0821-4f72-bc27-7d140c8af323';
    expect(personName(id, id, { subject: 'other' }, 'A maker')).toBe('A maker');
  });
});
