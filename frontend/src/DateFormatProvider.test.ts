import { act, cleanup, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import {
  autoFormatBirthdayInputWithFormat,
  calculateAgeFromBirthday,
  type DateFormat,
  DateFormatProvider,
  formatBirthdayForInputWithFormat,
  formatBirthdayWithFormat,
  formatDateWithFormat,
  formatMonthDay,
  getDateFormat,
  initializeDateFormatFromBackend,
  parseDateInputWithFormat,
  setDateFormatPreference,
  subscribeDateFormat,
  useDateFormat,
} from './DateFormatProvider';
// The provider resolves its date masks through i18next now (#2536), so this
// hook test needs the app's i18n instance registered before it renders.
import i18n from './i18n/config';
import { useTimeZone } from './testSupport/timeZone';

// Auto-cleanup is off (no vitest globals). A provider left mounted can have a
// render still queued when a later test stubs `window` away, or when the jsdom
// environment is torn down ("window is not defined").
afterEach(() => {
  cleanup();
});

describe('formatDateWithFormat', () => {
  test('formats ISO dates in EU and US styles', () => {
    expect(formatDateWithFormat('2026-06-11', 'eu')).toBe('11.06.2026');
    expect(formatDateWithFormat('2026-06-11', 'us')).toBe('06/11/2026');
    expect(formatDateWithFormat('2026-06-11', 'iso')).toBe('2026-06-11');
  });

  test('formats in the built-out numeric formats', () => {
    expect(formatDateWithFormat('2026-06-11', 'ca')).toBe('11/06/2026');
    expect(formatDateWithFormat('2026-06-11', 'eu-hyphen')).toBe('11-06-2026');
  });

  test('formats in the month-name formats', () => {
    expect(formatDateWithFormat('2026-06-11', 'us-mmm')).toBe('Jun 11, 2026');
    expect(formatDateWithFormat('2026-06-11', 'us-mmmm')).toBe('June 11, 2026');
    expect(formatDateWithFormat('2026-06-11', 'eu-mmm')).toBe('11 Jun, 2026');
    expect(formatDateWithFormat('2026-06-11', 'eu-mmmm')).toBe('11 June, 2026');
  });

  test('returns empty string for empty input', () => {
    expect(formatDateWithFormat('', 'eu')).toBe('');
  });

  test('returns unparseable input unchanged', () => {
    expect(formatDateWithFormat('not-a-date', 'eu')).toBe('not-a-date');
  });

  test('formats a year-less date-only string (--MM-DD)', () => {
    expect(formatDateWithFormat('--06-11', 'iso')).toBe('06-11');
    expect(formatDateWithFormat('--06-11', 'eu')).toBe('11.06.');
  });
});

// Issue #2920 item 3: a year-less month/day is display text, not a numeric
// date. Intl owns the order and punctuation, so these must not all read like
// English "March 3". The five supported UI languages are the table.
describe('formatMonthDay (#2920)', () => {
  const LOCALES: Array<[string, string]> = [
    ['en', 'March 3'],
    ['de', '3. März'],
    ['fr', '3 mars'],
    ['es', '3 de marzo'],
    ['it', '3 marzo'],
  ];

  test.each(LOCALES)('%s renders the locale order and month name', (locale, expected) => {
    expect(formatMonthDay(3, 3, locale)).toBe(expected);
  });

  test('uses the full month name and a non-padded day', () => {
    expect(formatMonthDay(1, 1, 'en')).toBe('January 1');
    expect(formatMonthDay(12, 25, 'de')).toBe('25. Dezember');
    expect(formatMonthDay(1, 1, 'fr')).toBe('1 janvier');
  });

  test('anchors the date in UTC so the calendar day never shifts', () => {
    // 2000-01-01 UTC is still 1 January west of UTC, and 2000-12-31 UTC is
    // still 31 December east of it. A local-zone Date would roll either one
    // to the neighbouring day.
    expect(formatMonthDay(1, 1, 'en')).toBe('January 1');
    expect(formatMonthDay(12, 31, 'en')).toBe('December 31');
  });
});

// Issue #962: timestamps (as opposed to date-only YYYY-MM-DD strings) must
// render in the *local* zone, matching the rest of the app's `toLocaleString()`
// calls. The old implementation read UTC getters unconditionally, so a
// timestamp near local midnight rendered on the wrong day for any non-UTC
// user. useTimeZone simulates the zone on Date's local getters (runtime TZ
// mutation is ignored in worker threads -- see testSupport/timeZone.ts and
// issue #1843), so these are still real timezone regressions.
describe('formatDateWithFormat with timestamps (#962)', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  test('renders a timestamp on its local date for a negative UTC offset', () => {
    useTimeZone('America/Bogota'); // UTC-05:00, no DST
    // 20:00 local on the 11th is 01:00 UTC on the 12th. The UTC-getter bug
    // rendered this one day ahead of the user's actual local date.
    expect(formatDateWithFormat('2026-06-11T20:00:00-05:00', 'iso')).toBe('2026-06-11');
  });

  test('renders a timestamp on its local date for a positive UTC offset', () => {
    useTimeZone('Pacific/Auckland'); // NZST is UTC+12 in June (southern winter, no DST)
    // 01:00 local on the 12th is 13:00 UTC on the 11th. The UTC-getter bug
    // rendered this one day behind the user's actual local date.
    expect(formatDateWithFormat('2026-06-12T01:00:00+12:00', 'iso')).toBe('2026-06-12');
  });

  test('date-only strings stay timezone-independent', () => {
    useTimeZone('Pacific/Kiritimati'); // UTC+14, furthest-ahead extreme
    expect(formatDateWithFormat('2026-06-11', 'iso')).toBe('2026-06-11');
    vi.restoreAllMocks();
    useTimeZone('Etc/GMT+12'); // UTC-12, furthest-behind extreme
    expect(formatDateWithFormat('2026-06-11', 'iso')).toBe('2026-06-11');
  });
});

