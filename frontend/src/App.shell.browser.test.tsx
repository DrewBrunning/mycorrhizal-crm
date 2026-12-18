import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { page } from 'vitest/browser';
import App from './App';
import { AppThemeProvider } from './AppThemeProvider';
import { AnnouncerProvider } from './context/AnnouncerContext';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider } from './DateFormatProvider';
import i18n from './i18n/config';

// #3356, real-browser tier: jsdom has no layout, so target size and the
// "bar fits in every locale" claim can only be proved here. Never mock
// matchMedia; the real viewport decides which shell renders.
afterEach(() => {
  cleanup();
  localStorage.clear();
  void i18n.changeLanguage('en');
});

vi.mock('./api/client', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/client')>();
  return { ...actual, apiFetch: vi.fn().mockRejectedValue(new Error('test: network disabled')) };
});

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'alice', is_admin: false }),
  );
});

function renderApp() {
  return render(
    <AppThemeProvider>
      <DateFormatProvider>
        <SnackbarProvider>
          <AnnouncerProvider>
            <App />
          </AnnouncerProvider>
        </SnackbarProvider>
      </DateFormatProvider>
    </AppThemeProvider>,
  );
}

const LOCALES = ['en', 'de', 'es', 'fr', 'it', 'nl'] as const;
const WIDTHS = [375, 600, 1280] as const;

for (const width of WIDTHS) {
  for (const lng of LOCALES) {
    test(`${width}px ${lng}: bar controls and drawer links are >=44px and nothing overflows (#3356)`, async () => {
      await page.viewport(width, 800);
      await i18n.changeLanguage(lng);
      renderApp();

      const banner = screen.getByRole('banner');
      // No horizontal overflow of the bar or the page.
      expect(banner.scrollWidth).toBeLessThanOrEqual(banner.clientWidth);
      expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);

      const targets: HTMLElement[] = Array.from(
        banner.querySelectorAll<HTMLElement>('button, a[href]'),
      ).filter((el) => el.getBoundingClientRect().width > 0);
      if (width < 900) {
        fireEvent.click(screen.getByRole('button', { name: i18n.t('app.openNavigation') }));
        const paper = document.getElementById('mobile-nav-drawer') as HTMLElement;
        targets.push(...Array.from(paper.querySelectorAll<HTMLElement>('a[href]')));
      } else {
        targets.push(
          ...Array.from(
            screen
              .getByRole('navigation', { name: i18n.t('nav.mainLabel') })
              .querySelectorAll<HTMLElement>('a[href]'),
          ),
        );
      }
      expect(targets.length).toBeGreaterThan(3);
      // #3355: the four section labels render, on one line, inside the drawer.
      const labels = Array.from(
        document.querySelectorAll<HTMLElement>('[data-nav-section-label]'),
      ).filter((el) => el.getBoundingClientRect().width > 0);
      expect(labels.map((el) => el.textContent)).toEqual(
        ['sectionDaily', 'sectionExplore', 'sectionPlan', 'sectionManage'].map((k) =>
          i18n.t(`nav.${k}`),
        ),
      );
      for (const el of labels) {
        const lineHeight = Number.parseFloat(getComputedStyle(el).lineHeight);
        expect(el.scrollWidth, el.textContent ?? '').toBeLessThanOrEqual(el.clientWidth);
        expect(el.getBoundingClientRect().height, el.textContent ?? '').toBeLessThan(
          lineHeight * 1.5 + 8,
        );
      }
      for (const el of targets) {
        const r = el.getBoundingClientRect();
        expect(
          r.height,
          `${el.textContent || el.getAttribute('aria-label')}`,
        ).toBeGreaterThanOrEqual(44);
        expect(r.width).toBeGreaterThanOrEqual(44);
      }
    });
  }
}
