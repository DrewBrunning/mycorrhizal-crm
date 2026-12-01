import { expect, test } from '@playwright/test';
import { THEME_TOKENS } from '../../src/themes/generated/tokens';
import { foregroundContrast } from '../inputContrast';
import { themeVariants } from '../themeMatrix';

// #3096: WCAG 1.4.11 non-text contrast of the form-control edges, rendered.
// axe does not test non-text contrast, so the gallery axe sweep passes while
// text-field outlines, switch tracks and slider rails sit at MUI's alpha
// defaults (1.5-3.1:1). The theme standard makes `border.strong` the
// form-control border and holds it to the tier's `borderStrong` floor; this
// measures what is actually painted, composited over the nearest opaque
// ancestor background.
//
// Enabled controls only: WCAG exempts inactive components, and focused/error
// outlines keep MUI's primary/error colours on purpose.

/** The tier's `borderStrong` floor (theme-standards.md): 4.5 high-contrast, else 3. */
function borderStrongFloor(themeId: string): number {
  const tier = THEME_TOKENS[themeId]?.tier;
  if (!tier) throw new Error(`no generated tokens for theme ${themeId}`);
  return tier === 'high-contrast' ? 4.5 : 3;
}

interface Sample {
  what: string;
  color: string;
  opacity: number;
  backgroundLayers: string[];
}

for (const variant of themeVariants(true)) {
  test(`gallery (${variant.name}) form-control edges meet the border.strong floor`, async ({
    page,
  }) => {
    const themeId = variant.themeId;
    if (!themeId) throw new Error(`themeVariants(true) gave ${variant.name} no theme id`);
    const floor = borderStrongFloor(themeId);
    await page.goto(`/gallery.html?theme=${themeId}&mode=${variant.mode}`);
    await expect(page.getByTestId('gallery-title')).toBeVisible();
    await page.evaluate(() => document.fonts.ready);
    // Nothing focused or hovered: the resting colours are what is measured.
    await page.mouse.move(0, 0);
    await page.evaluate(() => (document.activeElement as HTMLElement | null)?.blur());

    const samples: Sample[] = await page.evaluate(() => {
      // Background layers start at the element's *parent*: the measured edge is
      // painted on top of whatever is behind the element, not on itself.
      const layersBehind = (el: Element): string[] => {
        const out: string[] = [];
        for (let n = el.parentElement; n; n = n.parentElement)
          out.push(getComputedStyle(n).backgroundColor);
        return out;
      };
      const label = (el: Element, kind: string): string => {
        const field = el.closest('.MuiFormControl-root, .MuiFormControlLabel-root, .MuiBox-root');
        // The visible label only (an outlined field repeats it in its notch legend).
        const named = field?.querySelector('.MuiInputLabel-root, .MuiFormControlLabel-label, p');
        const text = ((named ?? field)?.textContent ?? '').trim().replace(/\s+/g, ' ').slice(0, 40);
        return `${kind} "${text}"`;
      };
      const out: Array<{
        what: string;
        color: string;
        opacity: number;
        backgroundLayers: string[];
      }> = [];

      for (const el of document.querySelectorAll('.MuiOutlinedInput-notchedOutline')) {
        const root = el.closest('.MuiOutlinedInput-root');
        if (!root) continue;
        if (['Mui-disabled', 'Mui-focused', 'Mui-error'].some((c) => root.classList.contains(c)))
          continue;
        out.push({
          what: label(el, 'OutlinedInput outline'),
          color: getComputedStyle(el).borderTopColor,
          opacity: Number(getComputedStyle(el).opacity),
          backgroundLayers: layersBehind(el),
        });
      }

      for (const el of document.querySelectorAll('.MuiSwitch-track')) {
        const base = el.parentElement?.querySelector('.MuiSwitch-switchBase');
        if (!base || base.classList.contains('Mui-disabled')) continue;
        const checked = base.classList.contains('Mui-checked');
        out.push({
          what: label(el, `Switch track (${checked ? 'checked' : 'unchecked'})`),
          color: getComputedStyle(el).backgroundColor,
          opacity: Number(getComputedStyle(el).opacity),
          backgroundLayers: layersBehind(el),
        });
      }

      for (const el of document.querySelectorAll('.MuiSlider-rail')) {
        if (el.closest('.MuiSlider-root')?.classList.contains('Mui-disabled')) continue;
        out.push({
          what: label(el, 'Slider rail'),
          color: getComputedStyle(el).backgroundColor,
          opacity: Number(getComputedStyle(el).opacity),
          backgroundLayers: layersBehind(el),
        });
      }
      return out;
    });

    // Guard the selectors: a gallery refactor must not turn this into a vacuous pass.
    const kinds = (prefix: string) => samples.filter((s) => s.what.startsWith(prefix)).length;
    expect(kinds('OutlinedInput outline'), 'no resting outlined inputs found').toBeGreaterThan(0);
    expect(kinds('Switch track (checked)'), 'no checked switch found').toBeGreaterThan(0);
    expect(kinds('Switch track (unchecked)'), 'no unchecked switch found').toBeGreaterThan(0);
    expect(kinds('Slider rail'), 'no slider rail found').toBeGreaterThan(0);

    const failures = samples
      .map((s) => ({
        what: s.what,
        color: s.color,
        opacity: s.opacity,
        ratio: Math.round(foregroundContrast(s.color, s.backgroundLayers, s.opacity) * 100) / 100,
      }))
      .filter((r) => r.ratio < floor);
    expect(
      failures,
      `${variant.name}: edges below the ${floor}:1 border.strong floor\n${JSON.stringify(failures, null, 2)}`,
    ).toEqual([]);
  });
}

