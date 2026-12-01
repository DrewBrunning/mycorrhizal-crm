import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import { buildThemeFor } from '../themes';
import { avatarPaletteIndex } from '../utils/avatarPalette';
import ContactAvatar from './ContactAvatar';

afterEach(cleanup);

const renderAvatar = (themeId: string, mode: 'light' | 'dark') =>
  render(
    <ThemeProvider theme={buildThemeFor(themeId, mode)}>
      <ContactAvatar
        data-testid="contact-avatar"
        firstname="Beth"
        lastname="Brunning"
        seed="uid-beth"
      />
    </ThemeProvider>,
  );

test('photo-less avatars show two initials', () => {
  renderAvatar('mycorrhizal', 'light');
  expect(screen.getByTestId('contact-avatar')).toHaveTextContent('BB');
});

test('the fill is deterministic for a contact seed', () => {
  const theme = buildThemeFor('mycorrhizal', 'light');
  const expected = theme.palette.avatar[avatarPaletteIndex('uid-beth')].main;
  renderAvatar('mycorrhizal', 'light');
  expect(screen.getByTestId('contact-avatar')).toHaveStyle({ backgroundColor: expected });
});

test('different themes use their own avatar palettes', () => {
  const index = avatarPaletteIndex('uid-beth');
  const mycorrhizal = buildThemeFor('mycorrhizal', 'light').palette.avatar[index].main;
  const graphite = buildThemeFor('graphite', 'light').palette.avatar[index].main;
  expect(mycorrhizal).not.toBe(graphite);

  renderAvatar('mycorrhizal', 'light');
  expect(screen.getByTestId('contact-avatar')).toHaveStyle({ backgroundColor: mycorrhizal });
  cleanup();
  renderAvatar('graphite', 'light');
  expect(screen.getByTestId('contact-avatar')).toHaveStyle({ backgroundColor: graphite });
});

test('a photo keeps its accessible alt text', () => {
  render(
    <ThemeProvider theme={buildThemeFor('mycorrhizal', 'light')}>
      <ContactAvatar
        data-testid="contact-avatar"
        firstname="Beth"
        lastname="Brunning"
        photo="/photo.jpg"
        alt="Profile picture for Beth"
      />
    </ThemeProvider>,
  );
  expect(screen.getByAltText('Profile picture for Beth')).toHaveAttribute('src', '/photo.jpg');
});

test('a single name prop still yields two initials', () => {
  render(
    <ThemeProvider theme={buildThemeFor('mycorrhizal', 'light')}>
      <ContactAvatar data-testid="contact-avatar" name="Tracy Reuter" />
    </ThemeProvider>,
  );
  expect(screen.getByTestId('contact-avatar')).toHaveTextContent('TR');
});

test('a plain MUI theme falls back to the primary fill', () => {
  const theme = createTheme();
  render(
    <ThemeProvider theme={theme}>
      <ContactAvatar data-testid="contact-avatar" firstname="Beth" lastname="Brunning" />
    </ThemeProvider>,
  );
  expect(screen.getByTestId('contact-avatar')).toHaveStyle({
    backgroundColor: theme.palette.primary.main,
  });
});
