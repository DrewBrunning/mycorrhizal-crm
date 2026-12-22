import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import './i18n/config';
import { ApiError } from './api/client';
import { suggestContactAddresses } from './api/dataSuggestions';
import {
  exportAccountBundle,
  exportContacts,
  exportContactsAsVcf,
  exportDataAsCsv,
} from './api/export';
import { getImportHistory, getImportRun } from './api/import';
import { suggestRelationshipEdges } from './api/relationshipEdges';
import DataSettingsPage from './DataSettingsPage';
import { UserFacingError } from './utils/userFacingError';

// This codebase's vitest has no auto-cleanup (CLAUDE.md frontend trap #1).
afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

// The page composes several settings panels that each fetch on mount; stub
// them so this test only exercises the issue #651 import-history table. The
// three import dialogs and the export field picker are stubbed as minimal
// interactive stand-ins (rather than always-null) so tests can exercise the
// open/close/complete callbacks the page wires them to.
vi.mock('./components/ContactAddressSuggestions', () => ({ default: () => null }));
vi.mock('./components/ExportFieldPickerDialog', () => ({
  default: (props: {
    open: boolean;
    onClose: () => void;
    onExport: (
      format: 'vcf4',
      selection: { sections: string[]; includeSensitive: boolean },
    ) => void;
  }) =>
    props.open ? (
      <div>
        <button type="button" onClick={props.onClose}>
          picker-close
        </button>
        <button
          type="button"
          onClick={() => props.onExport('vcf4', { sections: ['name'], includeSensitive: false })}
        >
          picker-export
        </button>
      </div>
    ) : null,
}));
vi.mock('./components/ImportContactsDialog', () => ({
  default: (props: { open: boolean; onClose: () => void; onImportComplete: () => void }) =>
    props.open ? (
      <div>
        <button type="button" onClick={props.onClose}>
          import-close
        </button>
        <button type="button" onClick={props.onImportComplete}>
          import-complete
        </button>
      </div>
    ) : null,
}));
vi.mock('./components/MonicaImportDialog', () => ({
  default: (props: { open: boolean; onClose: () => void; onImportComplete: () => void }) =>
    props.open ? (
      <div>
        <button type="button" onClick={props.onClose}>
          monica-close
        </button>
        <button type="button" onClick={props.onImportComplete}>
          monica-complete
        </button>
      </div>
    ) : null,
}));
vi.mock('./components/MeerkatImportDialog', () => ({
  default: (props: { open: boolean; onClose: () => void; onImportComplete: () => void }) =>
    props.open ? (
      <div>
        <button type="button" onClick={props.onClose}>
          meerkat-close
        </button>
        <button type="button" onClick={props.onImportComplete}>
          meerkat-complete
        </button>
      </div>
    ) : null,
}));
vi.mock('./components/MycorrhizalImportDialog', () => ({
  default: (props: { open: boolean; onClose: () => void; onImportComplete: () => void }) =>
    props.open ? (
      <div>
        <button type="button" onClick={props.onClose}>
          mycorrhizal-close
        </button>
        <button type="button" onClick={props.onImportComplete}>
          mycorrhizal-complete
        </button>
      </div>
    ) : null,
}));
vi.mock('./components/RelationshipSuggestionsInbox', () => ({ default: () => null }));

vi.mock('./api/import', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/import')>();
  return { ...actual, getImportHistory: vi.fn(), getImportRun: vi.fn() };
});

vi.mock('./api/relationshipEdges', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/relationshipEdges')>();
  return { ...actual, suggestRelationshipEdges: vi.fn() };
});

vi.mock('./api/dataSuggestions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/dataSuggestions')>();
  return { ...actual, suggestContactAddresses: vi.fn() };
});

vi.mock('./api/export', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/export')>();
  return {
    ...actual,
    exportDataAsCsv: vi.fn(),
    exportContactsAsVcf: vi.fn(),
    exportContacts: vi.fn(),
    exportAccountBundle: vi.fn(),
  };
});

const historyMock = vi.mocked(getImportHistory);
const runMock = vi.mocked(getImportRun);
const suggestRelationshipsMock = vi.mocked(suggestRelationshipEdges);
const suggestAddressesMock = vi.mocked(suggestContactAddresses);
const exportCsvMock = vi.mocked(exportDataAsCsv);
const exportVcfMock = vi.mocked(exportContactsAsVcf);
const exportCustomMock = vi.mocked(exportContacts);
const exportBundleMock = vi.mocked(exportAccountBundle);

