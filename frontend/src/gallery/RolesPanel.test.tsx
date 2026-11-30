import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { AppThemeProvider } from '../AppThemeProvider';
import RolesPanel from './RolesPanel';

// The shipped themes all pass their tier, so the failing verdict is only reachable
// with a pair the checker rejects. Mock the maths, not the component under test.
vi.mock('./contrast', () => ({
  contrastRows: () => [
    { pair: 'text.primary on background.default', ratio: 2.1, required: '>= 7', pass: false },
    { pair: 'focus.ring on background.default', ratio: 3.2, required: '>= 3', pass: true },
  ],
}));

afterEach(cleanup);

test('the roles panel reports failing pairs and their tier verdict', () => {
  render(
    <AppThemeProvider>
      <RolesPanel themeId="mycorrhizal" mode="light" />
    </AppThemeProvider>,
  );
  expect(screen.getByTestId('gallery-roles-verdict')).toHaveTextContent('1 pair(s) fail');
  expect(screen.getByText('fail')).toBeInTheDocument();
  expect(screen.getByText('pass')).toBeInTheDocument();
});
