import { useCallback, useEffect, useRef, useState } from 'react';
import { listAllHouseholdsWithMembers } from '../api/fullLists';
import {
  addHouseholdMember,
  createHousehold,
  deleteHousehold,
  type Household,
  type HouseholdInput,
  type HouseholdMember,
  removeHouseholdMember,
  suggestHouseholdRelationships,
  updateHousehold,
  updateHouseholdMember,
} from '../api/households';
import { type ErrorNotifier, handleError, handleFetchError } from '../utils/errorHandler';

export function useHouseholds(notifier?: ErrorNotifier) {
  const [households, setHouseholds] = useState<Household[]>([]);
  const [members, setMembers] = useState<HouseholdMember[]>([]);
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
        const all = await listAllHouseholdsWithMembers();
        if (run !== latestRun.current) return;
        setHouseholds(all.households);
        setMembers(all.members);
      } catch (err) {
        if (run === latestRun.current) setError(handleFetchError(err, 'fetching households'));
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

  const handleCreate = useCallback(
    async (input: HouseholdInput) => {
      try {
        const created = await createHousehold(input);
        await refresh();
        return created;
      } catch (err) {
        handleError(err, { operation: 'creating household' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleUpdate = useCallback(
    async (id: string, input: HouseholdInput) => {
      try {
        await updateHousehold(id, input);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'updating household' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleDelete = useCallback(
    async (id: string) => {
      try {
        await deleteHousehold(id);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'deleting household' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleAddMember = useCallback(
    async (householdId: string, memberVCardUid: string, role?: string) => {
      try {
        await addHouseholdMember(householdId, {
          member_vcard_uid: memberVCardUid,
          role: role || undefined,
        });
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'adding household member' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleRemoveMember = useCallback(
    async (householdId: string, memberVCardUid: string) => {
      try {
        await removeHouseholdMember(householdId, memberVCardUid);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'removing household member' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleUpdateMember = useCallback(
    async (householdId: string, memberVCardUid: string, role: string) => {
      try {
        await updateHouseholdMember(householdId, memberVCardUid, role);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'updating household member role' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  // Runs the suggestion trigger. Returns the number of newly-created
  // suggested edges so the caller can surface "N new suggestions" to the
  // user (re-runs typically return 0).
  const handleSuggestRelationships = useCallback(
    async (householdId: string): Promise<number> => {
      try {
        const response = await suggestHouseholdRelationships(householdId);
        return response.total;
      } catch (err) {
        handleError(err, { operation: 'generating relationship suggestions' }, notifier);
        throw err;
      }
    },
    [notifier],
  );

  return {
    households,
    members,
    loading,
    error,
    refresh,
    handleCreate,
    handleUpdate,
    handleDelete,
    handleAddMember,
    handleRemoveMember,
    handleUpdateMember,
    handleSuggestRelationships,
  };
}