describe('formatBirthdayWithFormat', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 5, 11)); // 2026-06-11
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  test('formats full birthdays in EU and US styles', () => {
    expect(formatBirthdayWithFormat('1990-04-30', 'eu')).toBe('30.04.1990');
    expect(formatBirthdayWithFormat('1990-04-30', 'us')).toBe('04/30/1990');
    expect(formatBirthdayWithFormat('1990-04-30', 'iso')).toBe('1990-04-30');
  });

  test('formats full birthdays in the built-out numeric formats', () => {
    expect(formatBirthdayWithFormat('1990-04-30', 'ca')).toBe('30/04/1990');
    expect(formatBirthdayWithFormat('1990-04-30', 'eu-hyphen')).toBe('30-04-1990');
  });

  test('formats full birthdays in the month-name formats', () => {
    expect(formatBirthdayWithFormat('1990-04-30', 'us-mmm')).toBe('Apr 30, 1990');
    expect(formatBirthdayWithFormat('1990-04-30', 'us-mmmm')).toBe('April 30, 1990');
    expect(formatBirthdayWithFormat('1990-04-30', 'eu-mmm')).toBe('30 Apr, 1990');
    expect(formatBirthdayWithFormat('1990-04-30', 'eu-mmmm')).toBe('30 April, 1990');
  });

  test('formats year-less birthdays', () => {
    expect(formatBirthdayWithFormat('--04-30', 'eu')).toBe('30.04.');
    expect(formatBirthdayWithFormat('--04-30', 'us')).toBe('04/30');
    expect(formatBirthdayWithFormat('--04-30', 'iso')).toBe('04-30');
    expect(formatBirthdayWithFormat('--04-30', 'ca')).toBe('30/04');
    expect(formatBirthdayWithFormat('--04-30', 'eu-hyphen')).toBe('30-04');
    expect(formatBirthdayWithFormat('--04-30', 'us-mmm')).toBe('Apr 30');
    expect(formatBirthdayWithFormat('--04-30', 'us-mmmm')).toBe('April 30');
    expect(formatBirthdayWithFormat('--04-30', 'eu-mmm')).toBe('30 Apr');
    expect(formatBirthdayWithFormat('--04-30', 'eu-mmmm')).toBe('30 April');
  });

  test('appends the age when requested', () => {
    expect(formatBirthdayWithFormat('1990-04-30', 'eu', true)).toBe('30.04.1990 (36)');
    expect(formatBirthdayWithFormat('1990-04-30', 'us', true)).toBe('04/30/1990 (36)');
    expect(formatBirthdayWithFormat('1990-04-30', 'iso', true)).toBe('1990-04-30 (36)');
    expect(formatBirthdayWithFormat('1990-04-30', 'us-mmm', true)).toBe('Apr 30, 1990 (36)');
  });

  test('age accounts for a birthday later in the year', () => {
    expect(formatBirthdayWithFormat('1990-12-31', 'eu', true)).toBe('31.12.1990 (35)');
    expect(formatBirthdayWithFormat('1990-12-31', 'us', true)).toBe('12/31/1990 (35)');
    expect(formatBirthdayWithFormat('1990-12-31', 'iso', true)).toBe('1990-12-31 (35)');
  });

  test('returns unrecognized values unchanged', () => {
    expect(formatBirthdayWithFormat('whenever', 'eu')).toBe('whenever');
  });
});