beforeEach(() => {
  historyMock.mockReset();
  historyMock.mockResolvedValue([]);
  runMock.mockReset();
  suggestRelationshipsMock.mockReset();
  suggestAddressesMock.mockReset();
  exportCsvMock.mockReset();
  exportVcfMock.mockReset();
  exportCustomMock.mockReset();
  exportBundleMock.mockReset();
});

function renderPage() {
  return render(
    <MemoryRouter>
      <DataSettingsPage />
    </MemoryRouter>,
  );
}

test('shows the empty state when there is no import history', async () => {
  historyMock.mockResolvedValue([]);
  renderPage();

  expect(await screen.findByText('No imports yet.')).toBeInTheDocument();
  expect(historyMock).toHaveBeenCalledTimes(1);
});

test('shows the entities-from-contacts helper and no contact-field, custom-field or sync cards', async () => {
  historyMock.mockResolvedValue([]);
  renderPage();

  expect(
    await screen.findByRole('button', {
      name: 'Create organisations and places from my contacts…',
    }),
  ).toBeInTheDocument();
  expect(
    screen.queryByRole('heading', { level: 2, name: 'Contact Fields' }),
  ).not.toBeInTheDocument();
  expect(
    screen.queryByRole('heading', { level: 2, name: 'Custom Fields' }),
  ).not.toBeInTheDocument();
  expect(
    screen.queryByRole('heading', { level: 2, name: 'Calendar Sync' }),
  ).not.toBeInTheDocument();
  expect(screen.queryByRole('heading', { level: 2, name: 'Contact Sync' })).not.toBeInTheDocument();
});

test('renders one row per import run with its counts', async () => {
  historyMock.mockResolvedValue([
    {
      id: 7,
      format: 'jscontact',
      total_processed: 9,
      created: 5,
      updated: 3,
      skipped: 1,
      error_count: 2,
      issue_count: 0,
      created_at: '2026-08-27T12:00:00Z',
    },
  ]);
  renderPage();

  const cell = await screen.findByText('JSContact');
  const row = cell.closest('tr');
  expect(row).not.toBeNull();
  // created / updated / skipped / errors
  expect(row).toHaveTextContent('5');
  expect(row).toHaveTextContent('3');
  expect(row).toHaveTextContent('1');
  expect(row).toHaveTextContent('2');
});

const runWithIssues = {
  id: 11,
  format: 'csv' as const,
  total_processed: 4,
  created: 2,
  updated: 0,
  skipped: 1,
  error_count: 1,
  issue_count: 2,
  created_at: '2026-08-27T12:00:00Z',
};

// Issue #2465: past runs expose their itemized report.
test('hides View report for a run without stored issues', async () => {
  historyMock.mockResolvedValue([{ ...runWithIssues, issue_count: 0 }]);
  renderPage();

  await screen.findByText('CSV');
  expect(screen.queryByRole('button', { name: 'View report' })).not.toBeInTheDocument();
});

test('View report opens a dialog itemizing the skipped and failed rows', async () => {
  historyMock.mockResolvedValue([runWithIssues]);
  runMock.mockResolvedValue({
    ...runWithIssues,
    issues: [
      {
        row: 2,
        name: 'Ann Lee',
        email: '',
        phone: '',
        status: 'skipped',
        reason: 'duplicate of #4',
      },
      { row: 3, name: '', email: '', phone: '', status: 'failed', reason: 'invalid email' },
    ],
  });
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'View report' }));

  const dialog = await screen.findByRole('dialog');
  expect(await within(dialog).findByText('duplicate of #4')).toBeInTheDocument();
  expect(within(dialog).getByText('invalid email')).toBeInTheDocument();
  expect(within(dialog).getByText('Ann Lee')).toBeInTheDocument();
  expect(within(dialog).getByRole('button', { name: 'Download as CSV' })).toBeInTheDocument();
  expect(runMock).toHaveBeenCalledWith(11);

  fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

test('View report shows an error when the report cannot be loaded', async () => {
  historyMock.mockResolvedValue([runWithIssues]);
  runMock.mockRejectedValue(new UserFacingError('nope'));
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'View report' }));

  const dialog = await screen.findByRole('dialog');
  expect(await within(dialog).findByText('nope')).toBeInTheDocument();
  expect(within(dialog).queryByRole('table')).not.toBeInTheDocument();
});

