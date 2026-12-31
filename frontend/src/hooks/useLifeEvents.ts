import { useCallback, useEffect, useRef, useState } from 'react';
import { isPreconditionFailed } from '../api/client';
import { type Contact, getContactsByUid } from '../api/contacts';
import { listAllLifeEvents } from '../api/fullLists';
import {
  createLifeEvent,
  deleteLifeEvent,
  type LifeEvent,
  type LifeEventInputData,
  updateLifeEvent,
} from '../api/lifeEvents';
import { handleFetchError } from '../utils/errorHandler';

export function useLifeEvents(
  entityId: string | undefined,
  // Called when an update/delete is rejected with 412 (the event changed
  // elsewhere; ADR 0008).
  onConflict?: () => void,
) {
  const [events, setEvents] = useState<LifeEvent[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [contactsByUid, setContactsByUid] = useState<Map<string, Contact>>(new Map());

  // Numbers each refresh, so one that finishes after a newer one is ignored.
  const latestRun = useRef(0);

  const refresh = useCallback(
    async (overrideEntityId?: string) => {
      const uid = overrideEntityId ?? entityId;
      if (!uid) return;
      const run = ++latestRun.current;
      setLoading(true);
      setError(null);
      try {
        const fetched = await listAllLifeEvents(uid);
        if (run !== latestRun.current) return;
        setEvents(fetched);
        setTotal(fetched.length);

        const relatedUids: string[] = [];
        for (const e of fetched) {
          if (e.related_entity_ids) {
            for (const rid of e.related_entity_ids) {
              if (rid !== uid && !relatedUids.includes(rid)) {
                relatedUids.push(rid);
              }
            }
          }
        }
        const related = relatedUids.length > 0 ? await getContactsByUid(relatedUids) : new Map();
        if (run !== latestRun.current) return;
        setContactsByUid(related);
      } catch (err) {
        if (run === latestRun.current) setError(handleFetchError(err, 'fetching life events'));
      } finally {
        if (run === latestRun.current) setLoading(false);
      }
    },
    [entityId],
  );

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const handleCreate = useCallback(
    async (data: LifeEventInputData) => {
      await createLifeEvent(data);
      await refresh();
    },
    [refresh],
  );

  const handleUpdate = useCallback(
    async (id: string, data: LifeEventInputData, revision?: number) => {
      try {
        await updateLifeEvent(id, data, revision);
      } catch (err) {
        // Rethrown so the dialog stays open ("keep editing").
        if (onConflict && isPreconditionFailed(err)) onConflict();
        throw err;
      }
      await refresh();
    },
    [refresh, onConflict],
  );

  const handleDelete = useCallback(
    async (id: string) => {
      try {
        await deleteLifeEvent(id, events.find((e) => e.id === id)?.revision);
      } catch (err) {
        if (onConflict && isPreconditionFailed(err)) {
          onConflict();
          return;
        }
        throw err;
      }
      await refresh();
    },
    [refresh, onConflict, events],
  );

  return {
    events,
    total,
    contactsByUid,
    loading,
    error,
    refresh,
    handleCreate,
    handleUpdate,
    handleDelete,
  };
}
