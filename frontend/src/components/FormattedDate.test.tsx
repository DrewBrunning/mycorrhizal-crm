import { cleanup, render } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import '../i18n/config';
import {
  type DateFormat,
  DateFormatProvider,
  formatDateWithFormat,
  setDateFormatPreference,
} from '../DateFormatProvider';
import FormattedDate from './FormattedDate';

// Issue #3235: every rendered date carries a machine-readable ISO value in
// <time dateTime>, independent of the user's Date format preference.

const DATE_FORMATS: DateFormat[] = [
  'eu',
  'us',
  'iso',
  'ca',
  'eu-hyphen',
  'us-mmm',
  'us-mmmm',
  'eu-mmm',
  'eu-mmmm',
];

afterEach(() => {
  cleanup();
  window.localStorage.clear();
});

function renderDate(format: DateFormat, value: string, endValue?: string, text?: string) {
  setDateFormatPreference(format);
  return render(
    <DateFormatProvider>
      <FormattedDate value={value} endValue={endValue}>
        {text}
      </FormattedDate>
    </DateFormatProvider>,
  );
}

test.each(DATE_FORMATS)(
  'a calendar date renders ISO date-only and the %s display text',
  (format) => {
    const { container } = renderDate(format, '2026-09-21');
    const time = container.querySelector('time');
    expect(time).toHaveAttribute('dateTime', '2026-09-21');
    expect(time?.textContent).toBe(formatDateWithFormat('2026-09-21', format));
  },
);

test('a timestamp renders its full ISO 8601 value and the local display text', () => {
  const value = '2026-09-21T18:30:00Z';
  const { container } = renderDate('eu', value);
  const time = container.querySelector('time');
  expect(time).toHaveAttribute('dateTime', '2026-09-21T18:30:00.000Z');
  expect(time?.textContent).toBe(formatDateWithFormat(value, 'eu'));
});

test('a year-less birthday keeps its reduced-precision ISO value', () => {
  const { container } = renderDate('eu', '--04-30');
  const time = container.querySelector('time');
  expect(time).toHaveAttribute('dateTime', '--04-30');
  expect(time?.textContent).toBe(formatDateWithFormat('--04-30', 'eu'));
});

test('a range renders as an ISO 8601 interval', () => {
  const { container } = renderDate('eu', '2026-05-12', '2026-05-15', '12–15 May, 2026');
  const time = container.querySelector('time');
  expect(time).toHaveAttribute('dateTime', '2026-05-12/2026-05-15');
  expect(time?.textContent).toBe('12–15 May, 2026');
});
