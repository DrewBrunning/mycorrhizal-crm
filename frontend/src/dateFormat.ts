// The date-format preference store and calendar validation, kept React-free
// (issue #4133) because auth.ts -- loaded directly by the Playwright Node
// harness -- initializes the preference from /users/me. DateFormatProvider
// subscribes to this store and re-exports the public names.

import * as safeStorage from './utils/safeStorage';

// The supported date formats. Keys are persisted backend-side as the user's
// `date_format` preference, so they are a stable contract shared with
// backend/models/user.go, backend/controllers/user_controller.go and
// backend/openapi.yaml — if you add a key here, add it in all three (and in
// the reminder-service email formatters in backend/services/reminder_service.go).
export type DateFormat =
  | 'eu' // DD.MM.YYYY
  | 'us' // MM/DD/YYYY
  | 'iso' // YYYY-MM-DD
  | 'ca' // DD/MM/YYYY
  | 'eu-hyphen' // DD-MM-YYYY
  | 'us-mmm' // MMM D, YYYY (en-US, abbreviated month)
  | 'us-mmmm' // MMMM D, YYYY (en-US, full month)
  | 'eu-mmm' // D MMM, YYYY
  | 'eu-mmmm'; // DD MMMM, YYYY

// Frontend enum mirrors of the backend `oneof` validator — keep in sync by
// hand (see /CLAUDE.md frontend trap #4).
const SUPPORTED_DATE_FORMATS: DateFormat[] = [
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

const DATE_FORMAT_STORAGE_KEY = 'dateFormat';

const getStoredFormat = (): DateFormat => {
  if (typeof window === 'undefined') {
    return 'eu';
  }

  const storedValue = safeStorage.getItem(DATE_FORMAT_STORAGE_KEY);
  if (storedValue && SUPPORTED_DATE_FORMATS.includes(storedValue as DateFormat)) {
    return storedValue as DateFormat;
  }

  return 'eu';
};

// The date preference is mirrored into a module-level store (like timeFormat)
// so the plain, non-component formatters (`formatEventWhen`, `formatDateTime`)
// can read it without threading React context through every helper. The
// provider subscribes, so a component that shows the preference still
// re-renders when it changes.
let currentDateFormat: DateFormat = getStoredFormat();
const dateFormatListeners = new Set<() => void>();

/**
 * The current date-format preference (module-level read). Reads storage so a
 * value set by a login/tests is visible without a provider; an unavailable
 * storage falls back to the in-memory value (private mode).
 */
export function getDateFormat(): DateFormat {
  if (typeof window === 'undefined') return currentDateFormat;
  const stored = safeStorage.getItem(DATE_FORMAT_STORAGE_KEY);
  if (stored && SUPPORTED_DATE_FORMATS.includes(stored as DateFormat)) {
    return stored as DateFormat;
  }
  return safeStorage.didLastReadFail() ? currentDateFormat : 'eu';
}

export function subscribeDateFormat(listener: () => void): () => void {
  dateFormatListeners.add(listener);
  return () => {
    dateFormatListeners.delete(listener);
  };
}

/** Apply a preference, persist it, and notify subscribers. */
export function setDateFormatPreference(dateFormat: DateFormat): void {
  if (!SUPPORTED_DATE_FORMATS.includes(dateFormat)) return;
  currentDateFormat = dateFormat;
  if (typeof window !== 'undefined') {
    safeStorage.setItem(DATE_FORMAT_STORAGE_KEY, dateFormat);
  }
  for (const listener of dateFormatListeners) listener();
}

// Initialize date format from backend value (called on login)
export function initializeDateFormatFromBackend(dateFormat: string | undefined): void {
  if (dateFormat && SUPPORTED_DATE_FORMATS.includes(dateFormat as DateFormat)) {
    setDateFormatPreference(dateFormat as DateFormat);
  }
}

const FULL_ISO_DATE = /^\d{4}-\d{2}-\d{2}$/;

/** True for a real calendar day (rejects 31 February), in a 4-digit year. */
export function isRealCalendarDay(iso: string): boolean {
  if (!FULL_ISO_DATE.test(iso)) return false;
  const [year, month, day] = iso.split('-').map(Number);
  const date = new Date(0);
  // setUTCFullYear avoids the legacy 0-99 => 1900-1999 mapping of `new Date`.
  date.setUTCFullYear(year, month - 1, day);
  return date.getUTCMonth() === month - 1 && date.getUTCDate() === day;
}
