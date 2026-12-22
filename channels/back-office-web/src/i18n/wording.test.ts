import { describe, expect, it } from 'vitest';
import { en } from './en';

describe('match wording', () => {
  it('never claims settlement reconciliation or nostro tie-out', () => {
    const all = Object.values(en).join('\n').toLowerCase();
    expect(all).not.toContain('reconciled to settlement');
    expect(all).not.toContain('nostro tied');
    expect(all).not.toContain('tied to nostro');
  });
});
