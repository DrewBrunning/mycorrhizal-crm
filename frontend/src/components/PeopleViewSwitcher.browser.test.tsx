import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import i18n from '../i18n/config';
import PeopleViewSwitcher from './PeopleViewSwitcher';

// Issue #3844: real-browser tier. All six shipped locales must render every
// switcher label without truncation or overflow at phone width, and every
// target must be at least 44px (WCAG 2.5.5 / Material).
afterEach(async () => {
  cleanup();
  await i18n.changeLanguage('en');
});

const LOCALES = ['en', 'de', 'es', 'fr', 'it', 'nl'] as const;

for (const lng of LOCALES) {
  test(`People views switcher fits 375px with 44px targets and untruncated labels in ${lng}`, async () => {
    await page.viewport(375, 812);
    await i18n.changeLanguage(lng);
    render(
      <ThemeProvider theme={createTheme()}>
        <MemoryRouter>
          <div style={{ width: 343 }}>
            <PeopleViewSwitcher current="list" />
          </div>
        </MemoryRouter>
      </ThemeProvider>,
    );

    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);
    const group = screen.getByRole('group', { name: i18n.t('peopleViews.label') });
    expect(group.scrollWidth).toBeLessThanOrEqual(group.clientWidth);
    const keys = ['peopleViews.list', 'nav.network', 'nav.map'];
    const links = within(group).getAllByRole('link');
    expect(links).toHaveLength(3);
    links.forEach((link, index) => {
      expect(link).toHaveTextContent(i18n.t(keys[index]));
      const box = link.getBoundingClientRect();
      expect(box.width, link.textContent ?? '').toBeGreaterThanOrEqual(44);
      expect(box.height, link.textContent ?? '').toBeGreaterThanOrEqual(44);
      expect(box.left, link.textContent ?? '').toBeGreaterThanOrEqual(0);
      expect(box.right, link.textContent ?? '').toBeLessThanOrEqual(375.5);
      expect(link.scrollWidth, link.textContent ?? '').toBeLessThanOrEqual(link.clientWidth + 1);
      expect(link.scrollHeight, link.textContent ?? '').toBeLessThanOrEqual(link.clientHeight + 1);
      const style = getComputedStyle(link);
      expect(style.textOverflow).not.toBe('ellipsis');
      expect(style.whiteSpace).not.toBe('nowrap');
    });
  });
}