describe('calculateAgeFromBirthday', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 5, 11)); // 2026-06-11
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  test('calculates age for a past birthday this year', () => {
    expect(calculateAgeFromBirthday('1990-04-30')).toBe(36);
  });

  test('calculates age for an upcoming birthday this year', () => {
    expect(calculateAgeFromBirthday('1990-12-31')).toBe(35);
  });

  test('returns null for year-less and invalid birthdays', () => {
    expect(calculateAgeFromBirthday('--04-30')).toBeNull();
    expect(calculateAgeFromBirthday('')).toBeNull();
    expect(calculateAgeFromBirthday('30.04.1990')).toBeNull();
  });

  test('returns null for future birth years', () => {
    expect(calculateAgeFromBirthday('2030-01-01')).toBeNull();
  });
});

describe('formatBirthdayForInputWithFormat', () => {
  test('converts ISO birthdays to the editable display format', () => {
    expect(formatBirthdayForInputWithFormat('1990-04-30', 'eu')).toBe('30.04.1990');
    expect(formatBirthdayForInputWithFormat('1990-04-30', 'us')).toBe('04/30/1990');
    expect(formatBirthdayForInputWithFormat('1990-04-30', 'iso')).toBe('1990-04-30');
    expect(formatBirthdayForInputWithFormat('--04-30', 'eu')).toBe('30.04.');
    expect(formatBirthdayForInputWithFormat('--04-30', 'us')).toBe('04/30');
    expect(formatBirthdayForInputWithFormat('--04-30', 'iso')).toBe('04-30');
  });

  test('converts ISO birthdays in the built-out numeric formats', () => {
    expect(formatBirthdayForInputWithFormat('1990-04-30', 'ca')).toBe('30/04/1990');
    expect(formatBirthdayForInputWithFormat('1990-04-30', 'eu-hyphen')).toBe('30-04-1990');
    expect(formatBirthdayForInputWithFormat('--04-30', 'ca')).toBe('30/04');
    expect(formatBirthdayForInputWithFormat('--04-30', 'eu-hyphen')).toBe('30-04');
  });

  test('month-name formats keep the numeric input form', () => {
    // Input stays digit-driven (see parseDateInputWithFormat); the pretty
    // month-name rendering is the read display, not the edit field.
    expect(formatBirthdayForInputWithFormat('1990-04-30', 'us-mmm')).toBe('04/30/1990');
    expect(formatBirthdayForInputWithFormat('1990-04-30', 'us-mmmm')).toBe('04/30/1990');
    expect(formatBirthdayForInputWithFormat('1990-04-30', 'eu-mmm')).toBe('30.04.1990');
    expect(formatBirthdayForInputWithFormat('1990-04-30', 'eu-mmmm')).toBe('30.04.1990');
    expect(formatBirthdayForInputWithFormat('--04-30', 'us-mmm')).toBe('04/30');
    expect(formatBirthdayForInputWithFormat('--04-30', 'eu-mmm')).toBe('30.04.');
  });

  test('returns empty and unrecognized input unchanged', () => {
    expect(formatBirthdayForInputWithFormat('', 'eu')).toBe('');
    expect(formatBirthdayForInputWithFormat('whenever', 'eu')).toBe('whenever');
  });
});

