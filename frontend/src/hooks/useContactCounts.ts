// Issue #3255: fetch the Contacts page's All / Favorites / Has contact info
// counts for the current search/circle/archive scope. Counts are decoration on
// top of the list, so a failure (or being offline) hides the numbers rather
// than blocking the page.
import { useCallback, useEffect, useRef, useState } from 'react';
import { type ContactCounts, getContactCounts } from '../api/contacts';
import { isAuthenticated } from '../auth';
import { handleFetchError } from '../utils/errorHandler';

interface UseContactCountsParams {
  search?: string;
  circle?: string;
  includeArchived?: boolean;
}

interface UseContactCountsResult {
  // Undefined while the first request is in flight or after a failure — the
  // pills render without a number in both cases.
  counts?: ContactCounts;
  loading: boolean;
  error: string | null;
  refetch: () => Promise<void>;
}

export function useContactCounts(params: UseContactCountsParams = {}): UseContactCountsResult {
  const { search, circle, includeArchived } = params;

  const [counts, setCounts] = useState<ContactCounts | undefined>(undefined);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  // Same stale-response guard as useContacts: a slow request for an earlier
  // search/circle/archive change must not overwrite a newer result.
  const requestRef = useRef(0);

  const refetch = useCallback(async () => {
    const requestId = ++requestRef.current;
    setLoading(true);
    setError(null);

    try {
      if (!isAuthenticated()) {
        throw new Error('No authentication token found');
      }
      const data = await getContactCounts({ search, circle, includeArchived });
      if (requestRef.current !== requestId) return;
      setCounts(data);
    } catch (err) {
      if (requestRef.current !== requestId) return;
      setCounts(undefined);
      setError(handleFetchError(err, 'fetching contact counts'));
    } finally {
      if (requestRef.current === requestId) setLoading(false);
    }
  }, [search, circle, includeArchived]);

  useEffect(() => {
    void refetch();
  }, [refetch]);

  return { counts, loading, error, refetch };
}
