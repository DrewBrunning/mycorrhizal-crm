import { useCallback, useMemo, useState } from 'react';
import { type Contact, getContactsByUid } from '../api/contacts';
import {
  acceptRelationshipEdge,
  createRelationshipEdge,
  deleteRelationshipEdge,
  getOtherPartyId,
  getRelationshipEdges,
  type RelationshipEdge,
  type RelationshipEdgeInput,
  rejectRelationshipEdge,
  updateRelationshipEdge,
} from '../api/relationshipEdges';
import { type ErrorNotifier, handleError, handleFetchError } from '../utils/errorHandler';

export function useRelationshipEdges(
  viewedContactUid: string | undefined,
  notifier?: ErrorNotifier,
) {
  const [edges, setEdges] = useState<RelationshipEdge[]>([]);
  const [contactsByUid, setContactsByUid] = useState<Map<string, Contact>>(new Map());
  const [relationshipDialogOpen, setRelationshipDialogOpen] = useState(false);
  const [editingEdge, setEditingEdge] = useState<RelationshipEdge | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // True when the last fetch returned a next_cursor (#3165): `edges` is then
  // only the first page.
  const [hasMore, setHasMore] = useState(false);

  const confirmedEdges = useMemo(() => edges.filter((e) => e.status === 'confirmed'), [edges]);
  const suggestedEdges = useMemo(() => edges.filter((e) => e.status === 'suggested'), [edges]);

  // Accepts an optional override uid so the very first load (before
  // viewedContactUid is available via state -- the caller's own record is
  // still resolving) can pass the freshly-fetched uid directly instead of
  // this callback closing over an undefined value from the render that
  // instantiated it.
  const refreshRelationshipEdges = useCallback(
    async (overrideUid?: string) => {
      const uid = overrideUid ?? viewedContactUid;
      if (!uid) return;
      setLoading(true);
      setError(null);
      try {
        const response = await getRelationshipEdges({ contactId: uid, limit: 100 });
        const fetched = response.relationship_edges || [];
        setEdges(fetched);
        setHasMore(Boolean(response.next_cursor));
        const otherUids = fetched.map((e) => getOtherPartyId(e, uid));
        setContactsByUid(otherUids.length > 0 ? await getContactsByUid(otherUids) : new Map());
      } catch (err) {
        setError(handleFetchError(err, 'fetching relationship edges'));
      } finally {
        setLoading(false);
      }
    },
    [viewedContactUid],
  );

  const handleSaveRelationshipEdge = async (input: RelationshipEdgeInput) => {
    try {
      if (editingEdge) {
        await updateRelationshipEdge(editingEdge.id, input);
      } else {
        await createRelationshipEdge(input);
      }
      await refreshRelationshipEdges();
      setRelationshipDialogOpen(false);
      setEditingEdge(null);
    } catch (err) {
      handleError(err, { operation: 'saving relationship' }, notifier);
      throw err;
    }
  };

  const handleEditRelationshipEdge = (edge: RelationshipEdge) => {
    setEditingEdge(edge);
    setRelationshipDialogOpen(true);
  };

  const handleDeleteRelationshipEdge = async (edgeId: string) => {
    try {
      await deleteRelationshipEdge(edgeId);
      await refreshRelationshipEdges();
    } catch (err) {
      handleError(err, { operation: 'deleting relationship' }, notifier);
      throw err;
    }
  };

  const handleAcceptSuggestion = async (edgeId: string) => {
    try {
      await acceptRelationshipEdge(edgeId);
      await refreshRelationshipEdges();
    } catch (err) {
      handleError(err, { operation: 'accepting suggested relationship' }, notifier);
      throw err;
    }
  };

  const handleRejectSuggestion = async (edgeId: string) => {
    try {
      await rejectRelationshipEdge(edgeId);
      await refreshRelationshipEdges();
    } catch (err) {
      handleError(err, { operation: 'rejecting suggested relationship' }, notifier);
      throw err;
    }
  };

  const handleAddRelationshipEdge = () => {
    setEditingEdge(null);
    setRelationshipDialogOpen(true);
  };

  return {
    edges,
    confirmedEdges,
    suggestedEdges,
    hasMore,
    contactsByUid,
    relationshipDialogOpen,
    editingEdge,
    loading,
    error,
    refreshRelationshipEdges,
    handleSaveRelationshipEdge,
    handleEditRelationshipEdge,
    handleDeleteRelationshipEdge,
    handleAcceptSuggestion,
    handleRejectSuggestion,
    handleAddRelationshipEdge,
    setRelationshipDialogOpen,
    setEditingEdge,
  };
}
