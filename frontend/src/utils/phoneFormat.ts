// Display-only phone formatting (#3204). libphonenumber-js is lazy-loaded in
// its own chunk; until it arrives (or when a number has no '+' prefix, does
// not parse, or is not valid) the value renders exactly as stored. The tel:
// href always keeps the stored value.
import { useEffect, useState } from 'react';

type Parse = typeof import('libphonenumber-js/min').parsePhoneNumberFromString;

let parse: Parse | null = null;
let loading: Promise<void> | null = null;

export function loadPhoneFormatter(): Promise<void> {
  loading ??= import('libphonenumber-js/min').then((m) => {
    parse = m.parsePhoneNumberFromString;
  });
  return loading;
}

export function resetPhoneFormatterForTest(): void {
  parse = null;
  loading = null;
}

export function formatPhoneDisplay(value: string): string {
  if (!parse || !value.trim().startsWith('+')) return value;
  try {
    const parsed = parse(value.trim());
    return parsed?.isValid() ? parsed.formatInternational() : value;
  } catch {
    return value;
  }
}

// Returns a formatter that re-renders callers once the chunk has loaded. Only
// triggers the load when there is at least one '+' number to show.
export function usePhoneFormatter(values: readonly string[]): (value: string) => string {
  const needed = values.some((v) => v.trim().startsWith('+'));
  const [, setReady] = useState(parse !== null);
  useEffect(() => {
    if (!needed || parse) return;
    let live = true;
    loadPhoneFormatter().then(
      () => live && setReady(true),
      () => {},
    );
    return () => {
      live = false;
    };
  }, [needed]);
  return formatPhoneDisplay;
}