describe('parseDateInputWithFormat', () => {
  test('parses EU full dates and pads day/month', () => {
    expect(parseDateInputWithFormat('30.04.1990', 'eu')).toBe('1990-04-30');
    expect(parseDateInputWithFormat('1.4.1990', 'eu')).toBe('1990-04-01');
  });

  test('parses EU year-less dates with and without trailing dot', () => {
    expect(parseDateInputWithFormat('30.04.', 'eu')).toBe('--04-30');
    expect(parseDateInputWithFormat('30.04', 'eu')).toBe('--04-30');
  });

  test('parses US full and year-less dates', () => {
    expect(parseDateInputWithFormat('04/30/1990', 'us')).toBe('1990-04-30');
    expect(parseDateInputWithFormat('04/30', 'us')).toBe('--04-30');
  });

  test('parses the built-out numeric formats', () => {
    expect(parseDateInputWithFormat('30/04/1990', 'ca')).toBe('1990-04-30');
    expect(parseDateInputWithFormat('30/04', 'ca')).toBe('--04-30');
    expect(parseDateInputWithFormat('30-04-1990', 'eu-hyphen')).toBe('1990-04-30');
    expect(parseDateInputWithFormat('30-04', 'eu-hyphen')).toBe('--04-30');
  });

  test('month-name formats parse their numeric input form', () => {
    expect(parseDateInputWithFormat('04/30/1990', 'us-mmm')).toBe('1990-04-30');
    expect(parseDateInputWithFormat('04/30', 'us-mmm')).toBe('--04-30');
    expect(parseDateInputWithFormat('30.04.1990', 'eu-mmm')).toBe('1990-04-30');
    expect(parseDateInputWithFormat('30.04.', 'eu-mmm')).toBe('--04-30');
  });

  test('accepts ISO input directly regardless of format', () => {
    expect(parseDateInputWithFormat('1990-04-30', 'eu')).toBe('1990-04-30');
    expect(parseDateInputWithFormat('--04-30', 'us')).toBe('--04-30');
    expect(parseDateInputWithFormat('1990-04-30', 'us-mmm')).toBe('1990-04-30');
  });

  test('returns empty string for empty input', () => {
    expect(parseDateInputWithFormat('', 'eu')).toBe('');
    expect(parseDateInputWithFormat('   ', 'eu')).toBe('');
  });

  test('rejects out-of-range and malformed input', () => {
    expect(parseDateInputWithFormat('32.01.1990', 'eu')).toBeNull();
    expect(parseDateInputWithFormat('30.13.1990', 'eu')).toBeNull();
    expect(parseDateInputWithFormat('13/30/1990', 'us')).toBeNull();
    expect(parseDateInputWithFormat('13/31/1990', 'us')).toBeNull();
    expect(parseDateInputWithFormat('1990-13-31', 'iso')).toBeNull();
    expect(parseDateInputWithFormat('hello', 'eu')).toBeNull();
    // Wrong separator for the active format
    expect(parseDateInputWithFormat('04/30/1990', 'eu')).toBeNull();
    expect(parseDateInputWithFormat('30/04/1990', 'eu-hyphen')).toBeNull();
  });

  // Issue #4134: month length and leap years must be real calendar checks.
  test.each([
    ['eu', '31.02.2026'],
    ['eu', '29.02.2025'],
    ['eu', '31.04.2026'],
    ['us', '02/31/2026'],
    ['us', '02/29/2025'],
    ['us', '04/31/2026'],
    ['ca', '31/02/2026'],
    ['eu-hyphen', '31-02-2026'],
  ] as Array<[DateFormat, string]>)('rejects impossible date %s in %s', (format, input) => {
    expect(parseDateInputWithFormat(input, format)).toBeNull();
  });

  test.each([
    ['eu', '29.02.2024'],
    ['us', '02/29/2024'],
    ['ca', '29/02/2024'],
    ['eu-hyphen', '29-02-2024'],
  ] as Array<[DateFormat, string]>)('accepts leap day %s in %s', (format, input) => {
    expect(parseDateInputWithFormat(input, format)).toBe('2024-02-29');
  });

  test.each(['eu', 'us', 'iso', 'ca', 'eu-hyphen', 'us-mmm', 'eu-mmm'] as DateFormat[])(
    'rejects impossible direct ISO date regardless of active format (%s)',
    (format) => {
      expect(parseDateInputWithFormat('2026-02-31', format)).toBeNull();
      expect(parseDateInputWithFormat('2026-04-31', format)).toBeNull();
      expect(parseDateInputWithFormat('--02-29', format)).toBe('--02-29');
      expect(parseDateInputWithFormat('--02-30', format)).toBeNull();
    },
  );

  test('year-less dates use a leap year so 29.02. stays valid but 30.02. does not', () => {
    expect(parseDateInputWithFormat('29.02.', 'eu')).toBe('--02-29');
    expect(parseDateInputWithFormat('30.02.', 'eu')).toBeNull();
    expect(parseDateInputWithFormat('02/29', 'us')).toBe('--02-29');
    expect(parseDateInputWithFormat('02/30', 'us')).toBeNull();
    expect(parseDateInputWithFormat('29/02', 'ca')).toBe('--02-29');
    expect(parseDateInputWithFormat('30/02', 'ca')).toBeNull();
    expect(parseDateInputWithFormat('29-02', 'eu-hyphen')).toBe('--02-29');
    expect(parseDateInputWithFormat('30-02', 'eu-hyphen')).toBeNull();
  });
});

