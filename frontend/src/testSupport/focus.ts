import { fireEvent, waitFor } from '@testing-library/react';
import { expect } from 'vitest';

// A button disabled while its request runs loses keyboard focus (#4567): press
// it like a keyboard user would and wait until it has, before the test answers
// the request.
export async function pressAndLoseFocus(button: HTMLElement): Promise<void> {
  button.focus();
  expect(button).toHaveFocus();
  fireEvent.click(button);
  await loseFocus(button);
}

export async function loseFocus(button: HTMLElement): Promise<void> {
  await waitFor(() => expect(button).toBeDisabled());
  await waitFor(() => expect(button).not.toHaveFocus());
}
