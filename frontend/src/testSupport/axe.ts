import axe from 'axe-core';
import { expect } from 'vitest';

/**
 * Structural axe run for jsdom component/dialog tests. Route-level axe in
 * `e2e/accessibility.spec.ts` only sees dialogs an e2e spec opens; this is the
 * cheap complement for component tests.
 *
 * Layout-dependent rules are disabled: jsdom has no layout engine, so
 * `color-contrast`, target size, scroll-region and page-level landmark checks
 * cannot be trusted here (they stay in Playwright). Everything else -- roles,
 * names, ARIA relationships, nested interactive content, form labels -- runs.
 */
const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

const DISABLED_RULES = [
  'color-contrast',
  'target-size',
  'scrollable-region-focusable',
  'region',
  'landmark-one-main',
  'page-has-heading-one',
  'html-has-lang',
  'document-title',
  'bypass',
  'frame-tested',
];

export async function axeViolations(root: HTMLElement = document.body) {
  const results = await axe.run(root, {
    runOnly: { type: 'tag', values: WCAG_TAGS },
    rules: Object.fromEntries(DISABLED_RULES.map((id) => [id, { enabled: false }])),
  });
  return results.violations.filter((violation) => {
    // Match the route gate: critical/serious block; heading-order and
    // label-content-name-mismatch always block.
    if (violation.id === 'heading-order' || violation.id === 'label-content-name-mismatch') {
      return true;
    }
    return violation.impact === 'critical' || violation.impact === 'serious';
  });
}

/** Assert no blocking structural axe violations in the rendered DOM (portals included). */
export async function expectNoA11yViolations(root: HTMLElement = document.body): Promise<void> {
  const violations = await axeViolations(root);
  const summary = violations.map((v) => ({
    id: v.id,
    impact: v.impact,
    help: v.help,
    nodes: v.nodes.map((n) => n.target),
  }));
  expect(summary, JSON.stringify(summary, null, 2)).toEqual([]);
}