describe('autoFormatBirthdayInputWithFormat', () => {
  test('inserts separators while typing in EU format', () => {
    expect(autoFormatBirthdayInputWithFormat('3', '', 'eu')).toBe('3');
    expect(autoFormatBirthdayInputWithFormat('30', '3', 'eu')).toBe('30');
    expect(autoFormatBirthdayInputWithFormat('304', '30', 'eu')).toBe('30.4');
    expect(autoFormatBirthdayInputWithFormat('30.41', '30.4', 'eu')).toBe('30.41');
    expect(autoFormatBirthdayInputWithFormat('30.411', '30.41', 'eu')).toBe('30.41.1');
  });

  test('uses slashes in US format', () => {
    expect(autoFormatBirthdayInputWithFormat('043', '04', 'us')).toBe('04/3');
  });

  test('uses slashes in the Canada day-first format', () => {
    expect(autoFormatBirthdayInputWithFormat('043', '04', 'ca')).toBe('04/3');
    expect(autoFormatBirthdayInputWithFormat('04301', '0430', 'ca')).toBe('04/30/1');
  });

  test('uses hyphens in the European hyphenated format', () => {
    expect(autoFormatBirthdayInputWithFormat('043', '04', 'eu-hyphen')).toBe('04-3');
    expect(autoFormatBirthdayInputWithFormat('04301', '0430', 'eu-hyphen')).toBe('04-30-1');
  });

  test('month-name formats auto-format with their numeric separator', () => {
    expect(autoFormatBirthdayInputWithFormat('043', '04', 'us-mmm')).toBe('04/3');
    expect(autoFormatBirthdayInputWithFormat('043', '04', 'eu-mmm')).toBe('04.3');
  });

  test('strips a trailing separator after deleting a digit', () => {
    expect(autoFormatBirthdayInputWithFormat('30.', '30.4', 'eu')).toBe('30');
  });

  test('keeps a manually typed separator at a boundary', () => {
    expect(autoFormatBirthdayInputWithFormat('30.', '30', 'eu')).toBe('30.');
  });

  test('leaves an ISO year untouched while it is being typed', () => {
    expect(autoFormatBirthdayInputWithFormat('1', '', 'iso')).toBe('1');
    expect(autoFormatBirthdayInputWithFormat('19', '1', 'iso')).toBe('19');
    expect(autoFormatBirthdayInputWithFormat('199', '19', 'iso')).toBe('199');
    expect(autoFormatBirthdayInputWithFormat('1990', '199', 'iso')).toBe('1990');
    expect(autoFormatBirthdayInputWithFormat('19900', '1990', 'iso')).toBe('1990-0');
    expect(autoFormatBirthdayInputWithFormat('1990-04', '1990-0', 'iso')).toBe('1990-04');
    expect(autoFormatBirthdayInputWithFormat('1990-043', '1990-04', 'iso')).toBe('1990-04-3');
    expect(autoFormatBirthdayInputWithFormat('1990-04-30', '1990-04-3', 'iso')).toBe('1990-04-30');
  });

  test('preserves manually typed ISO separators, including year-less MM-DD', () => {
    expect(autoFormatBirthdayInputWithFormat('04-', '04', 'iso')).toBe('04-');
    expect(autoFormatBirthdayInputWithFormat('04-3', '04-', 'iso')).toBe('04-3');
    expect(autoFormatBirthdayInputWithFormat('04-30', '04-3', 'iso')).toBe('04-30');
    expect(autoFormatBirthdayInputWithFormat('1990-', '1990', 'iso')).toBe('1990-');
    expect(autoFormatBirthdayInputWithFormat('1990-04-', '1990-04', 'iso')).toBe('1990-04-');
  });

  test('strips a trailing ISO separator after deleting a digit', () => {
    expect(autoFormatBirthdayInputWithFormat('1990-', '1990-0', 'iso')).toBe('1990');
  });
});

