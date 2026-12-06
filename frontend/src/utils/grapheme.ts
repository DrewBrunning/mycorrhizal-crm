// Grapheme-aware string slicing for avatar initials.
//
// A JS string is UTF-16 code units, so `value[0]` / `charAt(0)` splits an
// emoji: a flag becomes one regional-indicator letter, a skin-tone modifier is
// dropped, and a ZWJ family collapses to one person. `Intl.Segmenter` gives us
// user-perceived characters; the `Array.from` fallback is still better than
// code-unit indexing (it keeps surrogate pairs together) for the old engines
// that lack the segmenter.
//
// Monica v6 fixed the same class of bug in monicahq/monica#8050.

const segmenter =
  typeof Intl !== 'undefined' && typeof Intl.Segmenter === 'function'
    ? new Intl.Segmenter(undefined, { granularity: 'grapheme' })
    : null;

/** The first user-perceived character of `value`, or '' when it is empty. */
export function firstGrapheme(value: string): string {
  if (!value) return '';
  if (segmenter) {
    const first = segmenter.segment(value)[Symbol.iterator]().next();
    return first.done ? '' : first.value.segment;
  }
  return Array.from(value)[0] ?? '';
}

/** The first `count` user-perceived characters of `value`, up to its length. */
export function firstGraphemes(value: string, count: number): string {
  if (!value || count <= 0) return '';
  if (segmenter) {
    const out: string[] = [];
    for (const part of segmenter.segment(value)) {
      out.push(part.segment);
      if (out.length === count) break;
    }
    return out.join('');
  }
  return Array.from(value).slice(0, count).join('');
}
