import importModelGo from '@backend/models/import.go?raw';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { ApiError } from '../api/client';
import { getFieldDefinitions } from '../api/fieldDefinitions';
import {
  cancelImportSession,
  confirmImport,
  confirmVCFImport,
  type DuplicateMatch,
  getImportPreview,
  type ImportRowPreview,
  uploadCSVForImport,
  uploadVCFForImport,
} from '../api/import';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider } from '../DateFormatProvider';
import i18n from '../i18n/config';
import { expectValidAriaReferences } from '../testSupport/a11y';
import { expectNoA11yViolations } from '../testSupport/axe';
import { UserFacingError } from '../utils/userFacingError';
import ImportContactsDialog from './ImportContactsDialog';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(cleanup);

vi.mock('../api/import', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/import')>();
  return {
    ...actual,
    uploadCSVForImport: vi.fn(),
    uploadVCFForImport: vi.fn(),
    cancelImportSession: vi.fn().mockResolvedValue(undefined),
    getImportPreview: vi.fn(),
    confirmImport: vi.fn(),
    confirmVCFImport: vi.fn(),
  };
});

// Issue #2000: the picker owns its own circle/tag fetching; stub it with a
// button that selects one circle and one tag so the dialog wiring is tested
// without network.
vi.mock('./ImportFixedAssignmentPicker', () => ({
  default: ({
    onChange,
  }: {
    onChange: (next: { circleIds: string[]; tagIds: string[] }) => void;
  }) => (
    <button type="button" onClick={() => onChange({ circleIds: ['c-1'], tagIds: ['t-1'] })}>
      pick fixed groups
    </button>
  ),
}));

vi.mock('../api/fieldDefinitions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/fieldDefinitions')>();
  return {
    ...actual,
    getFieldDefinitions: vi.fn(),
  };
});

beforeEach(() => {
  vi.mocked(uploadCSVForImport).mockReset();
  vi.mocked(uploadVCFForImport).mockReset();
  vi.mocked(getImportPreview).mockReset();
  vi.mocked(confirmImport).mockReset();
  vi.mocked(confirmVCFImport).mockReset();
  vi.mocked(cancelImportSession).mockReset();
  vi.mocked(cancelImportSession).mockResolvedValue(undefined);
  vi.mocked(getFieldDefinitions).mockReset();
  vi.mocked(getFieldDefinitions).mockResolvedValue({
    field_definitions: [],
    total: 0,
    next_cursor: '',
    limit: 100,
  });
});

function renderDialog(props: Partial<React.ComponentProps<typeof ImportContactsDialog>> = {}) {
  const defaults: React.ComponentProps<typeof ImportContactsDialog> = {
    open: true,
    onClose: vi.fn(),
    onImportComplete: vi.fn(),
    ...props,
  };
  return render(
    <DateFormatProvider>
      <SnackbarProvider>
        <ImportContactsDialog {...defaults} />
      </SnackbarProvider>
    </DateFormatProvider>,
  );
}

// Issue #3239: the stepper must expose the full list and exactly one current
// step to assistive technology, not just the visual label.
function expectStepperStep(total: number, currentIndex: number) {
  const list = screen.getByRole('list', { name: 'Import contacts' });
  const items = within(list).getAllByRole('listitem');
  expect(items).toHaveLength(total);
  const current = items.filter((item) => item.getAttribute('aria-current') === 'step');
  expect(current).toHaveLength(1);
  expect(current[0]).toBe(items[currentIndex]);
}

// Simulates picking a file through the hidden <input type="file"> — this
// codebase doesn't have @testing-library/user-event, so the file list is
// set directly the way RTL's own file-input recipe does.
function selectFile(file: File) {
  const input = document.getElementById('import-file-input') as HTMLInputElement;
  Object.defineProperty(input, 'files', { value: [file], configurable: true });
  fireEvent.change(input);
}

// The heading's text is split across an <abbr> for CSV/VCF (#3236), so RTL's
// getByText cannot match it; the accessible name joins the fragments again.
function uploadHeading() {
  return screen.getByRole('heading', { level: 3, name: /drag and drop a csv or vcf/i });
}

// T96: the backend always emits merge_diff/batch_duplicate_of on preview rows
// (the Go struct has no omitempty on them), so every fixture carries them —
// mirroring what a real ImportPreviewResponse looks like on the wire.
function row(
  overrides: Partial<ImportRowPreview> & { parsed_contact: ImportRowPreview['parsed_contact'] },
): ImportRowPreview {
  return {
    row_index: 0,
    validation_errors: [],
    duplicate_match: null,
    suggested_action: 'add',
    merge_diff: null,
    batch_duplicate_of: null,
    ...overrides,
  };
}

function dupMatch(overrides: Partial<DuplicateMatch>): DuplicateMatch {
  return {
    existing_contact_id: 9,
    existing_firstname: '',
    existing_lastname: '',
    existing_email: '',
    existing_phone: '',
    match_reason: 'email',
    ...overrides,
  };
}

// Loads a VCF-based preview with the given rows.
async function loadPreview(rows: ImportRowPreview[]) {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-test',
    rows,
    total_rows: rows.length,
    valid_rows: rows.filter((r) => r.validation_errors.length === 0).length,
    duplicate_count: rows.filter((r) => r.duplicate_match).length,
    error_count: rows.filter((r) => r.validation_errors.length > 0).length,
  });
  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  await waitFor(() => expect(screen.getByText('Resolve all as merged')).toBeInTheDocument());
}

test('shows the upload dropzone by default', () => {
  renderDialog();
  expect(uploadHeading()).toBeInTheDocument();
});

test('rejects an unsupported file extension before calling the API', async () => {
  renderDialog();
  const file = new File(['not a contact'], 'notes.txt', { type: 'text/plain' });
  selectFile(file);

  await waitFor(() =>
    expect(screen.getByText(/please select a valid csv file/i)).toBeInTheDocument(),
  );
  expect(uploadCSVForImport).not.toHaveBeenCalled();
  expect(uploadVCFForImport).not.toHaveBeenCalled();
});

// Issue #2910: axe's heading-order rule expects h2 -> h3. The upload prompt
// used to render as an h6 (Typography variant="h6"), skipping three levels.
test('the upload heading is an h3 under the dialog title', () => {
  renderDialog();

  const title = screen.getByRole('heading', { level: 2, name: 'Import contacts' });
  const heading = uploadHeading();
  expect(title.compareDocumentPosition(heading) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
});

test('CSV upload walks through mapping, preview, and confirm', async () => {
  vi.mocked(uploadCSVForImport).mockResolvedValue({
    session_id: 'sess-1',
    headers: ['Name', 'Email'],
    suggested_mappings: [
      { csv_column: 'Name', contact_field: 'firstname', group: 0 },
      { csv_column: 'Email', contact_field: 'email', group: 0 },
    ],
    row_count: 1,
    sample_data: [['Ada Lovelace', 'ada@example.com']],
  });
  vi.mocked(getImportPreview).mockResolvedValue({
    session_id: 'sess-1',
    rows: [row({ parsed_contact: { firstname: 'Ada', lastname: '', email: 'ada@example.com' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
  });
  vi.mocked(confirmImport).mockResolvedValue({
    total_processed: 1,
    created: 1,
    updated: 0,
    skipped: 0,
    errors: [],
    issues: [],
  });

  const onImportComplete = vi.fn();
  renderDialog({ onImportComplete });

  expectStepperStep(4, 0);

  selectFile(
    new File(['Name,Email\nAda Lovelace,ada@example.com'], 'contacts.csv', { type: 'text/csv' }),
  );

  // Mapping step: the CSV column headers and suggested mappings render.
  await waitFor(() => expect(screen.getByText('Name')).toBeInTheDocument());
  expect(screen.getAllByText('Email').length).toBeGreaterThanOrEqual(1);
  expect(uploadCSVForImport).toHaveBeenCalledTimes(1);
  expectStepperStep(4, 1);

  fireEvent.click(screen.getByRole('button', { name: /continue/i }));

  // Preview step: summary chips reflect the one row to create.
  await waitFor(() => expect(screen.getByText('1 to create')).toBeInTheDocument());
  expect(getImportPreview).toHaveBeenCalledWith('sess-1', [
    { csv_column: 'Name', contact_field: 'firstname', group: 0 },
    { csv_column: 'Email', contact_field: 'email', group: 0 },
  ]);
  expectStepperStep(4, 2);

  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));

  // Result step: created/updated/skipped counts, and the caller is notified.
  await waitFor(() => expect(screen.getByText('1 contact created')).toBeInTheDocument());
  expect(confirmImport).toHaveBeenCalledWith('sess-1', [{ row_index: 0, action: 'add' }]);
  expect(onImportComplete).toHaveBeenCalled();
  expectStepperStep(4, 3);
});

test('mapping step blocks Continue until at least one column is mapped', async () => {
  vi.mocked(uploadCSVForImport).mockResolvedValue({
    session_id: 'sess-2',
    headers: ['Col A'],
    suggested_mappings: [{ csv_column: 'Col A', contact_field: '', group: 0 }],
    row_count: 1,
    sample_data: [['x']],
  });

  renderDialog();
  selectFile(new File(['Col A\nx'], 'contacts.csv', { type: 'text/csv' }));

  await waitFor(() => expect(screen.getByText('Col A')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /continue/i }));

  await waitFor(() =>
    expect(screen.getByText(/please map at least one column/i)).toBeInTheDocument(),
  );
  expect(getImportPreview).not.toHaveBeenCalled();
});

test('VCF upload skips the mapping step and goes straight to preview', async () => {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-vcf',
    rows: [row({ parsed_contact: { firstname: 'Grace', lastname: 'Hopper', email: '' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
  });

  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));

  await waitFor(() => expect(screen.getByText('1 to create')).toBeInTheDocument());
  expect(uploadVCFForImport).toHaveBeenCalledTimes(1);
  expect(getImportPreview).not.toHaveBeenCalled();
});

// --- issue #514: custom-fields promotion step ------------------------------------

// Renders a VCF preview whose first row carries the given X-* candidates.
async function loadVcfWithCandidates(
  candidates: ImportRowPreview['custom_field_candidates'],
  fieldDefinitions: { id: string; label: string; target?: string }[] = [],
) {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-cf',
    rows: [
      row({
        parsed_contact: { firstname: 'Grace', lastname: 'Hopper', email: 'grace@example.com' },
        custom_field_candidates: candidates,
      }),
    ],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
  });
  vi.mocked(getFieldDefinitions).mockResolvedValue({
    field_definitions: fieldDefinitions as never,
    total: fieldDefinitions.length,
    next_cursor: '',
    limit: 100,
  });
  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  await waitFor(() => expect(screen.getByText('x-hometown')).toBeInTheDocument());
}

