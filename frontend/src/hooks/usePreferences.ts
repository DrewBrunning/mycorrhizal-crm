import { useCallback, useEffect, useRef, useState } from 'react';
import { listAllPreferences } from '../api/fullLists';
import {
  createPreference,
  deletePreference,
  type Preference,
  type PreferenceInput,
  updatePreference,
} from '../api/preferences';
import { type ErrorNotifier, handleError, handleFetchError } from '../utils/errorHandler';

// usePreferences loads and manages the structured Preferences  for one
// contact, keyed by the contact's VCardUID (entity_id).
export function usePreferences(entityId: string | undefined, notifier?: ErrorNotifier) {
  const [preferences, setPreferences] = useState<Preference[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Numbers each refresh, so one that finishes after a newer one is ignored.
  const latestRun = useRef(0);

  const refresh = useCallback(async () => {
    if (!entityId) return;
    const run = ++latestRun.current;
    setLoading(true);
    setError(null);
    try {
      const all = await listAllPreferences(entityId);
      if (run !== latestRun.current) return;
      setPreferences(all);
    } catch (err) {
      if (run === latestRun.current) setError(handleFetchError(err, 'fetching preferences'));
    } finally {
      if (run === latestRun.current) setLoading(false);
    }
  }, [entityId]);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const handleSave = useCallback(
    async (preference: Preference | null, input: PreferenceInput) => {
      try {
        if (preference) {
          await updatePreference(preference.id, input);
        } else {
          await createPreference(input);
        }
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'saving preference' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleDelete = useCallback(
    async (id: string) => {
      try {
        await deletePreference(id);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'deleting preference' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  return { preferences, loading, error, refresh, handleSave, handleDelete };
}
