// MINI_APP section 9 (MA-A11Y-3): an automated scan of every screen with axe-core, in both schemes, against the WCAG
// 2.2 A and AA rules. A serious or critical finding fails the run; the manual passes of section 9 stay a release gate.
// One launch per scheme: the screens are reached through the app's own router and the theme is switched as Telegram
// switches it, because session exchanges and the reads of a session are rate-limited (ARCHITECTURE API-18).
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import { expect, test } from './support/fixture';
import { routeTo } from './support/navigation';
import { SCREENS } from './support/screens';
import { setScheme } from './support/telegram';

const TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

/** The serious and critical findings of the visible screen, one line each: rule, impact and the first target. */
async function findings(page: Page, screen: string): Promise<string[]> {
  await page.waitForLoadState('networkidle');
  await expect(page.locator('[aria-busy="true"]')).toHaveCount(0);
  // A control just changed is measured at rest: a segment's colours ease over 200 ms (base.css), and a contrast taken
  // half-way through is neither the old nor the new state.
  await page.waitForFunction(() =>
    document.getAnimations().every((animation) => !(animation instanceof CSSTransition) || animation.playState !== 'running'),
  );
  const result = await new AxeBuilder({ page }).withTags(TAGS).analyze();
  return result.violations
    .filter((violation) => violation.impact === 'serious' || violation.impact === 'critical')
    .map((violation) => `${screen}: ${violation.id} (${violation.impact}) at ${violation.nodes[0]?.target.join(' ') ?? '?'}`);
}

test('no serious accessibility finding on any screen, in the light and the dark scheme', async ({ app }) => {
  test.setTimeout(240_000);
  const page = await app.launch({ scheme: 'light' });
  const found: string[] = [];
  // One water entry of today, so the day detail has a row whose edit sheet is scanned (MINI_APP S-13).
  await routeTo(page, '/log/water');
  await page.getByRole('button', { name: /^Add \d+ ml$/ }).first().click();
  await expect(page.getByText(/^Added \d+ ml$/)).toBeVisible();
  for (const scheme of ['light', 'dark'] as const) {
    // Each scheme in a session of its own: one scheme's scan reads every screen, and both took one session to its
    // 120 reads a minute (ARCHITECTURE API-18) exactly, so one more read on a screen was refused (supervisor decision,
    // 2026-11-28, the Nights view of Sleep). Two launches stay inside the six exchanges a minute.
    if (scheme === 'dark') await app.launch({ scheme: 'light' });
    await setScheme(page, scheme);
    await expect.poll(() => page.evaluate(() => document.documentElement.dataset.scheme ?? 'light')).toBe(scheme);
    for (const [name, path] of SCREENS) {
      await routeTo(page, path);
      found.push(...(await findings(page, `${scheme} ${name}`)));
      if (name === '15-day') {
        // The edit sheet of an entry is a state of the day detail, not a route: its fields are scanned open.
        await page.getByRole('region', { name: 'Water' }).getByRole('button', { name: /^\d\d:\d\d Water, / }).first().click();
        await expect(page.getByRole('dialog', { name: 'Water entry' })).toBeVisible();
        found.push(...(await findings(page, `${scheme} ${name}-edit-sheet`)));
        continue;
      }
      if (name === '20-reminders') {
        // The custom water interval is a state of the hub, not a route: its fields are scanned open.
        await page.getByRole('group', { name: /^Water/ }).getByRole('radio', { name: 'Custom interval' }).check();
        await expect(page.getByLabel('Every, in minutes')).toBeVisible();
        found.push(...(await findings(page, `${scheme} ${name}-custom`)));
        continue;
      }
      if (path !== '/insights') continue;
      // The Year tab of Insights is a state of its screen, not a route (supervisor decision, 2026-11-28): one more
      // read, so the scan stays inside the 120 reads a minute of a session (ARCHITECTURE API-18).
      await page.getByRole('group', { name: 'Period' }).getByLabel('Year').check();
      await expect(page.getByRole('region', { name: 'Year' })).toBeVisible();
      found.push(...(await findings(page, `${scheme} ${name}-year`)));
      // The Compare tab (supervisor decision, 2026-11-28): the same, one more read.
      await page.getByRole('group', { name: 'Period' }).getByLabel('Compare').check();
      await expect(page.getByRole('region', { name: 'Compare' })).toBeVisible();
      found.push(...(await findings(page, `${scheme} ${name}-compare`)));
      // The Rhythm tab (supervisor decision, 2026-11-28): the same, one more read.
      await page.getByRole('group', { name: 'Period' }).getByLabel('Rhythm').check();
      await expect(page.getByRole('region', { name: 'Rhythm' })).toBeVisible();
      found.push(...(await findings(page, `${scheme} ${name}-rhythm`)));
    }
  }
  expect(found).toEqual([]);
});