// #3096: disabled controls keep MUI's stock (dimmed) look. The enabled-state
// overrides must not leak onto them, or a disabled control reads as enabled.
for (const variant of themeVariants(true)) {
  test(`gallery (${variant.name}) disabled switches and sliders keep MUI's dimmed defaults`, async ({
    page,
  }) => {
    await page.goto(`/gallery.html?theme=${variant.themeId}&mode=${variant.mode}`);
    await expect(page.getByTestId('gallery-title')).toBeVisible();
    await page.evaluate(() => document.fonts.ready);

    const m = await page.evaluate(() => {
      const track = (label: string) => {
        const el = document.evaluate(
          `//label[contains(., "${label}")]//*[contains(@class,"MuiSwitch-track")]`,
          document,
          null,
          XPathResult.FIRST_ORDERED_NODE_TYPE,
          null,
        ).singleNodeValue as Element;
        const cs = getComputedStyle(el);
        const thumb = getComputedStyle(
          (el.parentElement as Element).querySelector('.MuiSwitch-thumb') as Element,
        );
        return {
          opacity: Number(cs.opacity),
          bg: cs.backgroundColor,
          thumb: thumb.backgroundColor,
        };
      };
      const rail = (root: Element) => {
        const cs = getComputedStyle(root.querySelector('.MuiSlider-rail') as Element);
        return { opacity: Number(cs.opacity), bg: cs.backgroundColor };
      };
      const sliders = document.querySelectorAll('.MuiSlider-root');
      const disabledRoot = [...sliders].find((s) => s.classList.contains('Mui-disabled'));
      const enabledRoot = [...sliders].find((s) => !s.classList.contains('Mui-disabled'));
      return {
        onDisabled: track('Switch on disabled'),
        offDisabled: track('Switch off disabled'),
        onEnabled: track('Switch on'),
        offEnabled: track('Switch off'),
        railDisabled: rail(disabledRoot as Element),
        railEnabled: rail(enabledRoot as Element),
      };
    });

    expect(m.onDisabled.opacity, 'disabled checked track is dimmed').toBeLessThan(1);
    expect(m.offDisabled.opacity, 'disabled unchecked track is dimmed').toBeLessThan(1);
    expect(m.railDisabled.opacity, 'disabled rail is dimmed').toBeLessThan(1);
    expect(m.railDisabled.bg, 'disabled rail is not the enabled border.strong').not.toBe(
      m.railEnabled.bg,
    );
    expect(m.offDisabled.thumb, 'disabled thumb is not the enabled raised surface').not.toBe(
      m.offEnabled.thumb,
    );
    expect(m.onDisabled.thumb, 'disabled checked thumb is not the enabled contrast text').not.toBe(
      m.onEnabled.thumb,
    );
  });
}
