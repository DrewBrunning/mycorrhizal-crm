import { useCallback, useRef, useState } from 'react';
import type { ExternalActivity, ExternalIdentity } from '../api/externalLinks';
import { listAllExternalActivities, listAllExternalIdentities } from '../api/fullLists';
import { handleFetchError } from '../utils/errorHandler';

// useExternalLinks backs the contact page's external-link surface (T14): the
// identities ("this contact IS this thing in that system") and enrichment
// activities ("something that happened in an external system", linkable into
// the timeline) for one contact, keyed by VCardUID.
export function useExternalLinks(contactUid: string | undefined) {
  const [identities, setIdentities] = useState<ExternalIdentity[]>([]);
  const [activities, setActivities] = useState<ExternalActivity[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Numbers each refresh, so one that finishes after a newer one is ignored.
  const latestRun = useRef(0);

  const refresh = useCallback(
    async (overrideUid?: string) => {
      const uid = overrideUid ?? contactUid;
      if (!uid) return;
      const run = ++latestRun.current;
      setLoading(true);
      setError(null);
      try {
        const [allIdentities, allActivities] = await Promise.all([
          listAllExternalIdentities(uid),
          listAllExternalActivities(uid),
        ]);
        if (run !== latestRun.current) return;
        setIdentities(allIdentities);
        setActivities(allActivities);
      } catch (err) {
        if (run === latestRun.current) setError(handleFetchError(err, 'fetching external links'));
      } finally {
        if (run === latestRun.current) setLoading(false);
      }
    },
    [contactUid],
  );

  return {
    identities,
    activities,
    loading,
    error,
    refresh,
  };
}