test('VCF with X- properties shows the promotion step before preview', async () => {
  await loadVcfWithCandidates([{ name: 'x-hometown', value: 'Springfield' }]);

  // The discovered property, its sample value, and the default
  // keep-as-passthrough decision render (MUI Select only mounts the selected
  // option while closed).
  expect(screen.getByText('Springfield')).toBeInTheDocument();
  expect(screen.getByText('Keep as passthrough')).toBeInTheDocument();

  // The other promotion options are offered.
  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  expect(await screen.findByRole('option', { name: /^Map to existing field/ })).toBeInTheDocument();
  expect(screen.getByRole('option', { name: 'Create new field' })).toBeInTheDocument();
  // Close the menu (selecting the current value) so the actions row is usable.
  fireEvent.click(screen.getByRole('option', { name: 'Keep as passthrough' }));

  // Advancing lands on the preview/review step.
  fireEvent.click(screen.getByRole('button', { name: /continue/i }));
  await waitFor(() => expect(screen.getByText('1 to create')).toBeInTheDocument());
});

test('a projection-matched property pre-selects "map to existing field"', async () => {
  await loadVcfWithCandidates(
    [
      {
        name: 'x-hometown',
        value: 'Springfield',
        matched_definition_id: 'def-1',
        matched_definition_label: 'Hometown',
      },
    ],
    [{ id: 'def-1', label: 'Hometown' }],
  );

  // The map-to-existing dropdown is shown with the matched definition loaded.
  await waitFor(() => expect(screen.getByText('Hometown')).toBeInTheDocument());
});

// Issue #2567: an imported value is keyed to the contact, so only definitions
// that apply to contacts may be offered for "map to existing field".
test('map to existing field lists only contact-target definitions', async () => {
  await loadVcfWithCandidates(
    [{ name: 'x-hometown', value: 'Springfield' }],
    [
      { id: 'def-c', label: 'Hometown', target: 'contact' },
      { id: 'def-o', label: 'Org size', target: 'organisation' },
      { id: 'def-p', label: 'Cabin colour', target: 'place' },
      { id: 'def-t', label: 'Pet breed', target: 'pet' },
    ],
  );

  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  fireEvent.click(await screen.findByRole('option', { name: /^Map to existing field/ }));
  fireEvent.mouseDown(await screen.findByLabelText('x-hometown field'));

  expect(await screen.findByRole('option', { name: 'Hometown' })).toBeInTheDocument();
  expect(screen.queryByRole('option', { name: 'Org size' })).not.toBeInTheDocument();
  expect(screen.queryByRole('option', { name: 'Cabin colour' })).not.toBeInTheDocument();
  expect(screen.queryByRole('option', { name: 'Pet breed' })).not.toBeInTheDocument();
});

test('map to existing field is unavailable when only entity definitions exist', async () => {
  await loadVcfWithCandidates(
    [{ name: 'x-hometown', value: 'Springfield' }],
    [{ id: 'def-o', label: 'Org size', target: 'organisation' }],
  );

  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  const option = await screen.findByRole('option', { name: /^Map to existing field/ });
  expect(option).toHaveAttribute('aria-disabled', 'true');
});

// Issue #2909: a "map" decision with no field chosen must not reach Apply.
// Continue is disabled, and the field select shows an inline error.
test('Continue is blocked until a map decision names a field', async () => {
  await loadVcfWithCandidates(
    [{ name: 'x-hometown', value: 'Springfield' }],
    [{ id: 'def-1', label: 'Hometown', target: 'contact' }],
  );

  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  fireEvent.click(await screen.findByRole('option', { name: /^Map to existing field/ }));

  const field = await screen.findByLabelText('x-hometown field');
  expect(field).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByText('Choose a field, or pick another action')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /continue/i })).toBeDisabled();

  fireEvent.mouseDown(field);
  fireEvent.click(await screen.findByRole('option', { name: 'Hometown' }));

  expect(screen.queryByText('Choose a field, or pick another action')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: /continue/i })).toBeEnabled();
});

// Issue #2909: only a "map" decision without a definition blocks Continue; the
// other actions never carry one and must not strand the step.
test('Continue follows the map decision when it changes to another action', async () => {
  await loadVcfWithCandidates(
    [{ name: 'x-hometown', value: 'Springfield' }],
    [{ id: 'def-1', label: 'Hometown', target: 'contact' }],
  );

  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  fireEvent.click(await screen.findByRole('option', { name: /^Map to existing field/ }));
  expect(screen.getByRole('button', { name: /continue/i })).toBeDisabled();

  // "Create new field" has no definition yet, but it is not a map decision.
  fireEvent.mouseDown(screen.getByLabelText('x-hometown action'));
  fireEvent.click(await screen.findByRole('option', { name: 'Create new field' }));
  expect(screen.getByRole('button', { name: /continue/i })).toBeEnabled();
  expect(screen.queryByLabelText('x-hometown field')).not.toBeInTheDocument();

  // Passthrough is likewise complete.
  fireEvent.mouseDown(screen.getByLabelText('x-hometown action'));
  fireEvent.click(await screen.findByRole('option', { name: 'Keep as passthrough' }));
  expect(screen.getByRole('button', { name: /continue/i })).toBeEnabled();
});

// Issue #2909: the guard considers every candidate, not just the first.
test('one incomplete map among several decisions still blocks Continue', async () => {
  await loadVcfWithCandidates(
    [
      { name: 'x-hometown', value: 'Springfield' },
      { name: 'x-nickname', value: 'Speed' },
    ],
    [{ id: 'def-1', label: 'Hometown', target: 'contact' }],
  );

  // A complete map plus a create decision: Continue is allowed.
  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  fireEvent.click(await screen.findByRole('option', { name: /^Map to existing field/ }));
  fireEvent.mouseDown(await screen.findByLabelText('x-hometown field'));
  fireEvent.click(await screen.findByRole('option', { name: 'Hometown' }));
  fireEvent.mouseDown(await screen.findByLabelText('x-nickname action'));
  fireEvent.click(await screen.findByRole('option', { name: 'Create new field' }));
  expect(screen.getByRole('button', { name: /continue/i })).toBeEnabled();

  // Now the second row is a map without a field: blocked again.
  fireEvent.mouseDown(await screen.findByLabelText('x-nickname action'));
  fireEvent.click(await screen.findByRole('option', { name: /^Map to existing field/ }));
  expect(screen.getByRole('button', { name: /continue/i })).toBeDisabled();
  expect(screen.getAllByText('Choose a field, or pick another action')).toHaveLength(1);
});

test('confirm sends the promotion decisions as field_mappings', async () => {
  vi.mocked(confirmVCFImport).mockResolvedValue({
    total_processed: 1,
    created: 1,
    updated: 0,
    skipped: 0,
    errors: [],
    issues: [],
  });
  await loadVcfWithCandidates([{ name: 'x-hometown', value: 'Springfield' }]);

  // Promote the discovered property to a new "Birthplace" text field.
  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  fireEvent.click(await screen.findByRole('option', { name: 'Create new field' }));
  const labelInput = await screen.findByLabelText('x-hometown label');
  fireEvent.change(labelInput, { target: { value: 'Birthplace' } });
  fireEvent.mouseDown(await screen.findByLabelText('x-hometown type'));
  fireEvent.click(await screen.findByRole('option', { name: 'String' }));

  fireEvent.click(screen.getByRole('button', { name: /continue/i }));
  await waitFor(() => expect(screen.getByText('1 to create')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));
  await waitFor(() => expect(confirmVCFImport).toHaveBeenCalled());

  expect(confirmVCFImport).toHaveBeenCalledWith(
    'sess-cf',
    [{ row_index: 0, action: 'add' }],
    [
      {
        property_name: 'x-hometown',
        action: 'create',
        field_definition_id: '',
        label: 'Birthplace',
        type: 'string',
      },
    ],
  );
});

test('unmatched properties default to keep-as-passthrough on confirm', async () => {
  vi.mocked(confirmVCFImport).mockResolvedValue({
    total_processed: 1,
    created: 1,
    updated: 0,
    skipped: 0,
    errors: [],
    issues: [],
  });
  await loadVcfWithCandidates([{ name: 'x-hometown', value: 'Springfield' }]);

  fireEvent.click(screen.getByRole('button', { name: /continue/i }));
  await waitFor(() => expect(screen.getByText('1 to create')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));

  await waitFor(() => expect(confirmVCFImport).toHaveBeenCalled());
  expect(confirmVCFImport).toHaveBeenCalledWith(
    'sess-cf',
    [{ row_index: 0, action: 'add' }],
    [
      {
        property_name: 'x-hometown',
        action: 'ignore',
        field_definition_id: '',
        label: 'Hometown',
        type: 'text',
      },
    ],
  );
});

// T96: a row that matches an existing record shows the match, defaults to
// Merge, and the conflict heading counts it as one remaining.
test('a duplicate row defaults to Merge, shows the match, and renders the diff', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Bob', lastname: 'Smith', email: 'bob@example.com' },
      duplicate_match: dupMatch({
        existing_firstname: 'Bob',
        existing_lastname: 'Smith',
        existing_email: 'bob@example.com',
      }),
      suggested_action: 'update',
      merge_diff: {
        updated: [
          { field: 'job_title', label: 'Job Title', old: 'Engineer', new: 'Staff Engineer' },
        ],
        added: [{ kind: 'phone', value: '+15559998888' }],
      },
    }),
  ]);

  // The match line and the conflict heading (an h3 under the dialog's h2 —
  // issue #2910's heading-order fix).
  expect(screen.getByText(/Matches: Bob Smith/)).toBeInTheDocument();
  expect(
    screen.getByRole('heading', { level: 3, name: /resolve conflicts? \(1 remaining\)/i }),
  ).toBeInTheDocument();

  // The diff describes exactly what Merge will do.
  expect(screen.getByText(/\+ new phone: \+15559998888/)).toBeInTheDocument();
  expect(screen.getByText('Job title: Engineer → Staff Engineer')).toBeInTheDocument();

  // The row defaults to Merge, and Apply decisions reports one decision.
  expect(screen.getByRole('button', { name: /apply decision \(1\)/i })).toBeInTheDocument();
  expect(screen.getByText('1 to update')).toBeInTheDocument();
});

