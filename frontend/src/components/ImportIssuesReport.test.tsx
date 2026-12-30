import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import type { ImportRowIssue } from '../api/import';
import i18n from '../i18n/config';
import ImportIssuesReport from './ImportIssuesReport';

afterEach(cleanup);

test('renders nothing when there are no issues', () => {
  const { container } = render(<ImportIssuesReport issues={[]} />);
  expect(container).toBeEmptyDOMElement();
});

// #2950: import history never stores an email or phone (#2563), so a nameless row's stored name
// is blank; the table says so in words rather than showing a bare dash.
test('labels skipped and failed rows and says the name was not kept when it is missing', () => {
  render(
    <ImportIssuesReport
      issues={[
        { row: 2, name: 'Ann', email: '', phone: '', status: 'skipped', reason: 'duplicate' },
        { row: 5, name: '', email: '', phone: '', status: 'failed', reason: 'bad email' },
      ]}
    />,
  );
  expect(screen.getByText('Skipped')).toBeInTheDocument();
  expect(screen.getByText('Failed')).toBeInTheDocument();
  expect(screen.getByText('Name not kept')).toBeInTheDocument();
  expect(screen.queryByText('—')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Download as CSV' })).toBeInTheDocument();
});

test('the not-kept name label follows the language', async () => {
  await i18n.changeLanguage('de');
  try {
    render(
      <ImportIssuesReport
        issues={[{ row: 5, name: '', email: '', phone: '', status: 'failed', reason: 'bad email' }]}
      />,
    );
    expect(screen.getByText('Name nicht gespeichert')).toBeInTheDocument();
  } finally {
    await i18n.changeLanguage('en');
  }
});

// --- #2741: the 'warning' status ----------------------------------------------

const warningIssue = {
  row: 3,
  name: 'Ada Lovelace',
  email: '',
  phone: '',
  status: 'warning' as const,
  concept: 'birthday',
  reason: 'birthday not imported: invalid value',
};

test('a warning row says Warning and explains the concept, not Skipped', () => {
  render(<ImportIssuesReport issues={[warningIssue]} />);
  expect(screen.getByText('Warning')).toBeInTheDocument();
  expect(screen.queryByText('Skipped')).not.toBeInTheDocument();
  expect(screen.getByText('Birthday not imported: invalid value')).toBeInTheDocument();
  // Only warnings: the rows were imported, so the table is not "not imported".
  expect(screen.getByRole('table', { name: 'Imported with warnings' })).toBeInTheDocument();
});

test('the warning explanation follows the concept and the language, not the English reason', async () => {
  await i18n.changeLanguage('de');
  try {
    render(
      <ImportIssuesReport
        issues={[warningIssue, { ...warningIssue, row: 4, concept: 'anniversary' }]}
      />,
    );
    expect(screen.getAllByText('Warnung')).toHaveLength(2);
    expect(screen.getByText('Geburtstag nicht importiert: ungültiger Wert')).toBeInTheDocument();
    expect(screen.getByText('Jahrestag nicht importiert: ungültiger Wert')).toBeInTheDocument();
    expect(screen.queryByText('birthday not imported: invalid value')).not.toBeInTheDocument();
  } finally {
    await i18n.changeLanguage('en');
  }
});

test('a warning with an unknown concept shows the server reason', () => {
  render(
    <ImportIssuesReport
      issues={[{ ...warningIssue, concept: 'nickname', reason: 'nickname was shortened' }]}
    />,
  );
  expect(screen.getByText('nickname was shortened')).toBeInTheDocument();
});

test('mixed reports count each kind and filter to one', () => {
  render(
    <ImportIssuesReport
      issues={[
        { row: 2, name: 'Ann', email: '', phone: '', status: 'skipped', reason: 'duplicate' },
        { row: 5, name: 'Bob', email: '', phone: '', status: 'failed', reason: 'bad email' },
        warningIssue,
      ]}
    />,
  );
  expect(screen.getByRole('table', { name: 'Rows to review' })).toBeInTheDocument();
  const notImported = screen.getByRole('button', { name: 'Not imported (2)' });
  const warnings = screen.getByRole('button', { name: 'Warning (1)' });
  expect(screen.getByRole('button', { name: 'All (3)' })).toHaveAttribute('aria-pressed', 'true');

  fireEvent.click(warnings);
  expect(screen.getByText('Ada Lovelace')).toBeInTheDocument();
  expect(screen.queryByText('Ann')).not.toBeInTheDocument();
  fireEvent.click(notImported);
  expect(screen.getByText('Ann')).toBeInTheDocument();
  expect(screen.getByText('Bob')).toBeInTheDocument();
  expect(screen.queryByText('Ada Lovelace')).not.toBeInTheDocument();
});

test('a report without warnings has no filter and keeps its title', () => {
  render(
    <ImportIssuesReport
      issues={[{ row: 2, name: 'Ann', email: '', phone: '', status: 'skipped', reason: 'dup' }]}
    />,
  );
  expect(screen.getByRole('table', { name: 'Rows not imported' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /^All/ })).not.toBeInTheDocument();
});

test('the CSV download carries the worded warning status and concept', async () => {
  const createObjectURL = vi.fn((_blob: Blob) => 'blob:report');
  Object.assign(URL, { createObjectURL, revokeObjectURL: vi.fn() });
  render(<ImportIssuesReport issues={[warningIssue]} />);
  fireEvent.click(screen.getByRole('button', { name: 'Download as CSV' }));
  const blob = createObjectURL.mock.calls[0][0];
  const text = await new Promise<string>((resolve) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.readAsText(blob);
  });
  expect(text).toContain('Status,Reason,Concept');
  expect(text).toContain(',Warning,birthday not imported: invalid value,birthday');
});

