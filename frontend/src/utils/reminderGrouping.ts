import { calendarDateOnly, isBeforeLocalToday, localISODate } from './localDate';

const DAY_MS = 86_400_000;
const DATE_ONLY = /^\d{4}-\d{2}-\d{2}$/;

function utcDay(iso: string): number {
  const [y, m, d] = iso.split('-').map(Number);
  return Date.UTC(y, m - 1, d);
}

/**
 * Signed whole calendar days from the viewer's local today to a reminder's
 * `remind_at` (negative = past). Compares calendar digits, so a daylight-saving
 * day cannot shift it (same approach as `localDaysUntil`, which clamps at 0).
 */
function signedDaysFromToday(value: string, now: Date): number {
  const day = calendarDateOnly(value);
  const iso = DATE_ONLY.test(day) ? day : localISODate(new Date(value));
  return Math.round((utcDay(iso) - utcDay(localISODate(now))) / DAY_MS);
}

/**
 * "3 days ago" / "in 4 weeks" for a reminder date. Days below 14, weeks below
 * 60, otherwise months. Mirrored by Android's `relativeReminderParts`; keep the
 * thresholds in step (#3253, #3256).
 */
export function relativeReminderDate(
  remindAt: string,
  locale: string,
  now: Date = new Date(),
): string {
  const days = signedDaysFromToday(remindAt, now);
  const abs = Math.abs(days);
  const rtf = new Intl.RelativeTimeFormat(locale, { numeric: 'auto' });
  if (abs < 14) return rtf.format(days, 'day');
  if (abs < 60) return rtf.format(Math.trunc(days / 7), 'week');
  return rtf.format(Math.trunc(days / 30), 'month');
}

/** Splits reminders into overdue (before local today) and upcoming (today onward), keeping order. */
export function groupReminders<T extends { remind_at: string }>(
  reminders: T[],
  now: Date = new Date(),
): { overdue: T[]; upcoming: T[] } {
  const overdue: T[] = [];
  const upcoming: T[] = [];
  for (const r of reminders) {
    (isBeforeLocalToday(r.remind_at, now) ? overdue : upcoming).push(r);
  }
  return { overdue, upcoming };
}
