import type { Theme } from '@mui/material/styles';
import { describe, expect, test } from 'vitest';
import { healthBandChipColor, healthBandColor, targetStatusBand } from './healthBand';

const theme = {
  palette: {
    success: { main: 'success-main' },
    warning: { main: 'warning-main' },
    error: { main: 'error-main' },
  },
} as unknown as Theme;

describe('healthBandChipColor / healthBandColor (issue #383, #3468)', () => {
  test.each([
    ['moss', 'success', 'success-main'],
    ['chanterelle', 'warning', 'warning-main'],
    ['russula', 'error', 'error-main'],
  ] as const)('maps %s to the %s chip color and palette entry', (band, chip, color) => {
    expect(healthBandChipColor(band)).toBe(chip);
    expect(healthBandColor(band, theme)).toBe(color);
  });

  test.each([undefined, '', 'unknown'])('maps %j to the default (undefined)', (band) => {
    expect(healthBandChipColor(band)).toBeUndefined();
    expect(healthBandColor(band, theme)).toBeUndefined();
  });
});

describe('targetStatusBand (issue #1797)', () => {
  test.each([
    ['on_track', 'moss'],
    ['drifting', 'chanterelle'],
    ['behind', 'russula'],
  ] as const)('maps %s to %s', (status, band) => {
    expect(targetStatusBand(status)).toBe(band);
  });

  test('maps an unknown status to undefined', () => {
    expect(targetStatusBand('something_else')).toBeUndefined();
  });

  test('maps undefined to undefined', () => {
    expect(targetStatusBand(undefined)).toBeUndefined();
  });
});
