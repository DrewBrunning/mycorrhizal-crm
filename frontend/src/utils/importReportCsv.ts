import type { ImportRowIssue } from '../api/import';

// Issue #2187: the skipped/failed rows of an import as a CSV the user can open
// next to the source file. Imported text is attacker-controlled, so a cell that
// would be read as a spreadsheet formula is prefixed with an apostrophe (the
// same neutralization the backend CSV export applies).
// Spreadsheet formula leaders: the ASCII set plus the fullwidth equals sign a
// localized spreadsheet treats as the same operator (issue #3473).
const FORMULA_START = /^[=+\-@\t\r＝]/;
// A spreadsheet strips leading whitespace before deciding, so `" =1"` is just
// as executable as `"=1"` and gets the same apostrophe marker.
const WHITESPACE_THEN_FORMULA = /^\s+[=+\-@\t\r＝]/;

/** The apostrophe neutralization applied before CSV quoting. Exported so the
 * shared cross-client vectors can pin the exact transform. */
export function csvSafeCell(value: string): string {
  return FORMULA_START.test(value) || WHITESPACE_THEN_FORMULA.test(value) ? `'${value}` : value;
}

function cell(value: string): string {
  const safe = csvSafeCell(value);
  return /[",\r\n]/.test(safe) ? `"${safe.replace(/"/g, '""')}"` : safe;
}

// `statusLabel` supplies the wording for the Status column (the screen report
// uses the user's language); without it the raw status token is written.
export function importIssuesToCsv(
  issues: ImportRowIssue[],
  statusLabel: (issue: ImportRowIssue) => string = (issue) => issue.status,
): string {
  // The Concept column (#2741) appears only when a warning carries one, so a
  // report of skipped/failed rows keeps its original six columns.
  const withConcept = issues.some((i) => i.concept);
  const header = ['Row', 'Name', 'Email', 'Phone', 'Status', 'Reason'];
  if (withConcept) header.push('Concept');
  const lines = [header.join(',')];
  for (const i of issues) {
    const fields = [
      String(i.row),
      cell(i.name),
      cell(i.email),
      cell(i.phone),
      cell(statusLabel(i)),
      cell(i.reason),
    ];
    if (withConcept) fields.push(cell(i.concept ?? ''));
    lines.push(fields.join(','));
  }
  return `${lines.join('\r\n')}\r\n`;
}