test('an online service addition is labelled Online profile', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Bob', lastname: 'Smith', email: 'bob@example.com' },
      duplicate_match: dupMatch({
        existing_firstname: 'Bob',
        existing_lastname: 'Smith',
        existing_email: 'bob@example.com',
      }),
      suggested_action: 'update',
      merge_diff: {
        updated: [],
        added: [{ kind: 'online_service', value: 'Instagram: alice' }],
      },
    }),
  ]);

  expect(screen.getByText('+ new Online profile: Instagram: alice')).toBeInTheDocument();
  expect(screen.queryByText(/online_service/)).not.toBeInTheDocument();
});

test('resolving every conflict zeroes the remaining count', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Bob', lastname: 'Smith', email: 'bob@example.com' },
      duplicate_match: dupMatch({
        existing_firstname: 'Bob',
        existing_lastname: 'Smith',
        existing_email: 'bob@example.com',
      }),
      suggested_action: 'update',
      merge_diff: { updated: [{ field: 'job', label: 'Job', old: 'A', new: 'B' }], added: [] },
    }),
  ]);
  expect(screen.getByText('Resolve conflict (1 remaining)')).toBeInTheDocument();

  // Explicitly choose Discard New: the conflict is now resolved.
  fireEvent.click(screen.getByRole('button', { name: /discard new/i }));
  expect(screen.getByText('1 to skip')).toBeInTheDocument();
  // The heading switches to the all-resolved copy, never the "no matches"
  // claim (the row still matched something), and is an h3 (issue #2910).
  expect(
    screen.getByRole('heading', { level: 3, name: /all conflicts resolved — review/i }),
  ).toBeInTheDocument();
});

// T96: a row that duplicates an EARLIER row of the same import is flagged with
// the source row, defaults to Discard New, and has no Merge button (there is
// no existing record to merge into).
test('within-batch duplicates are flagged, default to Discard, and cannot merge', async () => {
  await loadPreview([
    row({ parsed_contact: { firstname: 'Jane', lastname: 'Smith', email: 'jane@example.com' } }),
    row({
      row_index: 1,
      parsed_contact: { firstname: 'Jane', lastname: 'Smith', email: 'jane@example.com' },
      suggested_action: 'skip',
      batch_duplicate_of: 0,
    }),
  ]);

  expect(screen.getByText('Duplicates row 1 of this import')).toBeInTheDocument();
  // The twin defaults to Discard New; the first occurrence stays Keep Both.
  expect(screen.getByText('1 to create')).toBeInTheDocument();
  expect(screen.getByText('1 to skip')).toBeInTheDocument();

  // Neither the batch twin nor the new row has a mergeable target, so Merge
  // is not offered at all (#2185).
  expect(screen.queryByRole('button', { name: /^merge$/i })).not.toBeInTheDocument();
});

test('an upload failure surfaces the error without advancing the step', async () => {
  vi.mocked(uploadCSVForImport).mockRejectedValue(new UserFacingError('server exploded'));

  renderDialog();
  selectFile(new File(['a,b'], 'contacts.csv', { type: 'text/csv' }));

  await waitFor(() => expect(screen.getByText('server exploded')).toBeInTheDocument());
  // Still on the upload step — the dropzone is still showing.
  expect(uploadHeading()).toBeInTheDocument();
});

// #2688 / backend #2814: a binary file renamed .csv is refused with the reason
// import_csv_not_text; the dialog shows the localized sentence, not the server's English.
test('a non-text file renamed .csv shows the localized import_csv_not_text message', async () => {
  vi.mocked(uploadCSVForImport).mockRejectedValue(
    new ApiError(
      'file is not a text CSV',
      'INVALID_INPUT',
      400,
      undefined,
      'req-1',
      'import_csv_not_text',
    ),
  );

  renderDialog();
  selectFile(new File([new Uint8Array([137, 80, 78, 71, 0, 1])], 'contacts.csv'));

  expect(
    await screen.findByText(
      'This file is not a plain-text CSV file. Export it again as CSV (UTF-8) and try again.',
    ),
  ).toBeInTheDocument();
  expect(screen.queryByText('file is not a text CSV')).not.toBeInTheDocument();
  // Still on the upload step.
  expect(uploadHeading()).toBeInTheDocument();
});

test('a preview-generation failure surfaces the error and leaves the mapping step in place', async () => {
  vi.mocked(uploadCSVForImport).mockResolvedValue({
    session_id: 'sess-3',
    headers: ['Name'],
    suggested_mappings: [{ csv_column: 'Name', contact_field: 'firstname', group: 0 }],
    row_count: 1,
    sample_data: [['Ada Lovelace']],
  });
  vi.mocked(getImportPreview).mockRejectedValue(new UserFacingError('preview generation blew up'));

  renderDialog();
  selectFile(new File(['Name\nAda Lovelace'], 'contacts.csv', { type: 'text/csv' }));

  await waitFor(() => expect(screen.getByText('Name')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /continue/i }));

  await waitFor(() => expect(screen.getByText('preview generation blew up')).toBeInTheDocument());
  // Still on the mapping step -- the column mapping UI is still showing, not
  // the preview summary chips.
  expect(screen.getByRole('button', { name: /continue/i })).toBeInTheDocument();
  expect(screen.queryByText(/to create/)).not.toBeInTheDocument();
});

test('a confirm-import failure surfaces the error and stays on the preview step', async () => {
  vi.mocked(uploadCSVForImport).mockResolvedValue({
    session_id: 'sess-4',
    headers: ['Name'],
    suggested_mappings: [{ csv_column: 'Name', contact_field: 'firstname', group: 0 }],
    row_count: 1,
    sample_data: [['Ada Lovelace']],
  });
  vi.mocked(getImportPreview).mockResolvedValue({
    session_id: 'sess-4',
    rows: [row({ parsed_contact: { firstname: 'Ada', lastname: '', email: '' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
  });
  vi.mocked(confirmImport).mockRejectedValue(new UserFacingError('confirm blew up'));

  renderDialog();
  selectFile(new File(['Name\nAda Lovelace'], 'contacts.csv', { type: 'text/csv' }));
  await waitFor(() => expect(screen.getByText('Name')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /continue/i }));

  await waitFor(() => expect(screen.getByText('1 to create')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));

  await waitFor(() => expect(screen.getByText('confirm blew up')).toBeInTheDocument());
  // Still on the preview step -- the summary chip is still showing, not the
  // result step's created/updated counts.
  expect(screen.getByText('1 to create')).toBeInTheDocument();
});

// isConflictRow's false branch: a row with neither a duplicate_match nor a
// batch_duplicate_of is not a conflict, so the "everything will be added as
// new" copy renders instead of a conflict heading.
test('a plain new row with no match renders the no-conflicts copy, not a conflict heading', async () => {
  await loadPreview([
    row({ parsed_contact: { firstname: 'Nobody', lastname: 'Special', email: '' } }),
  ]);

  expect(
    screen.getByText('No duplicate matches — everything below will be added as new.'),
  ).toBeInTheDocument();
  expect(screen.queryByText(/Resolve conflicts/)).not.toBeInTheDocument();
  expect(screen.queryByText(/all conflicts resolved/i)).not.toBeInTheDocument();
});

// ImportMergeDiffSummary's empty-diff branch: a duplicate match whose
// merge_diff carries no updated/added entries means Merge would be a no-op.
test('a duplicate with an empty merge_diff shows the no-changes copy', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Bob', lastname: 'Smith', email: 'bob@example.com' },
      duplicate_match: dupMatch({ existing_firstname: 'Bob', existing_lastname: 'Smith' }),
      suggested_action: 'update',
      merge_diff: { updated: [], added: [] },
    }),
  ]);

  expect(screen.getByText('No changes — the records already match.')).toBeInTheDocument();
});

// The bulk actions must only ever touch rows without validation errors --
// an errored row's action is fixed and neither "Resolve all as merged" nor
// "Skip all" may reassign it, even when its (unusual but structurally valid)
// suggested_action differs from what the bulk action would otherwise apply.
test('accept-all and skip-all leave rows with validation errors untouched', async () => {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-guard',
    rows: [
      row({
        parsed_contact: { firstname: 'Valid', lastname: '', email: '' },
        suggested_action: 'add',
      }),
      row({
        row_index: 1,
        parsed_contact: { firstname: 'Broken', lastname: '', email: 'not-an-email' },
        validation_errors: ['invalid email'],
        suggested_action: 'update',
      }),
    ],
    total_rows: 2,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 1,
  });

  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  await waitFor(() => expect(screen.getByText('1 to create')).toBeInTheDocument());
  // The errored row's fixed "update" action is already reflected in the summary.
  expect(screen.getByText('1 to update')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /skip all/i }));
  // The valid row flips to skip; the errored row's "update" count is untouched.
  expect(screen.getByText('1 to update')).toBeInTheDocument();
  expect(screen.getByText('1 to skip')).toBeInTheDocument();
  expect(screen.queryByText('2 to skip')).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /resolve all as merged/i }));
  // The valid row returns to its own suggested action; the errored row is
  // still untouched at "update".
  expect(screen.getByText('1 to create')).toBeInTheDocument();
  expect(screen.getByText('1 to update')).toBeInTheDocument();
});

// T56 bulk controls, renamed for T96: "Resolve all as merged" applies each
// valid row's own suggested action (add for new, merge for duplicates, skip
// for within-batch duplicates) in one click, and "Skip all" marks every valid
// row as skip — both leave errored rows alone.
test('resolve all as merged applies each row suggested action', async () => {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-bulk',
    rows: [
      row({ parsed_contact: { firstname: 'New', lastname: 'One', email: '' } }),
      row({
        row_index: 1,
        parsed_contact: { firstname: 'Dup', lastname: 'Two', email: '' },
        duplicate_match: dupMatch({
          existing_firstname: 'Dup',
          existing_lastname: 'Two',
          match_reason: 'name',
        }),
        suggested_action: 'update',
      }),
      row({
        row_index: 2,
        parsed_contact: { firstname: 'Bad', lastname: '', email: 'not-an-email' },
        validation_errors: ['bad email'],
        suggested_action: 'skip',
      }),
    ],
    total_rows: 3,
    valid_rows: 2,
    duplicate_count: 1,
    error_count: 1,
  });
  vi.mocked(confirmVCFImport).mockResolvedValue({
    total_processed: 2,
    created: 1,
    updated: 1,
    skipped: 0,
    errors: [],
    issues: [],
  });

  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  await waitFor(() => expect(screen.getByText('1 to create')).toBeInTheDocument());

  // First flatten every valid row to skip, then Resolve all must revert them
  // to their suggested actions — proving the bulk action actually rewrites
  // the per-row state rather than being a no-op on the initial defaults.
  fireEvent.click(screen.getByRole('button', { name: /skip all/i }));
  expect(screen.getByText('3 to skip')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /resolve all as merged/i }));
  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));

  await waitFor(() => expect(confirmVCFImport).toHaveBeenCalled());
  const actions = vi.mocked(confirmVCFImport).mock.calls[0][1];
  expect(actions).toEqual([
    { row_index: 0, action: 'add' },
    { row_index: 1, action: 'update' },
    { row_index: 2, action: 'skip' },
  ]);
});

