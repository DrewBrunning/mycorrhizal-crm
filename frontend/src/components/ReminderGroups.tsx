import type { ChipProps, SxProps, Theme } from '@mui/material';
import { Box, Chip, Stack, Tooltip, Typography } from '@mui/material';
import type { ReactNode } from 'react';
import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import { useDateFormat } from '../DateFormatProvider';
import { calendarDateOnly, isBeforeLocalToday } from '../utils/localDate';
import { groupReminders, relativeReminderDate } from '../utils/reminderGrouping';
import FormattedDate from './FormattedDate';

interface ReminderGroupsProps<T extends { ID: number; remind_at: string }> {
  reminders: T[];
  renderItem: (reminder: T) => ReactNode;
  spacing?: number;
  /** Rendered after the last group, inside the same stack (e.g. a truncation note). */
  footer?: ReactNode;
}

/**
 * Overdue / Upcoming sections for a reminder list (#3253). An empty group
 * renders no heading; order within a group is the caller's order. A reminder
 * due today is Upcoming.
 */
export function ReminderGroups<T extends { ID: number; remind_at: string }>({
  reminders,
  renderItem,
  spacing = 1.5,
  footer,
}: ReminderGroupsProps<T>) {
  const { t } = useTranslation();
  const id = useId();
  const { overdue, upcoming } = groupReminders(reminders);
  const groups = [
    { key: 'overdue', label: t('reminders.groupOverdue'), items: overdue },
    { key: 'upcoming', label: t('reminders.groupUpcoming'), items: upcoming },
  ].filter((g) => g.items.length > 0);

  return (
    <Stack spacing={2}>
      {groups.map((g) => (
        <Box key={g.key} component="section" aria-labelledby={`${id}-${g.key}`}>
          <Typography
            id={`${id}-${g.key}`}
            variant="overline"
            component="h3"
            sx={{ display: 'block', color: 'text.secondary', mb: 0.5 }}
          >
            {g.label}
          </Typography>
          <Stack spacing={spacing}>{g.items.map(renderItem)}</Stack>
        </Box>
      ))}
      {footer}
    </Stack>
  );
}

interface ReminderDueChipProps {
  remindAt: string;
  icon?: ChipProps['icon'];
  sx?: SxProps<Theme>;
}

/**
 * The due-date chip: relative text ("in 4 weeks") with the absolute date as the
 * tooltip and in the accessible name (#3253).
 */
export function ReminderDueChip({ remindAt, icon, sx }: ReminderDueChipProps) {
  const { i18n } = useTranslation();
  const { formatDate } = useDateFormat();
  const absolute = formatDate(calendarDateOnly(remindAt));
  const relative = relativeReminderDate(remindAt, i18n.language);
  const overdue = isBeforeLocalToday(remindAt);
  return (
    <Tooltip title={absolute}>
      <Chip
        icon={icon}
        label={<FormattedDate value={calendarDateOnly(remindAt)}>{relative}</FormattedDate>}
        aria-label={`${absolute}, ${relative}`}
        size="small"
        color={overdue ? 'warning' : 'default'}
        sx={sx}
      />
    </Tooltip>
  );
}
