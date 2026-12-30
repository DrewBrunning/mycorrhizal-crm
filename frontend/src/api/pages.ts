// Issue #4438: list endpoints clamp `limit` to 100, so a lookup over the whole
// set has to follow `next_cursor`. A failed page rejects the whole walk: a part
// of the list must never be taken for all of it.
export async function fetchAllPages<T>(
  fetchPage: (cursor: string | undefined) => Promise<{ items: T[]; next_cursor?: string }>,
): Promise<T[]> {
  const all: T[] = [];
  const seen = new Set<string>();
  let cursor: string | undefined;
  do {
    const page = await fetchPage(cursor);
    all.push(...page.items);
    cursor = page.next_cursor || undefined;
    if (cursor) {
      if (seen.has(cursor)) throw new Error('repeated page cursor');
      seen.add(cursor);
    }
  } while (cursor);
  return all;
}