test('skip all marks every valid row as skip', async () => {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-skipall',
    rows: [
      row({ parsed_contact: { firstname: 'A', lastname: '', email: '' } }),
      row({ row_index: 1, parsed_contact: { firstname: 'B', lastname: '', email: '' } }),
    ],
    total_rows: 2,
    valid_rows: 2,
    duplicate_count: 0,
    error_count: 0,
  });
  vi.mocked(confirmVCFImport).mockResolvedValue({
    total_processed: 2,
    created: 0,
    updated: 0,
    skipped: 2,
    errors: [],
    issues: [],
  });

  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  await waitFor(() => expect(screen.getByText('2 to create')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /skip all/i }));
  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));

  await waitFor(() => expect(confirmVCFImport).toHaveBeenCalled());
  const actions = vi.mocked(confirmVCFImport).mock.calls[0][1];
  expect(actions).toEqual([
    { row_index: 0, action: 'skip' },
    { row_index: 1, action: 'skip' },
  ]);
});

// T56: the preview is paginated client-side, so a full address-book import
// mounts only one page of decision cards at a time.
test('paginates a preview larger than one page', async () => {
  const rows = Array.from({ length: 45 }, (_, i) =>
    row({ row_index: i, parsed_contact: { firstname: `C${i}`, lastname: '', email: '' } }),
  );
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-page',
    rows,
    total_rows: 45,
    valid_rows: 45,
    duplicate_count: 0,
    error_count: 0,
  });

  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));

  await waitFor(() => expect(screen.getByText('45 to create')).toBeInTheDocument());
  // Only the first page's rows render.
  expect(screen.getByText('C0')).toBeInTheDocument();
  expect(screen.queryByText('C20')).not.toBeInTheDocument();

  // Advance to page 2 and confirm the next window renders.
  fireEvent.click(screen.getByRole('button', { name: /next page/i }));
  await waitFor(() => expect(screen.getByText('C20')).toBeInTheDocument());
  expect(screen.queryByText('C0')).not.toBeInTheDocument();
});

// Issue #164: the W3C Contact Picker button is offered only where the browser
// implements it, and its selection is uploaded as a VCF through the normal path.
function stubContactPicker(select: () => Promise<unknown[]>) {
  Object.defineProperty(navigator, 'contacts', {
    configurable: true,
    value: { getProperties: async () => ['name', 'email', 'tel'], select },
  });
  vi.stubGlobal('ContactsManager', class {});
}

afterEach(() => {
  Reflect.deleteProperty(navigator, 'contacts');
  vi.unstubAllGlobals();
});

test('hides the device-contacts button when the Contact Picker is unsupported', () => {
  renderDialog();
  expect(screen.queryByText("Pick from this device's contacts")).toBeNull();
});

test('device-contacts button uploads the picked contacts as a VCF', async () => {
  stubContactPicker(async () => [{ name: ['Grace Hopper'], email: ['grace@navy.test'] }]);
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-picker',
    rows: [row({ parsed_contact: { firstname: 'Grace', lastname: 'Hopper', email: '' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
  });
  renderDialog();
  fireEvent.click(screen.getByText("Pick from this device's contacts"));

  await waitFor(() => expect(screen.getByText('1 to create')).toBeInTheDocument());
  const uploaded = vi.mocked(uploadVCFForImport).mock.calls[0][0];
  expect(uploaded.name).toBe('device-contacts.vcf');
  expect(await uploaded.text()).toContain('FN:Grace Hopper');
});

test('cancelling the picker uploads nothing and shows no error', async () => {
  const select = vi.fn(async () => {
    throw new DOMException('dismissed', 'AbortError');
  });
  stubContactPicker(select);
  renderDialog();
  fireEvent.click(screen.getByText("Pick from this device's contacts"));
  // Prove the cancel path actually ran (an absence check alone also passes
  // when the click never reached the picker), then let it finish: the whole
  // path is promise continuations, which drain before a 0 ms macrotask.
  await waitFor(() => expect(select).toHaveBeenCalledTimes(1));
  await new Promise((r) => setTimeout(r, 0));
  expect(uploadVCFForImport).not.toHaveBeenCalled();
  expect(screen.queryByText("Couldn't read the selected contacts.")).toBeNull();
});

test('a picker failure shows an error', async () => {
  stubContactPicker(async () => {
    throw new DOMException('blocked', 'SecurityError');
  });
  renderDialog();
  fireEvent.click(screen.getByText("Pick from this device's contacts"));
  expect(await screen.findByText("Couldn't read the selected contacts.")).toBeInTheDocument();
});

test('fixed circles/tags are sent on preview and confirm and summarised (issue #2000)', async () => {
  vi.mocked(uploadCSVForImport).mockResolvedValue({
    session_id: 'sess-fx',
    headers: ['Name'],
    suggested_mappings: [{ csv_column: 'Name', contact_field: 'firstname', group: 0 }],
    row_count: 1,
    sample_data: [['Ada']],
  });
  vi.mocked(getImportPreview).mockResolvedValue({
    session_id: 'sess-fx',
    rows: [row({ parsed_contact: { firstname: 'Ada', lastname: '', email: '' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
    fixed_assignment: {
      circles: [{ id: 'c-1', name: 'Conference' }],
      tags: [{ id: 't-1', name: 'imported' }],
      contact_count: 1,
      membership_count: 2,
    },
  });
  vi.mocked(confirmImport).mockResolvedValue({
    total_processed: 1,
    created: 1,
    updated: 0,
    skipped: 0,
    errors: [],
    issues: [],
  });
  renderDialog();
  selectFile(new File(['Name\nAda'], 'contacts.csv', { type: 'text/csv' }));

  await waitFor(() => expect(screen.getByText('pick fixed groups')).toBeInTheDocument());
  fireEvent.click(screen.getByText('pick fixed groups'));
  fireEvent.click(screen.getByRole('button', { name: /continue/i }));

  await waitFor(() => expect(screen.getByText(/Conference, imported/)).toBeInTheDocument());
  expect(getImportPreview).toHaveBeenCalledWith(
    'sess-fx',
    [{ csv_column: 'Name', contact_field: 'firstname', group: 0 }],
    { assign_circle_ids: ['c-1'], assign_tag_ids: ['t-1'] },
  );

  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));
  await waitFor(() => expect(confirmImport).toHaveBeenCalled());
  expect(confirmImport).toHaveBeenCalledWith('sess-fx', [{ row_index: 0, action: 'add' }], {
    assign_circle_ids: ['c-1'],
    assign_tag_ids: ['t-1'],
  });
});

// --- #2184 / #2185: summary badges as filters, per-row actions by kind ---

// One new contact, one DB duplicate (defaults to update), one within-batch
// duplicate (defaults to skip) and one invalid card.
async function loadMixedPreview() {
  await loadPreview([
    row({ parsed_contact: { firstname: 'Newbie', lastname: 'One', email: 'new@example.com' } }),
    row({
      row_index: 1,
      parsed_contact: { firstname: 'Bob', lastname: 'Smith', email: 'bob@example.com' },
      duplicate_match: dupMatch({ existing_firstname: 'Bob', existing_lastname: 'Smith' }),
      suggested_action: 'update',
    }),
    row({
      row_index: 2,
      parsed_contact: { firstname: 'Twin', lastname: 'Two', email: 'new@example.com' },
      suggested_action: 'skip',
      batch_duplicate_of: 0,
    }),
    row({
      row_index: 3,
      parsed_contact: { firstname: 'Broken', lastname: '', email: 'nope' },
      validation_errors: ['invalid email'],
      suggested_action: 'skip',
    }),
  ]);
}

function visibleNames() {
  return ['Newbie One', 'Bob Smith', 'Twin Two', 'Broken'].filter(
    (n) => screen.queryByText(n) !== null,
  );
}

// Each row card is a labelled group so tests (and screen readers) can scope to it.
function card(name: string) {
  return screen.getByRole('group', { name });
}

test('clicking a summary badge filters the rows and clicking it again clears the filter', async () => {
  await loadMixedPreview();
  expect(visibleNames()).toHaveLength(4);

  const create = screen.getByRole('button', { name: '1 to create' });
  expect(create).toHaveAttribute('aria-pressed', 'false');
  fireEvent.click(create);
  expect(create).toHaveAttribute('aria-pressed', 'true');
  expect(visibleNames()).toEqual(['Newbie One']);
  fireEvent.click(create);
  expect(create).toHaveAttribute('aria-pressed', 'false');
  expect(visibleNames()).toHaveLength(4);

  fireEvent.click(screen.getByRole('button', { name: '1 to update' }));
  expect(visibleNames()).toEqual(['Bob Smith']);

  // Switching badge replaces the filter rather than stacking.
  fireEvent.click(screen.getByRole('button', { name: '2 to skip' }));
  expect(visibleNames()).toEqual(['Twin Two', 'Broken']);

  fireEvent.click(screen.getByRole('button', { name: '1 with an error' }));
  expect(visibleNames()).toEqual(['Broken']);

  // The explicit "Show all" control clears too.
  fireEvent.click(screen.getByRole('button', { name: /show all/i }));
  expect(visibleNames()).toHaveLength(4);
  expect(screen.getByRole('button', { name: '1 with an error' })).toHaveAttribute(
    'aria-pressed',
    'false',
  );
});

test('a filtered list updates its badge counts as row actions change', async () => {
  await loadMixedPreview();
  fireEvent.click(screen.getByRole('button', { name: '1 to update' }));
  // Skipping the only update row empties the filtered list and moves counts.
  fireEvent.click(screen.getByRole('button', { name: /discard new/i }));
  expect(screen.getByRole('button', { name: '0 to update' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: '3 to skip' })).toBeInTheDocument();
  expect(screen.getByText(/no rows match/i)).toBeInTheDocument();
});

test('non-duplicate rows offer exactly Keep and Skip; duplicates offer Keep both, Merge, Discard new', async () => {
  await loadMixedPreview();
  const labels = (name: string) =>
    within(card(name))
      .getAllByRole('button')
      .map((b) => b.textContent);
  expect(labels('Newbie One')).toEqual(['Keep', 'Skip']);
  expect(labels('Bob Smith')).toEqual(['Keep both', 'Merge', 'Discard new']);
});

test('a within-batch duplicate offers Keep both and Discard new but no Merge', async () => {
  await loadMixedPreview();
  const labels = within(card('Twin Two'))
    .getAllByRole('button')
    .map((b) => b.textContent);
  expect(labels).toEqual(['Keep both', 'Discard new']);
});

test('the selected action is aria-pressed and Skip updates the to-skip count', async () => {
  await loadMixedPreview();
  const newbie = within(card('Newbie One'));
  expect(newbie.getByRole('button', { name: 'Keep' })).toHaveAttribute('aria-pressed', 'true');
  expect(newbie.getByRole('button', { name: 'Skip' })).toHaveAttribute('aria-pressed', 'false');
  expect(screen.getByRole('button', { name: '2 to skip' })).toBeInTheDocument();

  fireEvent.click(newbie.getByRole('button', { name: 'Skip' }));
  expect(newbie.getByRole('button', { name: 'Skip' })).toHaveAttribute('aria-pressed', 'true');
  expect(newbie.getByRole('button', { name: 'Keep' })).toHaveAttribute('aria-pressed', 'false');
  expect(screen.getByRole('button', { name: '3 to skip' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: '0 to create' })).toBeInTheDocument();

  // Duplicate row: Merge is selected by default.
  expect(within(card('Bob Smith')).getByRole('button', { name: 'Merge' })).toHaveAttribute(
    'aria-pressed',
    'true',
  );
});

test('the submitted payload keeps the existing add/update/skip shape', async () => {
  vi.mocked(confirmVCFImport).mockResolvedValue({
    total_processed: 4,
    created: 0,
    updated: 1,
    skipped: 3,
    errors: [],
    issues: [],
  });
  await loadMixedPreview();
  fireEvent.click(within(card('Newbie One')).getByRole('button', { name: 'Skip' }));
  fireEvent.click(within(card('Twin Two')).getByRole('button', { name: 'Keep both' }));
  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));

  await waitFor(() => expect(confirmVCFImport).toHaveBeenCalled());
  expect(vi.mocked(confirmVCFImport).mock.calls[0][1]).toEqual([
    { row_index: 0, action: 'skip' },
    { row_index: 1, action: 'update' },
    { row_index: 2, action: 'add' },
    { row_index: 3, action: 'skip' },
  ]);
});

// Issue #2186: an error row can be fixed in the review step instead of only
// being skipped; the fix travels as row_edits and the row is imported.
test('an error row can be fixed inline and is confirmed with a row edit', async () => {
  await loadPreview([
    row({
      row_index: 0,
      parsed_contact: { firstname: '', lastname: '', organization: 'Acme' },
      validation_errors: ['First name is required'],
      suggested_action: 'skip',
    }),
  ]);
  vi.mocked(confirmVCFImport).mockResolvedValue({
    total_processed: 1,
    created: 1,
    updated: 0,
    skipped: 0,
    errors: [],
    issues: [],
  });

  // Keep/Skip stay disabled until the row is fixed.
  expect(screen.getByRole('button', { name: 'Keep' })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'Fix this row' }));
  fireEvent.change(screen.getByLabelText('First name'), { target: { value: 'Acme Corp' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save fix' }));

  expect(screen.getByRole('button', { name: 'Keep' })).toBeEnabled();
  expect(screen.getByRole('button', { name: 'Keep' })).toHaveAttribute('aria-pressed', 'true');

  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));
  await waitFor(() => expect(confirmVCFImport).toHaveBeenCalled());
  expect(confirmVCFImport).toHaveBeenCalledWith(
    'sess-test',
    [{ row_index: 0, action: 'add' }],
    [],
    [{ row_index: 0, firstname: 'Acme Corp' }],
  );
});

// Issue #2187: the final report names each skipped/failed row with its reason
// and offers a CSV download.
test('the result step lists skipped and failed rows with reasons and offers a CSV', async () => {
  await loadPreview([row({ parsed_contact: { firstname: 'Ada' } })]);
  vi.mocked(confirmVCFImport).mockResolvedValue({
    total_processed: 2,
    created: 0,
    updated: 0,
    skipped: 2,
    errors: ['Row 2: Failed to create contact'],
    issues: [
      {
        row: 1,
        name: 'Ada Lovelace',
        email: 'ada@example.com',
        phone: '',
        status: 'skipped',
        reason: 'Invalid email format',
      },
      {
        row: 2,
        name: 'Bob',
        email: '',
        phone: '',
        status: 'failed',
        reason: 'Failed to create contact',
      },
    ],
  });
  const createObjectURL = vi.fn(() => 'blob:report');
  const revokeObjectURL = vi.fn();
  Object.assign(URL, { createObjectURL, revokeObjectURL });

  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));
  await waitFor(() => expect(screen.getByText('Rows not imported')).toBeInTheDocument());

  const table = screen.getByRole('table', { name: 'Rows not imported' });
  expect(within(table).getByText('Ada Lovelace')).toBeInTheDocument();
  expect(within(table).getByText('Invalid email format')).toBeInTheDocument();
  expect(within(table).getByText('Failed to create contact')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Download as CSV' }));
  expect(createObjectURL).toHaveBeenCalledTimes(1);
  const blob = (createObjectURL.mock.calls[0] as unknown as [Blob])[0];
  expect(await blob.text()).toContain('Row,Name,Email,Phone,Status,Reason');
});

