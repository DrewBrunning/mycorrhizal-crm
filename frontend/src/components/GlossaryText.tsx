import { Fragment, type ReactNode } from 'react';
import Abbr, { GLOSSARY_LABELS, type GlossaryTerm } from './Abbr';

interface GlossaryTextProps {
  /** Already-translated sentence or label. */
  text: string;
  /** Terms to explain. Only the first occurrence of each is wrapped. */
  terms: GlossaryTerm[];
}

function isWordBoundary(text: string, index: number, length: number): boolean {
  const before = index === 0 ? '' : text[index - 1];
  const after = index + length >= text.length ? '' : text[index + length];
  return !/[A-Za-z0-9]/.test(before) && !/[A-Za-z0-9]/.test(after);
}

/**
 * Renders a translated string with the first occurrence of each term wrapped in
 * {@link Abbr}. Terms absent from the translation are left untouched, so a
 * locale that spells a term differently still renders its sentence.
 */
export default function GlossaryText({ text, terms }: GlossaryTextProps) {
  const remaining = new Set(terms);
  const parts: ReactNode[] = [];
  let cursor = 0;
  let key = 0;

  while (cursor < text.length && remaining.size > 0) {
    let next: { index: number; term: GlossaryTerm } | null = null;
    for (const term of remaining) {
      const label = GLOSSARY_LABELS[term];
      let index = text.indexOf(label, cursor);
      while (index !== -1 && !isWordBoundary(text, index, label.length)) {
        index = text.indexOf(label, index + 1);
      }
      if (index !== -1 && (next === null || index < next.index)) {
        next = { index, term };
      }
    }

    if (next === null) break;
    if (next.index > cursor) parts.push(text.slice(cursor, next.index));
    parts.push(
      <Fragment key={key++}>
        <Abbr term={next.term} />
      </Fragment>,
    );
    cursor = next.index + GLOSSARY_LABELS[next.term].length;
    remaining.delete(next.term);
  }

  if (cursor < text.length) parts.push(text.slice(cursor));
  return <>{parts}</>;
}
