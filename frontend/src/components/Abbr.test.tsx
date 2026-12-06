import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import '../i18n/config';
import en from '../i18n/locales/en.json';
import Abbr from './Abbr';

afterEach(cleanup);

test('renders the term with its expansion as the abbreviation title', () => {
  render(<Abbr term="carddav" />);
  const abbreviation = screen.getByText('CardDAV');
  expect(abbreviation.tagName).toBe('ABBR');
  expect(abbreviation).toHaveAttribute('title', en.glossary.carddav);
});

test('keeps the acronym itself out of translation', () => {
  // The visible spelling is the same in every locale; only the expansion is
  // translated. Without this, the qps pseudo-locale scan reports "CSV"/"VCF"
  // as hardcoded English (issue #3236).
  render(<Abbr term="csv" />);
  expect(screen.getByText('CSV')).toHaveAttribute('translate', 'no');
});

test('keeps the canonical spelling of a mixed-case term', () => {
  render(<Abbr term="vcard" />);
  expect(screen.getByText('vCard')).toHaveAttribute('title', en.glossary.vcard);
});

test('marks the acronym as untranslatable so the qps scan and translation tooling skip it', () => {
  render(<Abbr term="csv" />);
  // The visible acronym is canonical in every locale; only the expansion in
  // `title` is translated. Without the HTML "do not translate" marker the
  // pseudo-locale scan reports the literal as hardcoded copy (#3295).
  expect(screen.getByText('CSV')).toHaveAttribute('translate', 'no');
});