// --- issue #2183: empty "Map to existing field" list + unclear passthrough ---------

test('#2183: with no custom field definitions, "Map to existing field" is disabled and explains why', async () => {
  await loadVcfWithCandidates([{ name: 'x-hometown', value: 'Springfield' }]);

  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  const mapOption = await screen.findByRole('option', { name: /^Map to existing field/ });
  expect(mapOption).toHaveAttribute('aria-disabled', 'true');
  expect(screen.getByText(/You have no custom fields yet/)).toBeInTheDocument();
});

test('#2183: "Map to existing field" is enabled when definitions exist', async () => {
  await loadVcfWithCandidates(
    [{ name: 'x-hometown', value: 'Springfield' }],
    [{ id: 'def-1', label: 'Hometown' }],
  );

  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  const mapOption = await screen.findByRole('option', { name: /^Map to existing field/ });
  expect(mapOption).not.toHaveAttribute('aria-disabled', 'true');
  expect(screen.queryByText(/You have no custom fields yet/)).not.toBeInTheDocument();
});

test('#2183: each choice shows plain-language help, passthrough explained', async () => {
  await loadVcfWithCandidates([{ name: 'x-hometown', value: 'Springfield' }]);

  // Row-level help for the default (passthrough) choice.
  expect(screen.getByText(/Nothing is lost/)).toBeInTheDocument();

  fireEvent.mouseDown(await screen.findByLabelText('x-hometown action'));
  fireEvent.click(await screen.findByRole('option', { name: 'Create new field' }));
  expect(screen.getByText(/new searchable custom field/i)).toBeInTheDocument();
});

test('a CSV over the size limit is refused before any upload', async () => {
  renderDialog();
  const file = new File(['a,b'], 'big.csv', { type: 'text/csv' });
  Object.defineProperty(file, 'size', { value: 21 * 1024 * 1024 }); // limit: 20 MB CSV
  selectFile(file);

  expect(await screen.findByText(/file is too large/i)).toBeInTheDocument();
  expect(uploadCSVForImport).not.toHaveBeenCalled();
});

test('a VCF between the CSV and VCF limits is accepted (the limits differ per type)', async () => {
  vi.mocked(uploadVCFForImport).mockRejectedValue(new UserFacingError('stop here'));
  renderDialog();
  const file = new File(['BEGIN:VCARD'], 'big.vcf', { type: 'text/vcard' });
  Object.defineProperty(file, 'size', { value: 21 * 1024 * 1024 }); // over the CSV limit, under 50 MB
  selectFile(file);

  await waitFor(() => expect(uploadVCFForImport).toHaveBeenCalledTimes(1));
  expect(screen.queryByText(/file is too large/i)).toBeNull();
});

test('dropping a CSV on the dropzone uploads it; dragging highlights and leaving clears the highlight', async () => {
  vi.mocked(uploadCSVForImport).mockResolvedValue({
    session_id: 'sess-drop',
    headers: ['Name'],
    suggested_mappings: [{ csv_column: 'Name', contact_field: 'firstname', group: 0 }],
    row_count: 1,
    sample_data: [['Ada']],
  });
  renderDialog();
  // The drag events bubble from the label up to the dropzone's handlers.
  const target = uploadHeading();

  fireEvent.dragOver(target);
  fireEvent.dragLeave(target);

  const file = new File(['Name\nAda'], 'people.csv', { type: 'text/csv' });
  fireEvent.drop(target, { dataTransfer: { files: [file] } });
  await waitFor(() => expect(uploadCSVForImport).toHaveBeenCalledTimes(1));
  expect(vi.mocked(uploadCSVForImport).mock.calls[0][0]).toBe(file);
});

test('dropping something that is not a file does nothing', () => {
  renderDialog();
  fireEvent.drop(uploadHeading(), {
    dataTransfer: { files: [] },
  });
  expect(uploadCSVForImport).not.toHaveBeenCalled();
  expect(uploadVCFForImport).not.toHaveBeenCalled();
});

// #2595: the message used to hardcode "5MB" in every locale, ignoring the
// interpolated limit. The real server limits are 20 MB (CSV) and 50 MB (VCF).
function oversizeFile(name: string, bytes: number): File {
  const file = new File(['x'], name);
  Object.defineProperty(file, 'size', { value: bytes });
  return file;
}