test('View report falls back to a generic message for a non-Error failure', async () => {
  historyMock.mockResolvedValue([runWithIssues]);
  runMock.mockRejectedValue('offline');
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'View report' }));

  const dialog = await screen.findByRole('dialog');
  expect(await within(dialog).findByText('Could not load the import report.')).toBeInTheDocument();
});

test('View report tolerates a detail without an issues list', async () => {
  historyMock.mockResolvedValue([runWithIssues]);
  runMock.mockResolvedValue({ ...runWithIssues } as never);
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'View report' }));

  const dialog = await screen.findByRole('dialog');
  await waitFor(() => expect(runMock).toHaveBeenCalled());
  expect(within(dialog).queryByRole('table')).not.toBeInTheDocument();
  expect(within(dialog).queryByRole('alert')).not.toBeInTheDocument();
});

test('surfaces a load error', async () => {
  historyMock.mockRejectedValue(new UserFacingError('boom'));
  renderPage();

  await waitFor(() => expect(screen.getByText('boom')).toBeInTheDocument());
});

// Issue #2917 follow-up: with the server unreachable every request rejects
// with the browser's TypeError. No alert on the Data page may show that raw
// "Failed to fetch"; each names the condition like every other page does.
const NETWORK = "Couldn't reach the server. Check your connection and try again.";
const offline = () => new TypeError('Failed to fetch');

test.each([
  {
    path: 'import history',
    arrange: () => historyMock.mockRejectedValue(offline()),
    act: async () => {},
  },
  {
    path: 'import report',
    arrange: () => {
      historyMock.mockResolvedValue([runWithIssues]);
      runMock.mockRejectedValue(offline());
    },
    act: async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'View report' }));
    },
  },
  {
    path: 'CSV export',
    arrange: () => exportCsvMock.mockRejectedValue(offline()),
    act: async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Download CSV' }));
    },
  },
  {
    path: 'VCF export',
    arrange: () => exportVcfMock.mockRejectedValue(offline()),
    act: async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Download VCF' }));
    },
  },
  {
    path: 'custom export',
    arrange: () => exportCustomMock.mockRejectedValue(offline()),
    act: async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Custom export...' }));
      fireEvent.click(await screen.findByRole('button', { name: 'picker-export' }));
    },
  },
])('an unreachable server on $path shows the localized network message', async (c) => {
  c.arrange();
  renderPage();
  await c.act();

  expect(await screen.findByText(NETWORK)).toBeInTheDocument();
  expect(screen.queryByText('Failed to fetch')).not.toBeInTheDocument();
});

