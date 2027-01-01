import { fireEvent, screen, waitFor } from '@testing-library/react';
import { expect } from 'vitest';

/** Open a DateField's calendar by its label (the icon button next to the text box). */
export function openDatePicker(label: string): void {
  const field = screen.getByRole('textbox', { name: label });
  const button = field.closest('.MuiFormControl-root')?.querySelector('button');
  if (!button) throw new Error(`No calendar button for the ${label} field`);
  fireEvent.click(button);
}

/**
 * Open a DateField by its label and choose `iso` from the month calendar.
 * `fromIso` is the field's current value (the picker opens on that month);
 * omit it for an empty field, whose picker opens on "today's" month.
 */
export async function pickDate(label: string, iso: string, fromIso?: string): Promise<void> {
  openDatePicker(label);
  const dialogName = label.replace(/ \*$/, '');
  const dialog = screen.getByRole('dialog', { name: dialogName });
  const target = new Date(`${iso}T00:00:00`);
  const base = fromIso ? new Date(`${fromIso}T00:00:00`) : new Date();
  const months =
    (target.getFullYear() - base.getFullYear()) * 12 + (target.getMonth() - base.getMonth());
  const arrow = months < 0 ? 'Previous month' : 'Next month';
  for (let i = 0; i < Math.abs(months); i++) {
    fireEvent.click(screen.getByRole('button', { name: arrow }));
  }
  const day = await waitFor(() => {
    const cell = dialog.querySelector(`[data-date="${iso}"]`);
    if (!cell) throw new Error(`No day cell for ${iso} in the ${label} picker`);
    return cell;
  });
  fireEvent.click(day);
  await waitFor(() => expect(screen.queryByRole('dialog', { name: dialogName })).toBeNull());
}