test.each([
  ['en', 'contacts.csv', 20 * 1024 * 1024 + 1, ' 20MB'],
  ['en', 'contacts.vcf', 50 * 1024 * 1024 + 1, ' 50MB'],
  ['de', 'contacts.csv', 20 * 1024 * 1024 + 1, ' 20MB'],
  ['de', 'contacts.vcf', 50 * 1024 * 1024 + 1, ' 50MB'],
])('an oversize file names the real limit (%s, %s)', async (lng, name, bytes, expected) => {
  await i18n.changeLanguage(lng);
  try {
    renderDialog();
    selectFile(oversizeFile(name, bytes));
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain(expected);
    expect(alert.textContent).not.toContain('5MB');
    expect(uploadCSVForImport).not.toHaveBeenCalled();
    expect(uploadVCFForImport).not.toHaveBeenCalled();
  } finally {
    await i18n.changeLanguage('en');
  }
});

test('a CSV just under 20MB but over 5MB is not rejected as too large', async () => {
  vi.mocked(uploadCSVForImport).mockRejectedValue(new UserFacingError('server exploded'));
  renderDialog();
  selectFile(oversizeFile('contacts.csv', 6 * 1024 * 1024));
  await waitFor(() => expect(uploadCSVForImport).toHaveBeenCalledTimes(1));
});

// --- Issue #2661: keyboard-reachable file picker -------------------------

test('the upload step has a real, focusable "Choose file" button that opens the picker', () => {
  renderDialog();
  const choose = screen.getByRole('button', { name: /choose file/i });
  // A native <button> is in the tab order and activates on Enter/Space.
  expect(choose.tagName).toBe('BUTTON');
  expect(choose.tabIndex).toBeGreaterThanOrEqual(0);
  choose.focus();
  expect(document.activeElement).toBe(choose);

  const input = document.getElementById('import-file-input') as HTMLInputElement;
  const clicked = vi.spyOn(input, 'click');
  fireEvent.click(choose);
  // One picker opening, not two (the click must not also reach the drop zone).
  expect(clicked).toHaveBeenCalledTimes(1);
});

test('the Choose file button points at the supported-format instructions', () => {
  renderDialog();
  const choose = screen.getByRole('button', { name: /choose file/i });
  const describedBy = choose.getAttribute('aria-describedby');
  expect(describedBy).toBeTruthy();
  expect(document.getElementById(describedBy as string)?.textContent).toMatch(/CSV/);
});

test('drag and drop onto the zone still uploads', async () => {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-d',
    rows: [row({ parsed_contact: { firstname: 'Ada' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
  });
  renderDialog();
  const zone = uploadHeading().parentElement as HTMLElement;
  const file = new File(['BEGIN:VCARD\nEND:VCARD'], 'a.vcf', { type: 'text/vcard' });
  fireEvent.drop(zone, { dataTransfer: { files: [file] } });
  await waitFor(() => expect(uploadVCFForImport).toHaveBeenCalledWith(file));
});

// --- Issue #2674: named mapping selects ----------------------------------

async function loadMapping() {
  vi.mocked(uploadCSVForImport).mockResolvedValue({
    session_id: 'sess-1',
    headers: ['First Name', 'Email'],
    suggested_mappings: [
      { csv_column: 'First Name', contact_field: 'firstname', group: 0 },
      { csv_column: 'Email', contact_field: 'email', group: 0 },
    ],
    row_count: 1,
    sample_data: [['Ada', 'ada@example.com']],
  });
  const view = renderDialog();
  selectFile(new File(['First Name,Email\nAda,ada@example.com'], 'c.csv', { type: 'text/csv' }));
  await waitFor(() => expect(screen.getByText('Sample')).toBeInTheDocument());
  return view;
}

test('every "Maps to" select is named after its CSV column', async () => {
  await loadMapping();
  expect(screen.getByRole('combobox', { name: 'Map column First Name to' })).toBeInTheDocument();
  expect(screen.getByRole('combobox', { name: 'Map column Email to' })).toBeInTheDocument();
});

test('the mapping options are named in the UI language', async () => {
  await loadMapping();
  await act(async () => {
    await i18n.changeLanguage('de');
  });
  try {
    fireEvent.mouseDown(screen.getAllByRole('combobox')[0]);
    expect(await screen.findByRole('option', { name: 'Vorname' })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: 'Adresse – Straße' })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: 'First name' })).not.toBeInTheDocument();
  } finally {
    await act(async () => {
      await i18n.changeLanguage('en');
    });
  }
});

// --- Issue #2664: release the server session -----------------------------

test('Cancel on the mapping step releases the upload session', async () => {
  await loadMapping();
  fireEvent.click(screen.getByRole('button', { name: /^close$/i }));
  expect(cancelImportSession).toHaveBeenCalledTimes(1);
  expect(cancelImportSession).toHaveBeenCalledWith('sess-1');
});

// --- Issue #3212 (WCAG 3.3.7 Redundant Entry): Back keeps the file ----------

test('Back from the mapping step keeps the file and mapping; Continue returns without re-selecting', async () => {
  await loadMapping();
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Map column Email to' }));
  fireEvent.click(await screen.findByRole('option', { name: '-- Ignore --' }));
  fireEvent.click(screen.getByRole('button', { name: /^back$/i }));

  // The upload step names the file already chosen and offers to carry on.
  expect(screen.getByText('c.csv')).toBeInTheDocument();
  expect(cancelImportSession).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: /continue with this file/i }));

  // Back on the mapping step with the user's choice intact and no new upload.
  expect(screen.getByText('Sample')).toBeInTheDocument();
  expect(uploadCSVForImport).toHaveBeenCalledTimes(1);
  expect(screen.getByRole('combobox', { name: 'Map column Email to' })).toHaveTextContent(
    '-- Ignore --',
  );
});

test('Back from the VCF preview keeps the file and the row decisions', async () => {
  await loadPreview([row({ parsed_contact: { firstname: 'Ada' } })]);
  fireEvent.click(screen.getByRole('button', { name: /^back$/i }));

  expect(screen.getByText('contact.vcf')).toBeInTheDocument();
  expect(cancelImportSession).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: /continue with this file/i }));

  expect(screen.getByText('Resolve all as merged')).toBeInTheDocument();
  expect(uploadVCFForImport).toHaveBeenCalledTimes(1);
});

test('Back keeps the session until Cancel releases it exactly once', async () => {
  await loadMapping();
  fireEvent.click(screen.getByRole('button', { name: /^back$/i }));
  expect(cancelImportSession).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: /^cancel$/i }));
  expect(cancelImportSession).toHaveBeenCalledTimes(1);
  expect(cancelImportSession).toHaveBeenCalledWith('sess-1');
});

test('choosing a different file after Back releases the previous session', async () => {
  await loadMapping();
  fireEvent.click(screen.getByRole('button', { name: /^back$/i }));
  expect(cancelImportSession).not.toHaveBeenCalled();
  vi.mocked(uploadCSVForImport).mockResolvedValue({
    session_id: 'sess-2',
    headers: ['Name'],
    suggested_mappings: [{ csv_column: 'Name', contact_field: 'firstname', group: 0 }],
    row_count: 1,
    sample_data: [['Grace']],
  });
  selectFile(new File(['Name\nGrace'], 'other.csv', { type: 'text/csv' }));
  await waitFor(() => expect(cancelImportSession).toHaveBeenCalledWith('sess-1'));
  await waitFor(() => expect(screen.getByText('Grace')).toBeInTheDocument());
  expect(cancelImportSession).toHaveBeenCalledTimes(1);
});

test('closing the upload step with no session makes no cancel call', () => {
  const onClose = vi.fn();
  renderDialog({ onClose });
  fireEvent.click(screen.getByRole('button', { name: /^cancel$/i }));
  expect(onClose).toHaveBeenCalled();
  expect(cancelImportSession).not.toHaveBeenCalled();
});

test('a failed upload (no session id) makes no cancel call on close', async () => {
  vi.mocked(uploadCSVForImport).mockRejectedValue(new UserFacingError('bad file'));
  renderDialog();
  selectFile(new File(['x'], 'bad.csv', { type: 'text/csv' }));
  await waitFor(() => expect(uploadCSVForImport).toHaveBeenCalled());
  fireEvent.click(screen.getByRole('button', { name: /^cancel$/i }));
  expect(cancelImportSession).not.toHaveBeenCalled();
});

test('unmounting with a live session releases it', async () => {
  const { unmount } = await loadMapping();
  unmount();
  expect(cancelImportSession).toHaveBeenCalledWith('sess-1');
});

test('a confirmed import is not cancelled on Done', async () => {
  vi.mocked(confirmVCFImport).mockResolvedValue({
    total_processed: 1,
    created: 1,
    updated: 0,
    skipped: 0,
    errors: [],
    issues: [],
  });
  await loadPreview([row({ parsed_contact: { firstname: 'Ada' } })]);
  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));
  fireEvent.click(await screen.findByRole('button', { name: /^done$/i }));
  expect(cancelImportSession).not.toHaveBeenCalled();
});

// --- Issue #2665: discard guard ------------------------------------------

test('Escape on the clean upload step closes without a prompt', () => {
  const onClose = vi.fn();
  renderDialog({ onClose });
  fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
  expect(onClose).toHaveBeenCalled();
  expect(screen.queryByRole('heading', { name: /unsaved changes/i })).not.toBeInTheDocument();
});

test('Escape on the review step asks before discarding; Keep editing keeps everything', async () => {
  const onClose = vi.fn();
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-test',
    rows: [row({ parsed_contact: { firstname: 'Ada' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
  });
  renderDialog({ onClose });
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  await screen.findByText('Resolve all as merged');

  fireEvent.keyDown(screen.getAllByRole('dialog')[0], { key: 'Escape' });
  expect(await screen.findByRole('heading', { name: /unsaved changes/i })).toBeInTheDocument();
  expect(onClose).not.toHaveBeenCalled();
  expect(cancelImportSession).not.toHaveBeenCalled();

  fireEvent.click(screen.getByRole('button', { name: /keep editing/i }));
  await waitFor(() =>
    expect(screen.queryByRole('heading', { name: /unsaved changes/i })).not.toBeInTheDocument(),
  );
  expect(onClose).not.toHaveBeenCalled();
  expect(screen.getByText('Resolve all as merged')).toBeInTheDocument();
});

test('Discard on the review step closes the dialog and releases the session', async () => {
  const onClose = vi.fn();
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-test',
    rows: [row({ parsed_contact: { firstname: 'Ada' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
  });
  renderDialog({ onClose });
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  await screen.findByText('Resolve all as merged');

  fireEvent.click(screen.getByRole('button', { name: /^close$/i }));
  fireEvent.click(await screen.findByRole('button', { name: /^discard$/i }));
  expect(onClose).toHaveBeenCalledTimes(1);
  expect(cancelImportSession).toHaveBeenCalledWith('sess-test');
});

test('Escape inside the fix-row form closes only the form, not the import dialog', async () => {
  const onClose = vi.fn();
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-test',
    rows: [row({ parsed_contact: { firstname: 'Ada' }, validation_errors: ['email invalid'] })],
    total_rows: 1,
    valid_rows: 0,
    duplicate_count: 0,
    error_count: 1,
  });
  renderDialog({ onClose });
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  fireEvent.click(await screen.findByRole('button', { name: /fix this row/i }));
  const field = screen.getByLabelText('First name');
  fireEvent.keyDown(field, { key: 'Escape' });

  expect(screen.queryByLabelText('First name')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: /fix this row/i })).toBeInTheDocument();
  expect(onClose).not.toHaveBeenCalled();
  expect(screen.queryByRole('heading', { name: /unsaved changes/i })).not.toBeInTheDocument();
});