test('offers the Monica import assistant alongside the file import (issue #549)', async () => {
  historyMock.mockResolvedValue([]);
  renderPage();

  expect(await screen.findByRole('button', { name: 'Import from Monica' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Import from Meerkat' })).toBeInTheDocument();
});

// Issue #861: the CSV export is the user's own full backup, so it carries the
// private/secret items and unconfirmed relationships the vCard/JSContact
// exports hold back. A user who reads "private" as "not in my backup file"
// would hand out more than they meant to, so the panel must say what the file
// contains *before* the download button, not in a doc they never open.
test('warns that the CSV backup includes private and secret data before downloading', async () => {
  historyMock.mockResolvedValue([]);
  renderPage();

  const notice = await screen.findByText(/private or secret/i);
  expect(notice).toBeInTheDocument();
  expect(notice).toHaveTextContent(/vCard or JSContact/i);

  // Positioned ahead of the control it qualifies.
  const download = screen.getByRole('button', { name: 'Download CSV' });
  expect(notice.compareDocumentPosition(download) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
});

test('suggesting relationships reports how many new suggestions were generated', async () => {
  suggestRelationshipsMock.mockResolvedValue({ message: 'ok', suggested_edges: [], total: 3 });
  renderPage();

  const button = await screen.findByRole('button', { name: 'Suggest relationships' });
  fireEvent.click(button);

  expect(
    await screen.findByText('3 new relationship suggestions generated — review them below.'),
  ).toBeInTheDocument();
  expect(suggestRelationshipsMock).toHaveBeenCalledTimes(1);
});

test('suggesting relationships reports when nothing new was found', async () => {
  suggestRelationshipsMock.mockResolvedValue({ message: 'ok', suggested_edges: [], total: 0 });
  renderPage();

  const button = await screen.findByRole('button', { name: 'Suggest relationships' });
  fireEvent.click(button);

  expect(await screen.findByText('No new relationship suggestions right now.')).toBeInTheDocument();
});

test('surfaces an error when suggesting relationships fails', async () => {
  suggestRelationshipsMock.mockRejectedValue(new UserFacingError('network down'));
  renderPage();

  const button = await screen.findByRole('button', { name: 'Suggest relationships' });
  fireEvent.click(button);

  expect(
    await screen.findByText('Could not generate relationship suggestions.'),
  ).toBeInTheDocument();
});

test('suggesting addresses reports how many suggestions were found', async () => {
  suggestAddressesMock.mockResolvedValue({ suggestions: [], total: 2 });
  renderPage();

  const button = await screen.findByRole('button', { name: 'Suggest addresses' });
  fireEvent.click(button);

  expect(
    await screen.findByText('2 address suggestions found — review them below.'),
  ).toBeInTheDocument();
  expect(suggestAddressesMock).toHaveBeenCalledTimes(1);
});

test('suggesting addresses reports when nothing was found', async () => {
  suggestAddressesMock.mockResolvedValue({ suggestions: [], total: 0 });
  renderPage();

  const button = await screen.findByRole('button', { name: 'Suggest addresses' });
  fireEvent.click(button);

  expect(await screen.findByText('No address suggestions right now.')).toBeInTheDocument();
});

test('surfaces an error when suggesting addresses fails', async () => {
  suggestAddressesMock.mockRejectedValue(new UserFacingError('network down'));
  renderPage();

  const button = await screen.findByRole('button', { name: 'Suggest addresses' });
  fireEvent.click(button);

  expect(await screen.findByText('Could not scan for address suggestions.')).toBeInTheDocument();
});

test('downloading the CSV export shows a success message', async () => {
  exportCsvMock.mockResolvedValue(undefined);
  renderPage();

  const button = await screen.findByRole('button', { name: 'Download CSV' });
  fireEvent.click(button);

  expect(await screen.findByText('Your data has been exported successfully.')).toBeInTheDocument();
  expect(exportCsvMock).toHaveBeenCalledTimes(1);
});

test('surfaces the CSV export error message from a thrown Error', async () => {
  exportCsvMock.mockRejectedValue(new UserFacingError('disk full'));
  renderPage();

  const button = await screen.findByRole('button', { name: 'Download CSV' });
  fireEvent.click(button);

  expect(await screen.findByText('disk full')).toBeInTheDocument();
});

test('falls back to a generic CSV export error for a non-Error rejection', async () => {
  exportCsvMock.mockRejectedValue('some non-error value');
  renderPage();

  const button = await screen.findByRole('button', { name: 'Download CSV' });
  fireEvent.click(button);

  expect(await screen.findByText('Failed to export data. Please try again.')).toBeInTheDocument();
});

test('downloading the VCF export shows a success message', async () => {
  exportVcfMock.mockResolvedValue(undefined);
  renderPage();

  const button = await screen.findByRole('button', { name: 'Download VCF' });
  fireEvent.click(button);

  expect(
    await screen.findByText('Your contacts have been exported successfully.'),
  ).toBeInTheDocument();
  expect(exportVcfMock).toHaveBeenCalledTimes(1);
});

test('surfaces the VCF export error message from a thrown Error', async () => {
  exportVcfMock.mockRejectedValue(new UserFacingError('timed out'));
  renderPage();

  const button = await screen.findByRole('button', { name: 'Download VCF' });
  fireEvent.click(button);

  expect(await screen.findByText('timed out')).toBeInTheDocument();
});

test('opening the custom export picker and completing an export shows a success message', async () => {
  exportCustomMock.mockResolvedValue(undefined);
  renderPage();

  const openButton = await screen.findByRole('button', { name: 'Custom export...' });
  fireEvent.click(openButton);

  const exportButton = await screen.findByRole('button', { name: 'picker-export' });
  fireEvent.click(exportButton);

  expect(
    await screen.findByText('Your contacts have been exported successfully.'),
  ).toBeInTheDocument();
  expect(exportCustomMock).toHaveBeenCalledWith('vcf4', {
    sections: ['name'],
    includeSensitive: false,
  });

  // The dialog closes itself via onClose from within the mock, but the page
  // also owns pickerOpen — verify it can be dismissed independently too.
  fireEvent.click(screen.getByRole('button', { name: 'picker-close' }));
  await waitFor(() =>
    expect(screen.queryByRole('button', { name: 'picker-close' })).not.toBeInTheDocument(),
  );
});

test('surfaces the custom export error message from a thrown Error', async () => {
  exportCustomMock.mockRejectedValue(new UserFacingError('bad selection'));
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Custom export...' }));
  fireEvent.click(await screen.findByRole('button', { name: 'picker-export' }));

  expect(await screen.findByText('bad selection')).toBeInTheDocument();
});

test('opening and closing the file import dialog, then reloading history on completion', async () => {
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Import Contacts' }));
  expect(await screen.findByRole('button', { name: 'import-close' })).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'import-close' }));
  await waitFor(() =>
    expect(screen.queryByRole('button', { name: 'import-close' })).not.toBeInTheDocument(),
  );

  historyMock.mockClear();
  fireEvent.click(screen.getByRole('button', { name: 'Import Contacts' }));
  fireEvent.click(await screen.findByRole('button', { name: 'import-complete' }));

  await waitFor(() => expect(historyMock).toHaveBeenCalledTimes(1));

  // Import completion refreshes the history but must NOT close the dialog:
  // the wizard still shows its result step (created/updated/skipped) until the
  // user dismisses it with Done. Closing here raced the Done click and tore
  // the dialog out from under it (the T96 e2e flake).
  expect(screen.getByRole('button', { name: 'import-close' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'import-close' }));
  await waitFor(() =>
    expect(screen.queryByRole('button', { name: 'import-close' })).not.toBeInTheDocument(),
  );
});

test('opening and closing the Monica import dialog, then reloading history on completion', async () => {
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Import from Monica' }));
  expect(await screen.findByRole('button', { name: 'monica-close' })).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'monica-close' }));
  await waitFor(() =>
    expect(screen.queryByRole('button', { name: 'monica-close' })).not.toBeInTheDocument(),
  );

  historyMock.mockClear();
  fireEvent.click(screen.getByRole('button', { name: 'Import from Monica' }));
  fireEvent.click(await screen.findByRole('button', { name: 'monica-complete' }));

  await waitFor(() => expect(historyMock).toHaveBeenCalledTimes(1));
});

