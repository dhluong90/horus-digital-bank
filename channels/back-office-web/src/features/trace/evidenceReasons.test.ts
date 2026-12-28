import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { DEFAULT_CONFIG } from '../../config';

// The service refuses a reason shorter than its minimum (OpsProperties.Evidence.minReason). The page offers a fixed list, so every
// entry must pass, or an operator picks a reason and gets no file.
const PROPS = resolve(__dirname, '../../../../../services/payments/src/main/java/com/horus/bap/payments/config/OpsProperties.java');

function minReason(): number {
  const src = readFileSync(PROPS, 'utf8');
  const m = /record Evidence\(@Min\(\d+\) @Max\(\d+\) @DefaultValue\("(\d+)"\) int minReason/.exec(src);
  if (!m?.[1]) throw new Error('minReason default not found in OpsProperties.java');
  return Number(m[1]);
}

describe('evidence reasons offered on the page', () => {
  it('reads the shortest reason the service takes', () => {
    expect(minReason()).toBeGreaterThanOrEqual(3);
  });

  it.each(DEFAULT_CONFIG.evidenceReasons)('"%s" is long enough for the service', (reason) => {
    expect(reason.trim().length).toBeGreaterThanOrEqual(minReason());
  });
});
