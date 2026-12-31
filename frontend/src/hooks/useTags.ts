import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { listAllTagsWithContacts } from '../api/fullLists';
import { type ContactTag, createTag, deleteTag, type Tag, updateTag } from '../api/tags';
import { type ErrorNotifier, handleError, handleFetchError } from '../utils/errorHandler';

export function useTags(notifier?: ErrorNotifier) {
  const [tags, setTags] = useState<Tag[]>([]);
  const [contacts, setContacts] = useState<ContactTag[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Numbers each refresh, so one that finishes after a newer one is ignored.
  const latestRun = useRef(0);

  const refresh = useCallback(
    async () => {
      const run = ++latestRun.current;
      setLoading(true);
      setError(null);
      try {
        const all = await listAllTagsWithContacts();
        if (run !== latestRun.current) return;
        setTags(all.tags);
        setContacts(all.contacts);
      } catch (err) {
        if (run === latestRun.current) setError(handleFetchError(err, 'fetching tags'));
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

  const tagById = useMemo(() => {
    const m = new Map<string, Tag>();
    for (const t of tags) m.set(t.id, t);
    return m;
  }, [tags]);

  // tagNamesByUid maps a contact VCardUID to the list of Tag names it has.
  const tagNamesByUid = useMemo(() => {
    const m = new Map<string, string[]>();
    for (const ct of contacts) {
      const tag = tagById.get(ct.tag_id);
      if (!tag) continue;
      const names = m.get(ct.contact_vcard_uid) || [];
      names.push(tag.name);
      m.set(ct.contact_vcard_uid, names);
    }
    return m;
  }, [contacts, tagById]);

  const handleCreate = useCallback(
    async (name: string) => {
      try {
        const resp = await createTag(name);
        return resp.tag;
      } catch (err) {
        handleError(err, { operation: 'creating tag' }, notifier);
        throw err;
      }
    },
    [notifier],
  );

  const handleUpdate = useCallback(
    async (id: string, name: string) => {
      try {
        await updateTag(id, name);
        // T65: refresh so a rename is reflected in `tags` without the caller
        // having to remember to do it — matches handleDelete below and
        // useHouseholds' handleUpdate.
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'updating tag' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleDelete = useCallback(
    async (id: string) => {
      try {
        await deleteTag(id);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'deleting tag' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  return {
    tags,
    contacts,
    tagNamesByUid,
    loading,
    error,
    refresh,
    handleCreate,
    handleUpdate,
    handleDelete,
  };
}