test('opening and closing the Meerkat import dialog, then reloading history on completion', async () => {
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Import from Meerkat' }));
  expect(await screen.findByRole('button', { name: 'meerkat-close' })).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'meerkat-close' }));
  await waitFor(() =>
    expect(screen.queryByRole('button', { name: 'meerkat-close' })).not.toBeInTheDocument(),
  );

  historyMock.mockClear();
  fireEvent.click(screen.getByRole('button', { name: 'Import from Meerkat' }));
  fireEvent.click(await screen.findByRole('button', { name: 'meerkat-complete' }));

  await waitFor(() => expect(historyMock).toHaveBeenCalledTimes(1));
});

test('opening and closing the Mycorrhizal import dialog, then reloading history on completion', async () => {
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Import account bundle' }));
  expect(await screen.findByRole('button', { name: 'mycorrhizal-close' })).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'mycorrhizal-close' }));
  await waitFor(() =>
    expect(screen.queryByRole('button', { name: 'mycorrhizal-close' })).not.toBeInTheDocument(),
  );

  historyMock.mockClear();
  fireEvent.click(screen.getByRole('button', { name: 'Import account bundle' }));
  fireEvent.click(await screen.findByRole('button', { name: 'mycorrhizal-complete' }));

  await waitFor(() => expect(historyMock).toHaveBeenCalledTimes(1));
});

