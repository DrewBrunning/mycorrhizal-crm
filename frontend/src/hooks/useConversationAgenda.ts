import { useCallback, useMemo, useRef, useState } from 'react';
import {
  type ConversationAgenda,
  createConversationAgenda,
  deleteConversationAgenda,
  discussConversationAgenda,
  updateConversationAgenda,
} from '../api/conversationAgenda';
import { listAllConversationAgenda } from '../api/fullLists';
import { handleFetchError } from '../utils/errorHandler';

// useConversationAgenda backs the contact page's conversation-agenda surface
// (T21): the list of "things to bring up next time I see them" for one
// contact. Items are keyed to the contact by VCardUID (entityId) and resolved
// by marking them discussed — never by a date.
export function useConversationAgenda(entityId: string | undefined) {
  const [items, setItems] = useState<ConversationAgenda[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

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
        const all = await listAllConversationAgenda(uid);
        if (run !== latestRun.current) return;
        setItems(all);
      } catch (err) {
        if (run === latestRun.current)
          setError(handleFetchError(err, 'fetching conversation agenda'));
      } finally {
        if (run === latestRun.current) setLoading(false);
      }
    },
    [entityId],
  );

  const openItems = useMemo(() => items.filter((i) => i.discussed_at == null), [items]);
  const discussedItems = useMemo(() => items.filter((i) => i.discussed_at != null), [items]);

  const handleCreate = useCallback(
    async (data: { entity_id: string; content: string; reference_url?: string }) => {
      await createConversationAgenda(data);
      await refresh();
    },
    [refresh],
  );

  const handleUpdate = useCallback(
    async (id: string, data: { entity_id: string; content: string; reference_url?: string }) => {
      await updateConversationAgenda(id, data);
      await refresh();
    },
    [refresh],
  );

  const handleDiscuss = useCallback(
    async (id: string, activityId?: number) => {
      await discussConversationAgenda(id, activityId);
      await refresh();
    },
    [refresh],
  );

  const handleDelete = useCallback(
    async (id: string) => {
      await deleteConversationAgenda(id);
      await refresh();
    },
    [refresh],
  );

  return {
    items,
    openItems,
    discussedItems,
    loading,
    error,
    refresh,
    handleCreate,
    handleUpdate,
    handleDiscuss,
    handleDelete,
  };
}