// --- W7a: import review behaviour (#2667 #2668 #2688) ------------------------

const BIRTHDAY_ERROR = 'Invalid birthday format (expected YYYY-MM-DD or --MM-DD)';

// #2667 (option B): the fix form edits name, email and phone only. An error it
// cannot repair says so and the row stays skip-only.
test('an error the fix form cannot repair says so and offers no form', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Ada', lastname: 'Lovelace' },
      validation_errors: [BIRTHDAY_ERROR],
      suggested_action: 'skip',
    }),
    row({
      row_index: 1,
      parsed_contact: { firstname: '' },
      validation_errors: ['Failed to parse vCard: unexpected end'],
      suggested_action: 'skip',
    }),
  ]);

  expect(screen.queryByRole('button', { name: 'Fix this row' })).not.toBeInTheDocument();
  expect(
    screen.getAllByText(
      "This error can't be fixed here — skip the row or edit the contact after import",
    ),
  ).toHaveLength(2);
  for (const button of screen.getAllByRole('button', { name: 'Keep' })) {
    expect(button).toBeDisabled();
  }
  for (const button of screen.getAllByRole('button', { name: 'Skip' })) {
    expect(button).toBeDisabled();
  }
});

test('a name, email or phone error still offers the fix form', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Ada', email: 'nope' },
      validation_errors: ['Invalid email format'],
      suggested_action: 'skip',
    }),
  ]);
  expect(screen.getByRole('button', { name: 'Fix this row' })).toBeInTheDocument();
  expect(screen.queryByText(/can't be fixed here/)).not.toBeInTheDocument();
});

// #2668: after a saved fix the card shows the edited values, replaces the stale
// error with a neutral note, and the Errors chip no longer counts the row.
test('a saved fix shows the edited value, hides the stale error and leaves the Errors count', async () => {
  await loadPreview([
    row({
      row_index: 0,
      parsed_contact: { firstname: 'Imp', lastname: 'Beta', email: 'not-an-email' },
      validation_errors: ['Invalid email format'],
      suggested_action: 'skip',
    }),
    row({
      row_index: 1,
      parsed_contact: { firstname: 'Imp', lastname: 'Gamma', email: 'also-bad' },
      validation_errors: ['Invalid email format'],
      suggested_action: 'skip',
    }),
  ]);
  expect(screen.getByText('2 with errors')).toBeInTheDocument();

  fireEvent.click(screen.getAllByRole('button', { name: 'Fix this row' })[0]);
  fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'beta@example.com' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save fix' }));

  const card = screen.getByRole('group', { name: 'Imp Beta' });
  expect(within(card).getByText('beta@example.com')).toBeInTheDocument();
  expect(within(card).queryByText('not-an-email')).not.toBeInTheDocument();
  expect(within(card).queryByText('Invalid email format')).not.toBeInTheDocument();
  expect(within(card).getByText('Will be re-checked on import')).toBeInTheDocument();
  // The other row keeps its error.
  const other = screen.getByRole('group', { name: 'Imp Gamma' });
  expect(within(other).getByText('Invalid email format')).toBeInTheDocument();

  expect(screen.getByText('1 with an error')).toBeInTheDocument();
  expect(screen.queryByText('2 with errors')).not.toBeInTheDocument();
  fireEvent.click(screen.getByText('1 with an error'));
  expect(screen.queryByRole('group', { name: 'Imp Beta' })).not.toBeInTheDocument();
  expect(screen.getByRole('group', { name: 'Imp Gamma' })).toBeInTheDocument();
});

test('the Errors chip disappears once the only error row is fixed', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Imp', lastname: 'Beta', email: 'not-an-email' },
      validation_errors: ['Invalid email format'],
      suggested_action: 'skip',
    }),
  ]);
  fireEvent.click(screen.getByRole('button', { name: 'Fix this row' }));
  fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'beta@example.com' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save fix' }));
  expect(screen.queryByText(/with an? errors?/)).not.toBeInTheDocument();
});

// #2688: a match whose merge_diff is empty is not an update and not a conflict
// that still needs resolving.
test('a no-op match is not counted as an update or a remaining conflict', async () => {
  await loadPreview([
    row({
      row_index: 0,
      parsed_contact: { firstname: 'Bob', lastname: 'Smith', email: 'bob@example.com' },
      duplicate_match: dupMatch({ existing_firstname: 'Bob', existing_lastname: 'Smith' }),
      suggested_action: 'update',
      merge_diff: { updated: [], added: [] },
    }),
    row({
      row_index: 1,
      parsed_contact: { firstname: 'Cy', lastname: 'Jones', email: 'cy@example.com' },
      duplicate_match: dupMatch({ existing_firstname: 'Cy', existing_lastname: 'Jones' }),
      suggested_action: 'update',
      merge_diff: { updated: [{ field: 'job', label: 'Job', old: 'A', new: 'B' }], added: [] },
    }),
  ]);

  expect(screen.getByText('1 to update')).toBeInTheDocument();
  expect(screen.getByText('1 to skip')).toBeInTheDocument();
  expect(screen.getByText('Resolve conflict (1 remaining)')).toBeInTheDocument();
  // The update filter agrees with its chip.
  fireEvent.click(screen.getByText('1 to update'));
  expect(screen.getByRole('group', { name: 'Cy Jones' })).toBeInTheDocument();
  expect(screen.queryByRole('group', { name: 'Bob Smith' })).not.toBeInTheDocument();
});

test('a lone no-op match leaves nothing to resolve', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Bob', lastname: 'Smith', email: 'bob@example.com' },
      duplicate_match: dupMatch({ existing_firstname: 'Bob', existing_lastname: 'Smith' }),
      suggested_action: 'update',
      merge_diff: { updated: [], added: [] },
    }),
  ]);
  expect(screen.getByText('0 to update')).toBeInTheDocument();
  expect(screen.queryByText(/Resolve conflict/)).not.toBeInTheDocument();
  expect(screen.getByText(/all conflicts resolved/i)).toBeInTheDocument();
});

// #2688: below `sm` the dialog is full screen and the stepper wraps its labels
// under the icons so "Done" is not clipped.
test('the dialog is full screen on a phone viewport', async () => {
  window.matchMedia = ((query: string) => ({
    matches: query.includes('max-width'),
    media: query,
    onchange: null,
    addEventListener: () => {},
    removeEventListener: () => {},
    addListener: () => {},
    removeListener: () => {},
    dispatchEvent: () => false,
  })) as unknown as typeof window.matchMedia;
  try {
    renderDialog();
    expect(screen.getByRole('dialog')).toHaveClass('MuiDialog-paperFullScreen');
    expect(document.querySelector('.MuiStepper-alternativeLabel')).not.toBeNull();
  } finally {
    // @ts-expect-error -- restore jsdom's "no matchMedia" default
    delete window.matchMedia;
  }
});

// #2688: unselected Keep/Skip labels used text.secondary (4.37:1 on the review
// card); they use the primary text colour, like the rest of the card body.
test('an unselected decision button uses the primary text colour', async () => {
  await loadPreview([row({ parsed_contact: { firstname: 'Ada', lastname: 'Lovelace' } })]);
  const skip = screen.getByRole('button', { name: 'Skip' });
  expect(skip).toHaveAttribute('aria-pressed', 'false');
  const unselected = getComputedStyle(skip).color;
  const body = getComputedStyle(screen.getByText('Ada Lovelace')).color;
  expect(unselected).not.toBe('');
  expect(unselected).toBe(body);
});

// #2668: an emptied field in a saved fix removes the value from the card, the
// way the server removes the offending entry.
test('a saved fix that empties the phone drops it from the card', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Imp', lastname: 'Delta', phone: 'abc' },
      validation_errors: ['Invalid phone format'],
      suggested_action: 'skip',
    }),
  ]);
  const card = screen.getByRole('group', { name: 'Imp Delta' });
  expect(within(card).getByText('abc')).toBeInTheDocument();
  fireEvent.click(within(card).getByRole('button', { name: 'Fix this row' }));
  fireEvent.change(within(card).getByLabelText('Phone'), { target: { value: '' } });
  fireEvent.click(within(card).getByRole('button', { name: 'Save fix' }));
  expect(within(card).queryByText('abc')).not.toBeInTheDocument();
  expect(within(card).getByText('Will be re-checked on import')).toBeInTheDocument();
  expect(within(card).getByRole('button', { name: 'Edit fix' })).toBeInTheDocument();
});

// --- W7b: diagnostics and file diagnostics (#2631 #2653 #2669) -----------------

const BDAY_DIAG = {
  severity: 'warn' as const,
  concept: 'birthday',
  message: 'birthday not imported: invalid value',
};

// #2653 (option C): an invalid birthday/anniversary does not fail the row; the
// contact imports without it and the review warns, keyed on the concept.
test('a birthday warning shows beside a valid row, localized by concept', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Ada', lastname: 'Lovelace' },
      diagnostics: [BDAY_DIAG, { ...BDAY_DIAG, concept: 'anniversary' }],
    }),
  ]);
  const card = screen.getByRole('group', { name: 'Ada Lovelace' });
  expect(within(card).getByText('Birthday not imported: invalid value')).toBeInTheDocument();
  expect(within(card).getByText('Anniversary not imported: invalid value')).toBeInTheDocument();
  // Not an error: the row is still decidable and no Errors chip appears.
  expect(within(card).getByRole('button', { name: 'Keep' })).toBeEnabled();
  expect(within(card).getByRole('button', { name: 'Keep' })).toHaveAttribute(
    'aria-pressed',
    'true',
  );
  expect(screen.queryByText(/with an? errors?/)).not.toBeInTheDocument();
});