describe('the module-level date preference', () => {
  afterEach(() => {
    window.localStorage.clear();
    setDateFormatPreference('eu');
  });

  test('persists a valid value and notifies subscribers', () => {
    const listener = vi.fn();
    const unsubscribe = subscribeDateFormat(listener);
    setDateFormatPreference('us');
    expect(getDateFormat()).toBe('us');
    expect(window.localStorage.getItem('dateFormat')).toBe('us');
    expect(listener).toHaveBeenCalledTimes(1);

    setDateFormatPreference('us');
    expect(listener).toHaveBeenCalledTimes(2);

    unsubscribe();
    setDateFormatPreference('iso');
    expect(listener).toHaveBeenCalledTimes(2);
  });

  test('ignores a value outside the enum', () => {
    setDateFormatPreference('us');
    setDateFormatPreference('bogus' as never);
    expect(getDateFormat()).toBe('us');
  });

  test('initializes from a backend value only when it is supported', () => {
    initializeDateFormatFromBackend('ca');
    expect(getDateFormat()).toBe('ca');
    initializeDateFormatFromBackend('bogus');
    initializeDateFormatFromBackend(undefined);
    expect(getDateFormat()).toBe('ca');
  });

  test('reads storage, defaults to eu when absent, and survives a storage read failure', () => {
    window.localStorage.setItem('dateFormat', 'ca');
    expect(getDateFormat()).toBe('ca');

    window.localStorage.removeItem('dateFormat');
    expect(getDateFormat()).toBe('eu');

    setDateFormatPreference('iso');
    const getItem = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('storage unavailable');
    });
    try {
      expect(getDateFormat()).toBe('iso');
    } finally {
      getItem.mockRestore();
    }
  });

  test('applies a changed preference for the session when storage writes throw', () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('storage unavailable');
    });
    try {
      setDateFormatPreference('us');
      expect(getDateFormat()).toBe('us');
    } finally {
      setItem.mockRestore();
    }
  });

  test('the provider follows a module-level change and exposes its setter', () => {
    const { result } = renderHook(() => useDateFormat(), { wrapper: DateFormatProvider });
    act(() => setDateFormatPreference('us'));
    expect(result.current.dateFormat).toBe('us');
    expect(result.current.formatDate('2026-01-15')).toBe('01/15/2026');

    act(() => result.current.setDateFormat('iso'));
    expect(getDateFormat()).toBe('iso');
    expect(result.current.formatDate('2026-01-15')).toBe('2026-01-15');
  });
});

