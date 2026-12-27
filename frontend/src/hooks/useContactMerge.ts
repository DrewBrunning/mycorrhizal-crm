import { useCallback, useMemo, useRef, useState } from 'react';
import {
  type ContactMergePreviewResponse,
  commitContactMerge,
  previewContactMerge,
} from '../api/contactMerge';
import { type ErrorNotifier, handleError, handleFetchError } from '../utils/errorHandler';

// useContactMerge drives the preview -> resolve conflicts -> commit flow for
// ticket N1. One preview at a time (no list concept, unlike
// useRelationshipEdges) -- the caller supplies keepId/mergeId per call.
export function useContactMerge(notifier?: ErrorNotifier) {
  const [preview, setPreview] = useState<ContactMergePreviewResponse | null>(null);
  const [resolutions, setResolutions] = useState<Record<string, string>>({});
  const [loading, setLoading] = useState(false);
  const [committing, setCommitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // A keeper/merge pair change starts a new preview while the previous one may
  // still be in flight. Only the newest response may write state, or an older
  // orientation's preview/conflicts can replace the current one (issue #4114).
  const requestRef = useRef(0);

  const loadPreview = useCallback(
    async (keepId: number, mergeId: number) => {
      // Stryker disable next-line ArithmeticOperator: the counter has a single increment site, so any strictly monotonic id sequence works
      const requestId = requestRef.current + 1;
      requestRef.current = requestId;
      // Clear the previous orientation before awaiting: its preview and
      // resolutions must not stay actionable while the new one loads.
      setPreview(null);
      setResolutions({});
      setLoading(true);
      setError(null);
      try {
        const result = await previewContactMerge(keepId, mergeId);
        if (requestRef.current !== requestId) return;
        // Backend sends a bare `null` (not `[]`) for an empty Go slice --
        // same convention as GetRelationshipEdges, normalized once here
        // rather than guarding every render-site access.
        setPreview({
          ...result,
          resolution: {
            ...result.resolution,
            emails: result.resolution.emails || [],
            phones: result.resolution.phones || [],
            addresses: result.resolution.addresses || [],
            urls: result.resolution.urls || [],
            impps: result.resolution.impps || [],
            resolved_scalars: result.resolution.resolved_scalars || {},
            conflicts: result.resolution.conflicts || [],
            field_value_conflicts: result.resolution.field_value_conflicts || [],
          },
        });
        setResolutions({});
      } catch (err) {
        if (requestRef.current !== requestId) return;
        setError(handleFetchError(err, 'previewing contact merge'));
        setPreview(null);
      } finally {
        if (requestRef.current === requestId) setLoading(false);
      }
    },
    // Stryker disable next-line ArrayDeclaration: callback closes over state setters and a ref only (stable), so its deps array is equivalent either way
    [],
  );

  const setResolution = useCallback(
    (field: string, value: string) => {
      setResolutions((prev) => ({ ...prev, [field]: value }));
    },
    // Stryker disable next-line ArrayDeclaration: callback closes over state setters only (stable), so its deps array is equivalent either way
    [],
  );

  // allConflictsResolved covers both conflict kinds (scalar + FieldValue) --
  // the commit button should stay disabled until every one has a choice, so
  // the user never discovers a missing resolution only after the 400 comes
  // back.
  const allConflictsResolved = useMemo(() => {
    if (!preview) return false;
    const all = [...preview.resolution.conflicts, ...preview.resolution.field_value_conflicts];
    return all.every((c) => !!resolutions[c.field]);
  }, [preview, resolutions]);

  const commit = useCallback(
    async (keepId: number, mergeId: number) => {
      setCommitting(true);
      try {
        return await commitContactMerge(keepId, mergeId, resolutions);
      } catch (err) {
        handleError(err, { operation: 'merging contacts' }, notifier);
        throw err;
      } finally {
        setCommitting(false);
      }
    },
    [resolutions, notifier],
  );

  const reset = useCallback(
    () => {
      // Invalidate any in-flight preview so a response arriving after the
      // dialog closed/reopened cannot populate it.
      requestRef.current += 1;
      setPreview(null);
      setResolutions({});
      setError(null);
      setLoading(false);
    },
    // Stryker disable next-line ArrayDeclaration: callback closes over state setters and a ref only (stable), so its deps array is equivalent either way
    [],
  );

  return {
    preview,
    resolutions,
    loading,
    committing,
    error,
    allConflictsResolved,
    loadPreview,
    setResolution,
    commit,
    reset,
  };
}