test('the warning text follows the language, not the English server message', async () => {
  await i18n.changeLanguage('de');
  try {
    vi.mocked(uploadVCFForImport).mockResolvedValue({
      session_id: 'sess-de',
      rows: [row({ parsed_contact: { firstname: 'Ada' }, diagnostics: [BDAY_DIAG] })],
      total_rows: 1,
      valid_rows: 1,
      duplicate_count: 0,
      error_count: 0,
      file_diagnostics: [],
    });
    renderDialog();
    selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
    expect(
      await screen.findByText('Geburtstag nicht importiert: ungültiger Wert'),
    ).toBeInTheDocument();
    expect(screen.queryByText('birthday not imported: invalid value')).not.toBeInTheDocument();
  } finally {
    await i18n.changeLanguage('en');
  }
});

test('a diagnostic with another concept shows its own message', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: 'Cy' },
      diagnostics: [
        { severity: 'info', concept: 'name', message: 'name taken from email' },
        { severity: 'warn', message: 'card has no name' },
      ],
    }),
  ]);
  expect(screen.getByText('name taken from email')).toBeInTheDocument();
  expect(screen.getByText('card has no name')).toBeInTheDocument();
});

// #2669: file_diagnostics is always present; an encoding notice becomes a
// banner on the review step.
test('an encoding file diagnostic shows a localized banner on the review step', async () => {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-enc',
    rows: [row({ parsed_contact: { firstname: 'Zoë' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
    file_diagnostics: [
      {
        severity: 'warn',
        concept: 'encoding',
        message: 'file was not UTF-8; read as Windows-1252',
      },
    ],
  });
  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  const banner = await screen.findByText(/This file isn't UTF-8, so it was read as Windows-1252/);
  expect(banner.closest('[role="alert"], [role="status"]')).not.toBeNull();
  expect(screen.queryByText('file was not UTF-8; read as Windows-1252')).not.toBeInTheDocument();
});

test('an empty file_diagnostics shows no banner', async () => {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-ok',
    rows: [row({ parsed_contact: { firstname: 'Zoe' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
    file_diagnostics: [],
  });
  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  await screen.findByText('Resolve all as merged');
  expect(screen.queryByText(/Windows-1252/)).not.toBeInTheDocument();
});

test('a CSV preview shows the encoding banner from the upload response', async () => {
  vi.mocked(uploadCSVForImport).mockResolvedValue({
    session_id: 'sess-csv',
    headers: ['First'],
    suggested_mappings: [{ csv_column: 'First', contact_field: 'firstname', group: 0 }],
    row_count: 1,
    sample_data: [['Zoë']],
    file_diagnostics: [
      {
        severity: 'warn',
        concept: 'encoding',
        message: 'file was not UTF-8; read as Windows-1252',
      },
    ],
  });
  vi.mocked(getImportPreview).mockResolvedValue({
    session_id: 'sess-csv',
    rows: [row({ parsed_contact: { firstname: 'Zoë' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
    // The same notice on both responses is shown once.
    file_diagnostics: [
      {
        severity: 'warn',
        concept: 'encoding',
        message: 'file was not UTF-8; read as Windows-1252',
      },
    ],
  });
  renderDialog();
  selectFile(new File(['First\nZoë'], 'c.csv', { type: 'text/csv' }));
  fireEvent.click(await screen.findByRole('button', { name: /continue/i }));
  expect(await screen.findByText(/read as Windows-1252/)).toBeInTheDocument();
  expect(screen.getAllByText(/read as Windows-1252/)).toHaveLength(1);
});

test('a file diagnostic with no known concept shows its own message', async () => {
  vi.mocked(uploadVCFForImport).mockResolvedValue({
    session_id: 'sess-info',
    rows: [row({ parsed_contact: { firstname: 'Zoe' } })],
    total_rows: 1,
    valid_rows: 1,
    duplicate_count: 0,
    error_count: 0,
    file_diagnostics: [{ severity: 'info', message: 'Header row skipped' }],
  });
  renderDialog();
  selectFile(new File(['BEGIN:VCARD\nEND:VCARD'], 'contact.vcf', { type: 'text/vcard' }));
  expect(await screen.findByText('Header row skipped')).toBeInTheDocument();
});

test('has no structural axe violations and valid ARIA references on the upload step', async () => {
  renderDialog();
  expectValidAriaReferences(document.body);
  await expectNoA11yViolations();
});

// --- #2720: date rows in the fix form ------------------------------------------

test('a birthday warning offers a Fix date form and the typed date travels as a row edit', async () => {
  await loadPreview([
    row({ parsed_contact: { firstname: 'Ada', lastname: 'Lovelace' }, diagnostics: [BDAY_DIAG] }),
  ]);
  vi.mocked(confirmVCFImport).mockResolvedValue({
    total_processed: 1,
    created: 1,
    updated: 0,
    skipped: 0,
    errors: [],
    issues: [],
  });
  const card = screen.getByRole('group', { name: 'Ada Lovelace' });
  fireEvent.click(within(card).getByRole('button', { name: 'Fix date' }));
  // Only the warned date is offered, not the name/email/phone fields.
  expect(within(card).queryByLabelText('First name')).not.toBeInTheDocument();
  expect(within(card).queryByLabelText('Anniversary')).not.toBeInTheDocument();
  fireEvent.change(within(card).getByRole('textbox', { name: 'Birthday' }), {
    target: { value: '10.12.1815' },
  });
  fireEvent.click(within(card).getByRole('button', { name: 'Save fix' }));

  // The repaired concept's warning is replaced by the saved-fix note.
  expect(within(card).queryByText('Birthday not imported: invalid value')).not.toBeInTheDocument();
  expect(within(card).getByText('Date fix saved')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /apply decision/i }));
  await waitFor(() => expect(confirmVCFImport).toHaveBeenCalled());
  expect(confirmVCFImport).toHaveBeenCalledWith(
    'sess-test',
    [{ row_index: 0, action: 'add' }],
    [],
    [{ row_index: 0, birthday: '1815-12-10' }],
  );
});

test('a row without a date warning has no Fix date button', async () => {
  await loadPreview([row({ parsed_contact: { firstname: 'Ada', lastname: 'Lovelace' } })]);
  expect(screen.queryByRole('button', { name: 'Fix date' })).not.toBeInTheDocument();
});

test('an error row with a date warning shows name and date fields in one form', async () => {
  await loadPreview([
    row({
      parsed_contact: { firstname: '', lastname: '', organization: 'Acme' },
      validation_errors: ['First name is required'],
      diagnostics: [{ ...BDAY_DIAG, concept: 'anniversary' }],
    }),
  ]);
  fireEvent.click(screen.getByRole('button', { name: 'Fix this row' }));
  expect(screen.getByLabelText('First name')).toBeInTheDocument();
  expect(screen.getByRole('textbox', { name: 'Anniversary' })).toBeInTheDocument();
  expect(screen.queryByRole('textbox', { name: 'Birthday' })).not.toBeInTheDocument();
});

// --- #4427: every added-value kind has a label --------------------------------

// Mirrors the backend's models.ImportAddedKinds (the parity test below reads it).
const ADDED_KINDS = [
  'email',
  'phone',
  'address',
  'url',
  'impp',
  'online_service',
  'personal_info',
  'note',
  'keyword',
  'anniversary',
  'speak_to_as',
  'media',
  'vcard_property',
  'jscontact_property',
  'related_to',
  'members',
  'calendars',
  'free_busy_urls',
  'scheduling_addresses',
  'crypto_keys',
  'directories',
  'contact_uris',
  'preferred_languages',
  'localizations',
  'card_metadata',
];

function mergeRow(added: { kind: string; value: string }[]) {
  return row({
    parsed_contact: { firstname: 'Bob', lastname: 'Smith', email: 'bob@example.com' },
    duplicate_match: dupMatch({ existing_firstname: 'Bob', existing_lastname: 'Smith' }),
    suggested_action: 'update',
    merge_diff: { updated: [], added },
  });
}

const kindLabel = (lng: string, kind: string): string | undefined =>
  i18n.getResource(lng, 'translation', `contacts.import.preview.kind.${kind}`);

test('the kinds labelled here are the ones the backend can emit', () => {
  const emitted = [...importModelGo.matchAll(/\bImportAddedKind\w+\s*=\s*"(\w+)"/g)].map(
    (m) => m[1],
  );
  expect(emitted.sort()).toEqual([...ADDED_KINDS].sort());
});

test.each(['en', 'de', 'es', 'fr', 'it', 'nl'])(
  'every added kind shows its %s label in the merge preview, an unknown kind the neutral one',
  async (lng) => {
    await loadPreview([
      mergeRow([
        ...ADDED_KINDS.map((kind) => ({ kind, value: `value of ${kind}` })),
        { kind: 'future_thing', value: 'value from later' },
      ]),
    ]);
    try {
      await act(async () => {
        await i18n.changeLanguage(lng);
      });
      const line = (kind: string, value: string) =>
        i18n.t('contacts.import.preview.diffAdded', { kind, value });
      const shown = (value: string) => screen.getByText((text) => text.endsWith(`: ${value}`));

      const wrong = ADDED_KINDS.filter((kind) => {
        const label = kindLabel(lng, kind);
        const text = shown(`value of ${kind}`).textContent;
        return !label?.trim() || label.includes('_') || text !== line(label, `value of ${kind}`);
      });
      expect(wrong, 'kinds shown without their translated label').toEqual([]);

      const email = kindLabel(lng, 'email');
      expect(ADDED_KINDS.filter((k) => k !== 'email' && kindLabel(lng, k) === email)).toEqual([]);

      const other = kindLabel(lng, 'other');
      expect(other).toBeTruthy();
      expect(other).not.toBe(email);
      expect(shown('value from later')).toHaveTextContent(line(other ?? '', 'value from later'));
      if (lng === 'en') {
        expect(other).toBe('Other field');
      } else {
        // Labels with no cognate in any of the languages: a copy of the English
        // text is an untranslated string.
        for (const kind of ['other', 'personal_info', 'preferred_languages', 'crypto_keys']) {
          expect(kindLabel(lng, kind), kind).not.toBe(kindLabel('en', kind));
        }
      }
    } finally {
      await act(async () => {
        await i18n.changeLanguage('en');
      });
    }
  },
);
