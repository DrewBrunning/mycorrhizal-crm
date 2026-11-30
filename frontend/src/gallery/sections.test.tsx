import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test } from 'vitest';
import '../i18n/config';
import { AppThemeProvider } from '../AppThemeProvider';
import { SECTIONS } from './sections';

beforeEach(() => window.localStorage.clear());
afterEach(() => {
  cleanup();
  window.localStorage.clear();
});

const renderSection = (id: string) =>
  render(
    <AppThemeProvider>
      <Section id={id} />
    </AppThemeProvider>,
  );

function Section({ id }: { id: string }) {
  const section = SECTIONS.find((s) => s.id === id);
  if (!section) throw new Error(`no section ${id}`);
  return <>{section.render()}</>;
}

test('the country select updates the shown value', async () => {
  renderSection('forms');
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Country' }));
  fireEvent.click(await screen.findByRole('option', { name: 'Germany' }));
  await waitFor(() =>
    expect(screen.getByRole('combobox', { name: 'Country' })).toHaveTextContent('Germany'),
  );
});

test('the tabs switch', () => {
  renderSection('navigation');
  const notes = screen.getByRole('tab', { name: 'Notes' });
  fireEvent.click(notes);
  expect(notes).toHaveAttribute('aria-selected', 'true');
});

test('the dialog closes from its button and from Escape', async () => {
  renderSection('overlays');
  fireEvent.click(screen.getByRole('button', { name: 'Open dialog' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Open dialog' }));
  const reopened = await screen.findByRole('dialog');
  fireEvent.keyDown(reopened, { key: 'Escape' });
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

test('the menu closes from either item and from Escape', async () => {
  renderSection('overlays');
  fireEvent.click(screen.getByRole('button', { name: 'Open menu' }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Menu item one' }));
  await waitFor(() =>
    expect(screen.queryByRole('menuitem', { name: 'Menu item one' })).not.toBeInTheDocument(),
  );

  fireEvent.click(screen.getByRole('button', { name: 'Open menu' }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Menu item two' }));
  await waitFor(() =>
    expect(screen.queryByRole('menuitem', { name: 'Menu item two' })).not.toBeInTheDocument(),
  );

  fireEvent.click(screen.getByRole('button', { name: 'Open menu' }));
  const menu = await screen.findByRole('menuitem', { name: 'Menu item one' });
  fireEvent.keyDown(menu, { key: 'Escape' });
  await waitFor(() =>
    expect(screen.queryByRole('menuitem', { name: 'Menu item one' })).not.toBeInTheDocument(),
  );
});

test('the popover opens and closes on Escape', async () => {
  renderSection('overlays');
  fireEvent.click(screen.getByRole('button', { name: 'Open popover' }));
  const content = await screen.findByText('Popover content');
  fireEvent.keyDown(content, { key: 'Escape' });
  await waitFor(() => expect(screen.queryByText('Popover content')).not.toBeInTheDocument());
});
