import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import type { Reminder } from '../api/reminders';
import { DateFormatProvider, formatDateWithFormat, getDateFormat } from '../DateFormatProvider';
import { openDatePicker } from '../testSupport/dateField';
import { localISODate, todayLocalISODate } from '../utils/localDate';
import { UserFacingError } from '../utils/userFacingError';
import ReminderDialog from './ReminderDialog';

// This codebase's vitest setup does not auto-cleanup between tests.
afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

function setLocalNow(year: number, monthIndex: number, day: number) {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(year, monthIndex, day, 12, 0, 0));
}

beforeEach(() => {
  setLocalNow(2026, 5, 15);
});

function reminder(overrides: Partial<Reminder> = {}): Reminder {
  return {
    ID: 7,
    message: 'Water the plants',
    by_mail: true,
    remind_at: '2026-08-01T00:00:00Z',
    recurrence: 'monthly',
    reoccur_from_completion: false,
    completed: false,
    email_sent: false,
    contact_id: 3,
    ...overrides,
  };
}

function renderDialog(props: Partial<React.ComponentProps<typeof ReminderDialog>> = {}) {
  const defaults: React.ComponentProps<typeof ReminderDialog> = {
    open: true,
    onClose: vi.fn(),
    onSave: vi.fn().mockResolvedValue(undefined),
    contactId: 3,
  };
  const merged = { ...defaults, ...props };
  render(
    <DateFormatProvider>
      <ReminderDialog {...merged} />
    </DateFormatProvider>,
  );
  return {
    onClose: merged.onClose,
    onSave: vi.mocked(merged.onSave),
  };
}

test('shows the add form with sensible defaults when no reminder is provided', () => {
  renderDialog();

  expect(screen.getByText('Add reminder')).toBeInTheDocument();
  expect(screen.getByLabelText('Message *')).toHaveValue('');
  expect(screen.getByText('Once')).toBeInTheDocument();
  expect(screen.getByLabelText('Date *')).toHaveValue(
    formatDateWithFormat(todayLocalISODate(), getDateFormat()),
  );
  expect(screen.getByRole('checkbox', { name: 'Send email notification' })).toBeChecked();
  expect(
    screen.queryByRole('checkbox', { name: 'Reschedule from completion date' }),
  ).not.toBeInTheDocument();
});

test('saving a new reminder posts the form data and closes', async () => {
  const { onSave, onClose } = renderDialog();

  fireEvent.change(screen.getByLabelText('Message *'), {
    target: { value: '  Water the plants  ' },
  });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(onSave).toHaveBeenCalledTimes(1));
  const data = onSave.mock.calls[0][0];
  expect(data).toMatchObject({
    message: 'Water the plants',
    by_mail: true,
    recurrence: 'once',
    reoccur_from_completion: true,
    contact_id: 3,
  });
  expect(typeof data.remind_at).toBe('string');
  await waitFor(() => expect(onClose).toHaveBeenCalled());
});

test('requires a message before saving', () => {
  const { onSave } = renderDialog();

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(screen.getByText('Message is required')).toBeInTheDocument();
  expect(onSave).not.toHaveBeenCalled();
});

test('requires a date before saving', async () => {
  const { onSave } = renderDialog();

  fireEvent.change(screen.getByLabelText('Message *'), { target: { value: 'Water the plants' } });
  openDatePicker('Date *');
  fireEvent.click(screen.getByRole('button', { name: 'Clear' }));
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(await screen.findByText('Date is required')).toBeInTheDocument();
  expect(onSave).not.toHaveBeenCalled();
});

test('pre-fills the form when editing an existing reminder', async () => {
  const { onSave } = renderDialog({ reminder: reminder() });

  expect(screen.getByText('Edit reminder')).toBeInTheDocument();
  expect(screen.getByLabelText('Message *')).toHaveValue('Water the plants');
  expect(screen.getByLabelText('Date *')).toHaveValue(
    formatDateWithFormat('2026-08-01', getDateFormat()),
  );
  expect(screen.getByText('Monthly')).toBeInTheDocument();
  expect(screen.getByRole('checkbox', { name: 'Send email notification' })).toBeChecked();
  expect(
    screen.getByRole('checkbox', { name: 'Reschedule from completion date' }),
  ).not.toBeChecked();

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(onSave).toHaveBeenCalledTimes(1));
  expect(onSave.mock.calls[0][0]).toMatchObject({
    message: 'Water the plants',
    recurrence: 'monthly',
    reoccur_from_completion: false,
    remind_at: '2026-08-01T00:00:00.000Z',
  });
});

