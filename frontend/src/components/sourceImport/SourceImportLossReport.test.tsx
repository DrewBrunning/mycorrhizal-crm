import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import '../../i18n/config';
import type { SourceImportIssue } from '../../api/sourceImport';
import SourceImportLossReport from './SourceImportLossReport';

afterEach(cleanup);

function issue(overrides: Partial<SourceImportIssue>): SourceImportIssue {
  return {
    record: 'monica contact/1',
    field: 'name',
    category: 'lossy',
    message: 'Some detail was dropped',
    ...overrides,
  };
}

test('an empty report reassures the user that nothing is lost', () => {
  render(<SourceImportLossReport issues={[]} />);
  expect(
    screen.getByText('Everything in this account maps cleanly — nothing will be lost.'),
  ).toBeInTheDocument();
});

test('groups issues in consequence order, not input order', () => {
  const { container } = render(
    <SourceImportLossReport
      issues={[
        issue({ category: 'skipped', message: 'Skipped one', field: '' }),
        issue({ category: 'unsupported', message: 'Unsupported one' }),
        issue({ category: 'lossy', message: 'Lossy one' }),
      ]}
    />,
  );

  const text = container.textContent ?? '';
  expect(text.indexOf('Not imported')).toBeLessThan(text.indexOf('Imported with some detail lost'));
  expect(text.indexOf('Imported with some detail lost')).toBeLessThan(
    text.indexOf('Deliberately skipped'),
  );
});

test('shows the total count and each category count, message and source', () => {
  render(
    <SourceImportLossReport
      issues={[
        issue({ category: 'unsupported', field: 'emails', message: 'Email type unsupported' }),
        issue({ category: 'unsupported', field: '', message: 'Whole record unsupported' }),
        issue({ category: 'invalid', field: 'birthday', message: 'Birthday invalid' }),
      ]}
    />,
  );

  expect(screen.getByText('3')).toBeInTheDocument();
  expect(screen.getByText('Email type unsupported')).toBeInTheDocument();
  expect(screen.getByText('monica contact/1 · emails')).toBeInTheDocument();
  // A record-level issue has no field suffix.
  expect(screen.getByText('monica contact/1')).toBeInTheDocument();
  expect(screen.getByText('Birthday invalid')).toBeInTheDocument();
  expect(screen.getByText('Rejected')).toBeInTheDocument();
});
