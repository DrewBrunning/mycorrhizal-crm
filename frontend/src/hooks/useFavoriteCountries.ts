import { useEffect, useState } from 'react';
import { getFavoriteCountries } from '../api/users';

// The favourites setting is display-only, so a failed load just means an
// unordered list. Loaded once per mount; the picker never blocks on it.
export function useFavoriteCountries(): string[] {
  const [codes, setCodes] = useState<string[]>([]);
  useEffect(() => {
    let live = true;
    getFavoriteCountries().then(
      (c) => live && setCodes(c),
      () => {},
    );
    return () => {
      live = false;
    };
  }, []);
  return codes;
}
