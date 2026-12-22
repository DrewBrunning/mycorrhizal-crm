import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { getBirthdayFilter, putBirthdayFilter } from '../api/birthdayFilter';
import { type Circle, listCircles } from '../api/circles';
import { SnackbarProvider } from '../context/SnackbarContext';
import BirthdayFilterSettings from './BirthdayFilterSettings';

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

vi.mock('../api/birthdayFilter', () => ({
  getBirthdayFilter: vi.fn(),
  putBirthdayFilter: vi.fn(),
}));
vi.mock('../api/circles', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/circles')>();
  return { ...actual, listCircles: vi.fn() };
});

const getMock = vi.mocked(getBirthdayFilter);
const putMock = vi.mocked(putBirthdayFilter);
const listCirclesMock = vi.mocked(listCircles);

const circle = (id: string, name: string): Circle => ({
  id,
  name,
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
});

function renderCard() {
  return render(
    <SnackbarProvider>
      <BirthdayFilterSettings />
    </SnackbarProvider>,
  );
}

beforeEach(() => {
  getMock.mockResolvedValue({ mode: 'all', circle_ids: [] });
  listCirclesMock.mockResolvedValue({
    circles: [circle('c1', 'Friends’ kids'), circle('c2', 'Family')],
    total: 2,
    next_cursor: '',
    limit: 100,
  });
});

test('shows the all-contacts default with Save disabled', async () => {
  renderCard();
  expect(await screen.findByRole('heading', { name: 'Birthday reminders' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Save birthday filter' })).toBeDisabled();
});

test('excluding a circle saves the mode and circle ids', async () => {
  putMock.mockResolvedValue({ mode: 'exclude', circle_ids: ['c1'] });
  renderCard();
  await screen.findByRole('heading', { name: 'Birthday reminders' });

  fireEvent.mouseDown(screen.getByLabelText('Which birthdays to list'));
  fireEvent.click(
    await screen.findByRole('option', { name: 'All contacts except selected circles' }),
  );
  fireEvent.change(await screen.findByLabelText('Excluded circles'), {
    target: { value: 'Friends' },
  });
  fireEvent.click(await screen.findByRole('option', { name: 'Friends’ kids' }));
  fireEvent.click(screen.getByRole('button', { name: 'Save birthday filter' }));

  await waitFor(() =>
    expect(putMock).toHaveBeenCalledWith({ mode: 'exclude', circle_ids: ['c1'] }),
  );
  expect(await screen.findByText('Birthday filter saved.')).toBeInTheDocument();
});

test('a circle-based mode cannot be saved without a circle', async () => {
  renderCard();
  await screen.findByRole('heading', { name: 'Birthday reminders' });
  fireEvent.mouseDown(screen.getByLabelText('Which birthdays to list'));
  fireEvent.click(await screen.findByRole('option', { name: 'Only selected circles' }));
  expect(screen.getByRole('button', { name: 'Save birthday filter' })).toBeDisabled();
  expect(putMock).not.toHaveBeenCalled();
});

test('shows a load error', async () => {
  getMock.mockRejectedValue(new Error('boom'));
  renderCard();
  expect(await screen.findByRole('alert')).toBeInTheDocument();
});

test('returning to all contacts clears the circle selection', async () => {
  getMock.mockResolvedValue({ mode: 'include', circle_ids: ['c1'] });
  putMock.mockResolvedValue({ mode: 'all', circle_ids: [] });
  renderCard();
  await screen.findByRole('heading', { name: 'Birthday reminders' });

  fireEvent.mouseDown(screen.getByLabelText('Which birthdays to list'));
  fireEvent.click(await screen.findByRole('option', { name: 'All contacts' }));
  expect(screen.queryByLabelText('Included circles')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Save birthday filter' }));

  await waitFor(() => expect(putMock).toHaveBeenCalledWith({ mode: 'all', circle_ids: [] }));
});

test('adding a circle to a saved selection enables Save', async () => {
  getMock.mockResolvedValue({ mode: 'include', circle_ids: ['c1'] });
  renderCard();
  await screen.findByRole('heading', { name: 'Birthday reminders' });
  expect(screen.getByRole('button', { name: 'Save birthday filter' })).toBeDisabled();

  fireEvent.change(screen.getByLabelText('Included circles'), { target: { value: 'Family' } });
  fireEvent.click(await screen.findByRole('option', { name: 'Family' }));

  expect(screen.getByRole('button', { name: 'Save birthday filter' })).toBeEnabled();
});

// Leaving the page before the load settles must not update the unmounted card.
test.each(['resolves', 'rejects'] as const)(
  'a load that %s after unmount is ignored',
  async (outcome) => {
    let settle: () => void = () => {};
    const pending = new Promise<Awaited<ReturnType<typeof getBirthdayFilter>>>(
      (resolve, reject) => {
        settle = () =>
          outcome === 'resolves'
            ? resolve({ mode: 'all', circle_ids: [] })
            : reject(new Error('boom'));
      },
    );
    getMock.mockReturnValue(pending);
    const consoleError = vi.spyOn(console, 'error');
    const { unmount } = renderCard();
    unmount();

    await act(async () => {
      settle();
      await pending.catch(() => {});
    });

    expect(consoleError).not.toHaveBeenCalled();
    consoleError.mockRestore();
  },
);
