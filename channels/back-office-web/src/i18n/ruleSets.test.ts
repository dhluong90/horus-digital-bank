import { readdirSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { en } from './en';

// The rule sets the payment process ships. Staff see words for each in the trace; a new rule set without words fails here.
const RULES = resolve(__dirname, '../../../../process/payment-process/src/main/resources/rules');

describe('rule set names', () => {
  const ids = readdirSync(RULES)
    .filter((f) => f.endsWith('.yaml'))
    .map((f) => /^ruleSet:\s*(\S+)/m.exec(readFileSync(resolve(RULES, f), 'utf8'))?.[1] ?? '');

  it('reads the ids from the payment process', () => {
    expect(ids.length).toBeGreaterThanOrEqual(11);
    expect(ids).not.toContain('');
  });

  it.each(ids)('has words for %s', (id) => {
    expect(en).toHaveProperty([`ruleSet.${id}`]);
  });
});