test('changing the recurrence re-schedules the date for a new reminder', async () => {
  renderDialog();

  fireEvent.mouseDown(screen.getByLabelText('Recurrence *'));
  fireEvent.click(await screen.findByRole('option', { name: 'Weekly' }));

  const d = new Date();
  d.setDate(d.getDate() + 7);
  expect(screen.getByLabelText('Date *')).toHaveValue(
    formatDateWithFormat(localISODate(d), getDateFormat()),
  );
  expect(
    screen.getByRole('checkbox', { name: 'Reschedule from completion date' }),
  ).toBeInTheDocument();
});

// Issue #4145: month-end dates must clamp like the backend's addMonths.
test('monthly recurrence on Jan 31 clamps to Feb 28 and saves it', async () => {
  setLocalNow(2026, 0, 31);
  const { onSave } = renderDialog();

  fireEvent.change(screen.getByLabelText('Message *'), { target: { value: 'Pay rent' } });
  fireEvent.mouseDown(screen.getByLabelText('Recurrence *'));
  fireEvent.click(await screen.findByRole('option', { name: 'Monthly' }));

  expect(screen.getByLabelText('Date *')).toHaveValue(
    formatDateWithFormat('2026-02-28', getDateFormat()),
  );

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(onSave).toHaveBeenCalledTimes(1));
  expect(onSave.mock.calls[0][0].remind_at).toBe('2026-02-28T00:00:00.000Z');
});

test('quarterly recurrence on Jan 31 clamps to Apr 30 and saves it', async () => {
  setLocalNow(2026, 0, 31);
  const { onSave } = renderDialog();

  fireEvent.change(screen.getByLabelText('Message *'), { target: { value: 'Pay taxes' } });
  fireEvent.mouseDown(screen.getByLabelText('Recurrence *'));
  fireEvent.click(await screen.findByRole('option', { name: 'Quarterly' }));

  expect(screen.getByLabelText('Date *')).toHaveValue(
    formatDateWithFormat('2026-04-30', getDateFormat()),
  );

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(onSave).toHaveBeenCalledTimes(1));
  expect(onSave.mock.calls[0][0].remind_at).toBe('2026-04-30T00:00:00.000Z');
});

test('yearly recurrence on leap day advances to Mar 1', async () => {
  setLocalNow(2028, 1, 29);
  const { onSave } = renderDialog();

  fireEvent.change(screen.getByLabelText('Message *'), { target: { value: 'Leap birthday' } });
  fireEvent.mouseDown(screen.getByLabelText('Recurrence *'));
  fireEvent.click(await screen.findByRole('option', { name: 'Yearly' }));

  expect(screen.getByLabelText('Date *')).toHaveValue(
    formatDateWithFormat('2029-03-01', getDateFormat()),
  );

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(onSave).toHaveBeenCalledTimes(1));
  expect(onSave.mock.calls[0][0].remind_at).toBe('2029-03-01T00:00:00.000Z');
});

test('a failed save surfaces the error and keeps the dialog open', async () => {
  const { onClose } = renderDialog({
    onSave: vi.fn().mockRejectedValue(new UserFacingError('server down')),
  });

  fireEvent.change(screen.getByLabelText('Message *'), { target: { value: 'Water the plants' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.getByText('server down')).toBeInTheDocument());
  expect(onClose).not.toHaveBeenCalled();
});

test('unchecking the email checkbox saves by_mail as false', async () => {
  const { onSave } = renderDialog();

  fireEvent.click(screen.getByRole('checkbox', { name: 'Send email notification' }));
  fireEvent.change(screen.getByLabelText('Message *'), { target: { value: 'Water the plants' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(onSave).toHaveBeenCalledTimes(1));
  expect(onSave.mock.calls[0][0]).toMatchObject({ by_mail: false });
});

// Issue #1780: the recurrence-reschedule toggle is an edit too.
test('changing the reschedule-from-completion toggle marks the form dirty', () => {
  const { onClose } = renderDialog();

  fireEvent.mouseDown(screen.getByLabelText('Recurrence *'));
  fireEvent.click(screen.getByRole('option', { name: 'Weekly' }));
  fireEvent.click(screen.getByRole('checkbox', { name: 'Reschedule from completion date' }));

  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();
  expect(onClose).not.toHaveBeenCalled();
});
