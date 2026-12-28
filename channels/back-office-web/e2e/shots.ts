import type { Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';

// SHOTS=1: screens at 1440x900 (above the fold) and 1440x1200, into SHOTS_DIR (default ./shots).
const OUT = process.env['SHOTS_DIR'] ?? 'shots';
export const shooting = Boolean(process.env['SHOTS']);

export async function shoot(page: Page, name: string): Promise<void> {
  if (!shooting) return;
  mkdirSync(OUT, { recursive: true });
  for (const [w, h] of [[1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(150);
    await page.screenshot({ path: `${OUT}/${w}x${h}-${name}.png` });
  }
  await page.setViewportSize({ width: 1440, height: 900 });
}
