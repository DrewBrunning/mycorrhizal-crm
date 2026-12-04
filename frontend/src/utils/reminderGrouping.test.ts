import { expect, test } from 'vitest';
import { groupReminders, relativeReminderDate } from './reminderGrouping';

const NOW = new Date(2026, 7, 10, 12, 0, 0); // 2026-08-10 local noon

test.each([
  ['2026-08-09T00:00:00Z', 'yesterday'],
  ['2026-08-07T00:00:00Z', '3 days ago'],
  ['2026-08-10T00:00:00Z', 'today'],
  ['2026-08-11T00:00:00Z', 'tomorrow'],
  ['2026-08-23T00:00:00Z', 'in 13 days'],
  ['2026-08-24T00:00:00Z', 'in 2 weeks'],
  ['2026-07-10T00:00:00Z', '4 weeks ago'],
  ['2026-10-08T00:00:00Z', 'in 8 weeks'],
  ['2026-10-09T00:00:00Z', 'in 2 months'],
  ['2026-02-10T00:00:00Z', '6 months ago'],
])('relative date %s -> %s (en)', (iso, expected) => {
  expect(relativeReminderDate(iso, 'en', NOW)).toBe(expected);
});

test('relative date is localized', () => {
  expect(relativeReminderDate('2026-08-07T00:00:00Z', 'de', NOW)).toBe('vor 3 Tagen');
  expect(relativeReminderDate('2026-08-24T00:00:00Z', 'de', NOW)).toBe('in 2 Wochen');
});

test('groupReminders splits overdue from upcoming, due today is upcoming, order kept', () => {
  const rows = [
    { id: 1, remind_at: '2026-08-01T00:00:00Z' },
    { id: 2, remind_at: '2026-08-09T00:00:00Z' },
    { id: 3, remind_at: '2026-08-10T00:00:00Z' },
    { id: 4, remind_at: '2026-09-01T00:00:00Z' },
  ];
  const { overdue, upcoming } = groupReminders(rows, NOW);
  expect(overdue.map((r) => r.id)).toEqual([1, 2]);
  expect(upcoming.map((r) => r.id)).toEqual([3, 4]);
});
