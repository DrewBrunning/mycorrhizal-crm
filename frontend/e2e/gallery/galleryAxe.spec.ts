import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';
import { EXTRA_A11Y_RULES, isBlockingA11yViolation, WCAG_A11Y_TAGS } from '../a11yChecks';
import {
  INPUT_TEXT_MIN_RATIO,
  inputContrastFailures,
  measureInputTextContrast,
} from '../inputContrast';
import { themeVariants } from '../themeMatrix';

// One page x every theme x mode, on every PR. `color-contrast` is skipped only for
// the low-contrast tier (it knowingly fails AA); a new assets/themes/<id>.json
// joins the sweep with no edit here.
for (const variant of themeVariants(true)) {
  test(`gallery (${variant.name}) has no blocking a11y violations`, async ({ page }) => {
    await page.goto(`/gallery.html?theme=${variant.themeId}&mode=${variant.mode}`);
    await expect(page.getByTestId('gallery-title')).toBeVisible();
    await page.evaluate(() => document.fonts.ready);

    const extra = Object.fromEntries(EXTRA_A11Y_RULES.map((id) => [id, { enabled: true }]));
    if (variant.skipColorContrast) extra['color-contrast'] = { enabled: false };
    const results = await new AxeBuilder({ page })
      .options({ runOnly: { type: 'tag', values: WCAG_A11Y_TAGS }, rules: extra })
      .analyze();
    const blocking = results.violations.filter(isBlockingA11yViolation).map((v) => ({
      id: v.id,
      impact: v.impact,
      nodes: v.nodes.length,
      first: v.nodes[0]?.target,
      html: v.nodes.map((n) => n.html.slice(0, 160)),
    }));
    expect(blocking, JSON.stringify(blocking, null, 2)).toEqual([]);

    // #3102: axe returns inputs as `incomplete` and skips placeholders; measure
    // typed text and placeholders directly, except where color-contrast is off.
    if (!variant.skipColorContrast) {
      const lowInputs = inputContrastFailures(await measureInputTextContrast(page));
      expect(
        lowInputs,
        `input text below ${INPUT_TEXT_MIN_RATIO}:1\n${JSON.stringify(lowInputs, null, 2)}`,
      ).toEqual([]);
    }
  });
}