// issue #2569: the dialog's own onClose (Escape / backdrop), not just its Close button.
test('Escape closes the itemized report dialog', async () => {
  historyMock.mockResolvedValue([runWithIssues]);
  runMock.mockResolvedValue({ ...runWithIssues, issues: [] });
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'View report' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.keyDown(dialog, { key: 'Escape' });
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

// Issue #2678: a web-only user had no way to produce the bundle the "Import
// account bundle" help text tells them to export.
test('Export account bundle asks for confirmation that it is full fidelity before downloading', async () => {
  exportBundleMock.mockResolvedValue(undefined);
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Export account bundle' }));

  const dialog = await screen.findByRole('dialog');
  // Nothing is downloaded until the user confirms.
  expect(exportBundleMock).not.toHaveBeenCalled();
  expect(within(dialog).getByText(/private or secret/i)).toBeInTheDocument();

  fireEvent.click(within(dialog).getByRole('button', { name: 'Download bundle' }));

  expect(await screen.findByText('Account bundle downloaded.')).toBeInTheDocument();
  expect(exportBundleMock).toHaveBeenCalledTimes(1);
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

test('cancelling the account bundle confirmation downloads nothing', async () => {
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Export account bundle' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(exportBundleMock).not.toHaveBeenCalled();
});

test('the account bundle button shows a loading state and cannot be pressed twice', async () => {
  let finish: () => void = () => {};
  exportBundleMock.mockReturnValue(new Promise<void>((resolve) => (finish = resolve)));
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Export account bundle' }));
  fireEvent.click(
    within(await screen.findByRole('dialog')).getByRole('button', { name: 'Download bundle' }),
  );

  const busy = await screen.findByRole('button', { name: 'Exporting…' });
  expect(busy).toBeDisabled();
  finish();
  expect(await screen.findByText('Account bundle downloaded.')).toBeInTheDocument();
  expect(exportBundleMock).toHaveBeenCalledTimes(1);
});

test('a bundle over the size limit shows the localized reason, not a generic failure', async () => {
  exportBundleMock.mockRejectedValue(
    new ApiError(
      'too big',
      'INSUFFICIENT_STORAGE',
      507,
      undefined,
      undefined,
      'bundle_export_too_large',
      { used: '70.0', max: 64 },
    ),
  );
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Export account bundle' }));
  fireEvent.click(
    within(await screen.findByRole('dialog')).getByRole('button', { name: 'Download bundle' }),
  );

  expect(await screen.findByText(/70\.0 MiB.*64 MiB/)).toBeInTheDocument();
  expect(screen.queryByText('Account bundle downloaded.')).not.toBeInTheDocument();
});

test('a failed bundle export says so and the button comes back', async () => {
  exportBundleMock.mockRejectedValue('offline');
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Export account bundle' }));
  fireEvent.click(
    within(await screen.findByRole('dialog')).getByRole('button', { name: 'Download bundle' }),
  );

  expect(
    await screen.findByText('The account bundle could not be exported. Please try again.'),
  ).toBeInTheDocument();
  // (the confirmation dialog is still fading out, so wait for the page to be exposed)
  expect(await screen.findByRole('button', { name: 'Export account bundle' })).toBeEnabled();
});

test('Escape dismisses the account bundle confirmation without downloading', async () => {
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'Export account bundle' }));
  fireEvent.keyDown(await screen.findByRole('dialog'), { key: 'Escape' });

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(exportBundleMock).not.toHaveBeenCalled();
});

// #2681 (maintainer decision): the history counts keep their meaning, but the
// labels say which stage they count: rows skipped in the review step vs rows
// that failed while importing.
test('the history columns say Skipped in review and Failed on import', async () => {
  historyMock.mockResolvedValue([runWithIssues]);
  renderPage();

  await screen.findByText('CSV');
  expect(screen.getByRole('columnheader', { name: 'Skipped in review' })).toBeInTheDocument();
  expect(screen.getByRole('columnheader', { name: 'Failed on import' })).toBeInTheDocument();
  expect(screen.queryByRole('columnheader', { name: 'Skipped' })).not.toBeInTheDocument();
  expect(screen.queryByRole('columnheader', { name: 'Errors' })).not.toBeInTheDocument();
});

// #2741: a stored warning row shows in the history report, labelled and
// explained by its concept.
test('View report lists a warning row as Warning with its explanation', async () => {
  historyMock.mockResolvedValue([runWithIssues]);
  runMock.mockResolvedValue({
    ...runWithIssues,
    issues: [
      {
        row: 4,
        name: 'Ada',
        email: '',
        phone: '',
        status: 'warning',
        concept: 'birthday',
        reason: 'birthday not imported: invalid value',
      },
    ],
  });
  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: 'View report' }));
  const dialog = await screen.findByRole('dialog');
  expect(await within(dialog).findByText('Warning')).toBeInTheDocument();
  expect(within(dialog).getByText('Birthday not imported: invalid value')).toBeInTheDocument();
  expect(within(dialog).queryByText('Skipped')).not.toBeInTheDocument();
});

// #2683: informational notices must not announce as alerts when the page loads.
test('static informational notices are status regions, not alerts, on load', async () => {
  historyMock.mockResolvedValue([]);
  renderPage();

  const notice = await screen.findByText(/private or secret/i);
  expect(notice.closest('[role="status"]')).not.toBeNull();
  expect(notice.closest('[role="alert"]')).toBeNull();
  expect(screen.queryAllByRole('alert')).toHaveLength(0);
});

test('a real error is still announced as an alert', async () => {
  historyMock.mockRejectedValue(new UserFacingError('history down'));
  renderPage();

  expect(await screen.findByRole('alert')).toHaveTextContent('history down');
});