// #2536: both placeholder getters switch on the format preference, and the
// mask letters are language, not format (a German UI shows TT.MM.JJJJ for the
// same `eu` preference). Existing tests only ever exercised the default `eu`
// branches, so the pseudo-locale work's `iso`/`ca`/`eu-hyphen`/`us` branches
// landed uncovered -- exactly what codecov's frontend patch gate flagged.
describe('date placeholders (#2536)', () => {
  afterEach(async () => {
    window.localStorage.clear();
    setDateFormatPreference('eu');
    await i18n.changeLanguage('en');
  });

  const MASKS: Array<[DateFormat, string]> = [
    ['eu', 'DD.MM.YYYY'],
    ['eu-mmm', 'DD.MM.YYYY'],
    ['eu-mmmm', 'DD.MM.YYYY'],
    ['us', 'MM/DD/YYYY'],
    ['us-mmm', 'MM/DD/YYYY'],
    ['us-mmmm', 'MM/DD/YYYY'],
    ['iso', 'YYYY-MM-DD'],
    ['ca', 'DD/MM/YYYY'],
    ['eu-hyphen', 'DD-MM-YYYY'],
  ];

  test.each(MASKS)('%s is both the birthday and the date placeholder', (format, mask) => {
    const { result } = renderHook(() => useDateFormat(), { wrapper: DateFormatProvider });
    act(() => result.current.setDateFormat(format));

    expect(result.current.getBirthdayPlaceholder()).toBe(mask);
    expect(result.current.getDatePlaceholder()).toBe(mask);
  });

  test('the mask letters follow the UI language, not the format', async () => {
    await i18n.changeLanguage('de');
    const { result } = renderHook(() => useDateFormat(), { wrapper: DateFormatProvider });

    act(() => result.current.setDateFormat('eu'));
    expect(result.current.getBirthdayPlaceholder()).toBe('TT.MM.JJJJ');

    act(() => result.current.setDateFormat('ca'));
    expect(result.current.getBirthdayPlaceholder()).toBe('TT/MM/JJJJ');
    expect(result.current.getDatePlaceholder()).toBe('TT/MM/JJJJ');
  });
});

describe('date format module import', () => {
  test('reads a valid stored preference at module import', async () => {
    vi.resetModules();
    window.localStorage.setItem('dateFormat', 'us');
    try {
      const mod = await import('./dateFormat');
      expect(mod.getDateFormat()).toBe('us');
    } finally {
      window.localStorage.removeItem('dateFormat');
      vi.resetModules();
    }
  });

  test('falls back to eu without a window', async () => {
    vi.resetModules();
    vi.stubGlobal('window', undefined);
    try {
      const mod = await import('./dateFormat');
      expect(mod.getDateFormat()).toBe('eu');
      expect(() => mod.setDateFormatPreference('us')).not.toThrow();
      expect(mod.getDateFormat()).toBe('us');
    } finally {
      vi.unstubAllGlobals();
      vi.resetModules();
    }
  });
});

describe('blocked storage at module import (#4135)', () => {
  test('importing the date module falls back to eu instead of throwing', async () => {
    vi.resetModules();
    const getItem = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('blocked', 'SecurityError');
    });
    try {
      const mod = await import('./DateFormatProvider');
      expect(mod.getDateFormat()).toBe('eu');
    } finally {
      getItem.mockRestore();
      vi.resetModules();
    }
  });
});