test('pressing the selected filter again keeps it selected', () => {
  render(
    <ImportIssuesReport
      issues={[
        { row: 2, name: 'Ann', email: '', phone: '', status: 'skipped', reason: 'duplicate' },
        warningIssue,
      ]}
    />,
  );
  const all = screen.getByRole('button', { name: 'All (2)' });
  fireEvent.click(all);
  expect(all).toHaveAttribute('aria-pressed', 'true');
  expect(screen.getByText('Ann')).toBeInTheDocument();
});

// --- #4427: values the merge could not carry ------------------------------------

function notCarriedIssue(field: string, value?: string): ImportRowIssue {
  return {
    ...warningIssue,
    concept: 'not_carried',
    field,
    value,
    reason:
      value === undefined ? `${field} not carried over` : `${field} not carried over: ${value}`,
  };
}

const translated = (lng: string, key: string): string =>
  i18n.getResource(lng, 'translation', key) ?? `missing ${lng} ${key}`;

// The backend's not-carried field token and the existing label that names it.
const NOT_CARRIED_FIELDS: [field: string, labelKey: string, detail?: string][] = [
  ['anniversary', 'contacts.import.preview.kind.anniversary'],
  ['pronouns', 'contacts.speakToAs.pronouns'],
  ['grammatical_gender', 'contacts.speakToAs.grammaticalGender'],
  ['calendars', 'contacts.import.preview.kind.calendars'],
  ['free_busy_urls', 'contacts.import.preview.kind.free_busy_urls'],
  ['scheduling_addresses', 'contacts.import.preview.kind.scheduling_addresses'],
  ['crypto_keys', 'contacts.import.preview.kind.crypto_keys'],
  ['directories', 'contacts.import.preview.kind.directories'],
  ['contact_uris', 'contacts.import.preview.kind.contact_uris'],
  ['preferred_languages', 'contacts.import.preview.kind.preferred_languages'],
  ['card.kind', 'contacts.import.preview.kind.card_metadata'],
  ['card.language', 'contacts.import.preview.kind.card_metadata'],
  ['card.prod_id', 'contacts.import.preview.kind.card_metadata'],
  ['localizations/titles', 'contacts.import.preview.kind.localizations'],
  // The property's own name is data, so it stays visible beside the label.
  ['passthrough.vcard.X-CLUB', 'contacts.import.preview.kind.vcard_property', 'X-CLUB'],
  ['passthrough.jscontact.x-vendor', 'contacts.import.preview.kind.jscontact_property', 'x-vendor'],
  ['future_field', 'contacts.import.preview.kind.other'],
];

test('a not-carried warning names the field and value in plain English', () => {
  render(<ImportIssuesReport issues={[notCarriedIssue('pronouns', 'she/her')]} />);
  expect(screen.getByText('Pronouns not carried over: she/her')).toBeInTheDocument();
});

// The import history never stores the value (docs/security/pii-inventory.md).
test('a not-carried warning without a value leaves no empty placeholder', () => {
  render(<ImportIssuesReport issues={[notCarriedIssue('pronouns')]} />);
  expect(screen.getByText('Pronouns not carried over')).toBeInTheDocument();
});

test.each(['en', 'de', 'es', 'fr', 'it', 'nl'])(
  'a not-carried warning is worded in %s for every field',
  async (lng) => {
    await i18n.changeLanguage(lng);
    try {
      for (const [field, labelKey, detail] of NOT_CARRIED_FIELDS) {
        render(<ImportIssuesReport issues={[notCarriedIssue(field, 'kept-out')]} />);
        const text = screen.getAllByRole('cell')[3].textContent ?? '';
        expect(text, field).toContain(translated(lng, labelKey));
        expect(text, field).toContain('kept-out');
        expect(text, field).not.toContain('{{');
        if (detail) expect(text, field).toContain(detail);
        expect(text, field).not.toMatch(/passthrough|_|card\./);
        if (lng !== 'en') expect(text, field).not.toContain('not carried over');
        cleanup();
      }
      render(<ImportIssuesReport issues={[notCarriedIssue('pronouns')]} />);
      const bare = screen.getAllByRole('cell')[3].textContent ?? '';
      expect(bare).toContain(translated(lng, 'contacts.speakToAs.pronouns'));
      expect(bare).not.toMatch(/\{\{|undefined|:\s*$/);
      if (lng !== 'en') expect(bare).not.toContain('not carried over');
    } finally {
      await i18n.changeLanguage('en');
    }
  },
);

test('a not-carried warning with no field name uses the neutral label', () => {
  render(<ImportIssuesReport issues={[{ ...notCarriedIssue('x', 'kept'), field: undefined }]} />);
  expect(screen.getByText('Other field not carried over: kept')).toBeInTheDocument();
});

// Rows stored before #4427 have only the English reason.
test('a warning with no concept still shows the server reason', () => {
  render(
    <ImportIssuesReport
      issues={[{ ...warningIssue, concept: undefined, reason: 'pronouns not carried over: x' }]}
    />,
  );
  expect(screen.getByText('pronouns not carried over: x')).toBeInTheDocument();
});

// Two conflicts on the same field differ only by the value the history drops.
test('two not-carried warnings for one field are both listed without a key clash', () => {
  const error = vi.spyOn(console, 'error').mockImplementation(() => {});
  try {
    render(
      <ImportIssuesReport issues={[notCarriedIssue('calendars'), notCarriedIssue('calendars')]} />,
    );
    expect(screen.getAllByRole('row')).toHaveLength(3);
    expect(error).not.toHaveBeenCalled();
  } finally {
    error.mockRestore();
  }
});
