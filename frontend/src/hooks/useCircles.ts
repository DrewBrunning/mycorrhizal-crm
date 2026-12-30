import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  type Circle,
  type CircleMember,
  type CircleMetadata,
  createCircle,
  deleteCircle,
  updateCircle,
} from '../api/circles';
import { listAllCirclesWithMembers } from '../api/fullLists';
import { compareCirclesByName, isDuplicateCircleNameError } from '../utils/circleName';
import { type ErrorNotifier, handleError, handleFetchError } from '../utils/errorHandler';

export function useCircles(notifier?: ErrorNotifier) {
  const [circles, setCircles] = useState<Circle[]>([]);
  const [members, setMembers] = useState<CircleMember[]>([]);
  // Starts true: refresh() always runs on mount, so there's no render where
  // circles are genuinely absent rather than just not-yet-fetched (matches
  // useGraph's convention -- NetworkPage's stale-circle-filter cleanup
  // depends on this to tell "empty" apart from "not loaded yet").
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  // Numbers each refresh, so one that finishes after a newer one is ignored.
  const latestRun = useRef(0);

  const refresh = useCallback(
    async () => {
      const run = ++latestRun.current;
      setLoading(true);
      setError(null);
      try {
        const all = await listAllCirclesWithMembers();
        if (run !== latestRun.current) return;
        setCircles([...all.circles].sort(compareCirclesByName));
        setMembers(all.members);
      } catch (err) {
        if (run === latestRun.current) setError(handleFetchError(err, 'fetching circles'));
      } finally {
        if (run === latestRun.current) setLoading(false);
      }
    },
    // Stryker disable next-line ArrayDeclaration: refresh closes over state setters only (stable), so its deps array is equivalent either way
    [],
  );

  useEffect(
    () => {
      void refresh();
    },
    // Stryker disable next-line ArrayDeclaration: refresh is stable here, so the mount effect runs exactly once under either deps array
    [refresh],
  );

  const circleById = useMemo(() => {
    const m = new Map<string, Circle>();
    for (const c of circles) m.set(c.id, c);
    return m;
  }, [circles]);

  // circleNamesByUid maps a contact VCardUID to the list of Circles it belongs to.
  const circleNamesByUid = useMemo(() => {
    const m = new Map<string, string[]>();
    for (const member of members) {
      const circle = circleById.get(member.circle_id);
      if (!circle) continue;
      const names = m.get(member.member_vcard_uid) || [];
      names.push(circle.name);
      m.set(member.member_vcard_uid, names);
    }
    return m;
  }, [members, circleById]);

  const handleCreate = useCallback(
    async (name: string, metadata?: CircleMetadata) => {
      try {
        // Name-only calls keep the one-argument shape older callers/tests expect.
        const resp = metadata ? await createCircle(name, metadata) : await createCircle(name);
        // Insert in name order now so the new circle is in place before (or
        // without) any reload.
        const created = resp.circle;
        if (created?.id) {
          setCircles((prev) =>
            [...prev.filter((c) => c.id !== created.id), created].sort(compareCirclesByName),
          );
        }
        return resp.circle;
      } catch (err) {
        // A duplicate name is shown inline by the create/rename UI (#2362), so
        // it gets no snackbar on top.
        if (!isDuplicateCircleNameError(err)) {
          handleError(err, { operation: 'creating circle' }, notifier);
        }
        throw err;
      }
    },
    [notifier],
  );

  const handleUpdate = useCallback(
    async (id: string, name: string, metadata?: CircleMetadata) => {
      try {
        if (metadata) await updateCircle(id, name, metadata);
        else await updateCircle(id, name);
        // T65: refresh so a rename is reflected in `circles` without the
        // caller having to remember to do it — matches handleDelete below
        // and useHouseholds' handleUpdate.
        await refresh();
      } catch (err) {
        if (!isDuplicateCircleNameError(err)) {
          handleError(err, { operation: 'updating circle' }, notifier);
        }
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleDelete = useCallback(
    async (id: string) => {
      try {
        await deleteCircle(id);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'deleting circle' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  return {
    circles,
    members,
    circleNamesByUid,
    loading,
    error,
    refresh,
    handleCreate,
    handleUpdate,
    handleDelete,
  };
}
