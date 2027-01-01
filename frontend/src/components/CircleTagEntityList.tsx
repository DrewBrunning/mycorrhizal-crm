import CloseIcon from '@mui/icons-material/Close';
import DeleteIcon from '@mui/icons-material/Delete';
import EditIcon from '@mui/icons-material/Edit';
import InfoOutlinedIcon from '@mui/icons-material/InfoOutlined';
import SaveIcon from '@mui/icons-material/Save';
import ShareIcon from '@mui/icons-material/Share';
import {
  Box,
  Button,
  CircularProgress,
  IconButton,
  List,
  ListItem,
  ListItemText,
  Paper,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRefocusAfterFailure } from '../hooks/useRefocusAfterFailure';
import { isDuplicateCircleNameError } from '../utils/circleName';
import { getErrorMessage } from '../utils/errorHandler';

// T65: circles and tags are structurally identical (id + name + a member
// count) and get the exact same rename/delete/create UI — one shared list
// keeps that in one place instead of two near-duplicate components. The
// entity-specific labels/copy stay with the caller (CirclesTagsPage), which
// is what keeps `api/circles.ts`/`hooks/useCircles.ts` and
// `api/tags.ts`/`hooks/useTags.ts` themselves separate per-entity, matching
// how the backend models them.
export interface CircleTagEntityListItem {
  id: string;
  name: string;
  memberCount: number;
  // Circles only (issue #1995): optional description line and palette colour.
  description?: string;
  color?: string;
}

interface CircleTagEntityListProps {
  items: CircleTagEntityListItem[];
  loading: boolean;
  // The list's load failed (issue #1779): "nothing here yet" would be untrue, so the empty
  // copy is suppressed; the page renders the shared LoadError above this list.
  loadFailed?: boolean;
  newPlaceholder: string;
  addLabel: string;
  emptyLabel: string;
  memberCountLabel: (count: number) => string;
  // May be async so a caller can pre-flight server state (e.g. the CardDAV
  // sync scope) before asking for confirmation (issue #1993).
  deleteConfirmLabel: (name: string, id: string) => string | Promise<string>;
  onCreate: (name: string) => Promise<void>;
  onRename: (id: string, name: string) => Promise<void>;
  onDelete: (id: string) => Promise<void>;
  // When set, each row gets a "details" button that calls this with the item id.
  onOpen?: (id: string) => void;
  // Circles only (standing shares, ADR 0042): when set, each row gets a Share button.
  onShare?: (item: CircleTagEntityListItem) => void;
}

export default function CircleTagEntityList({
  items,
  loading,
  loadFailed = false,
  newPlaceholder,
  addLabel,
  emptyLabel,
  memberCountLabel,
  deleteConfirmLabel,
  onCreate,
  onRename,
  onDelete,
  onOpen,
  onShare,
}: CircleTagEntityListProps) {
  // Generic action labels for the icon-only row buttons (save/cancel/edit/
  // delete) come from `common.*` directly rather than the caller-supplied
  // entity copy — they are entity-agnostic, and passing four more props per
  // call site would outweigh the benefit.
  const { t } = useTranslation();
  const [newName, setNewName] = useState('');
  const [creating, setCreating] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editValue, setEditValue] = useState('');
  const [savingId, setSavingId] = useState<string | null>(null);
  const [deletingId, setDeletingId] = useState<string | null>(null);
  // Inline duplicate-name messages (issue #2362); other failures are already
  // surfaced by the caller's notifier.
  const [addError, setAddError] = useState<string | null>(null);
  const [editError, setEditError] = useState<string | null>(null);

  const refocus = useRefocusAfterFailure(`${creating}:${savingId}:${deletingId}`);

  const handleAdd = async () => {
    const trimmed = newName.trim();
    if (!trimmed) return;
    setCreating(true);
    setAddError(null);
    try {
      await onCreate(trimmed);
      setNewName('');
    } catch (err) {
      // Other failures are already reported by the caller's notifier; swallowing
      // them here avoids an unhandled rejection from the fire-and-forget handler.
      if (isDuplicateCircleNameError(err)) setAddError(getErrorMessage(err));
    } finally {
      setCreating(false);
    }
  };

  const startEdit = (item: CircleTagEntityListItem) => {
    setEditingId(item.id);
    setEditValue(item.name);
    setEditError(null);
  };

  const cancelEdit = () => {
    setEditingId(null);
    setEditValue('');
    setEditError(null);
  };

  const saveEdit = async (id: string) => {
    const trimmed = editValue.trim();
    if (!trimmed) return;
    setSavingId(id);
    setEditError(null);
    try {
      await onRename(id, trimmed);
      setEditingId(null);
      setEditValue('');
    } catch (err) {
      if (isDuplicateCircleNameError(err)) setEditError(getErrorMessage(err));
    } finally {
      setSavingId(null);
    }
  };

  const handleDeleteClick = async (item: CircleTagEntityListItem) => {
    if (!window.confirm(await deleteConfirmLabel(item.name, item.id))) return;
    setDeletingId(item.id);
    try {
      await onDelete(item.id);
    } finally {
      setDeletingId(null);
    }
  };

  return (
    <Box>
      <Paper variant="outlined">
        {items.length === 0 && loadFailed ? null : items.length === 0 && !loading ? (
          <Box sx={{ p: 3, textAlign: 'center' }}>
            <Typography
              sx={{
                color: 'text.secondary',
              }}
            >
              {emptyLabel}
            </Typography>
          </Box>
        ) : (
          <List disablePadding>
            {items.map((item) => {
              const isEditing = editingId === item.id;
              const isSaving = savingId === item.id;
              const isDeleting = deletingId === item.id;
              return (
                <ListItem
                  key={item.id}
                  divider
                  sx={{ gap: 1, pr: (onOpen ? 17 : 12) + (onShare ? 5 : 0) }}
                  secondaryAction={
                    isEditing ? (
                      <Stack direction="row" spacing={0.5}>
                        <IconButton
                          size="small"
                          color="primary"
                          onClick={(e) => {
                            refocus(e.currentTarget);
                            void saveEdit(item.id);
                          }}
                          disabled={isSaving}
                          aria-label={t('common.save')}
                        >
                          {isSaving ? (
                            <CircularProgress size={16} />
                          ) : (
                            <SaveIcon fontSize="small" />
                          )}
                        </IconButton>
                        <IconButton
                          size="small"
                          onClick={cancelEdit}
                          disabled={isSaving}
                          aria-label={t('common.cancel')}
                        >
                          <CloseIcon fontSize="small" />
                        </IconButton>
                      </Stack>
                    ) : (
                      <Stack direction="row" spacing={0.5}>
                        {onOpen && (
                          <IconButton
                            size="small"
                            onClick={() => onOpen(item.id)}
                            aria-label={t('circlesTags.openDetailsNamed', { name: item.name })}
                          >
                            <InfoOutlinedIcon fontSize="small" />
                          </IconButton>
                        )}
                        {onShare && (
                          <IconButton
                            size="small"
                            onClick={() => onShare(item)}
                            aria-label={t('standingShares.shareCircle', { name: item.name })}
                          >
                            <ShareIcon fontSize="small" />
                          </IconButton>
                        )}
                        <IconButton
                          size="small"
                          onClick={() => startEdit(item)}
                          disabled={isDeleting}
                          aria-label={t('common.editNamed', { name: item.name })}
                        >
                          <EditIcon fontSize="small" />
                        </IconButton>
                        <IconButton
                          size="small"
                          color="error"
                          onClick={(e) => {
                            refocus(e.currentTarget);
                            void handleDeleteClick(item);
                          }}
                          disabled={isDeleting}
                          aria-label={t('common.deleteNamed', { name: item.name })}
                        >
                          {isDeleting ? (
                            <CircularProgress size={16} />
                          ) : (
                            <DeleteIcon fontSize="small" />
                          )}
                        </IconButton>
                      </Stack>
                    )
                  }
                >
                  {isEditing ? (
                    <TextField
                      size="small"
                      value={editValue}
                      onChange={(e) => {
                        setEditValue(e.target.value);
                        setEditError(null);
                      }}
                      error={Boolean(editError)}
                      helperText={editError ?? undefined}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter') void saveEdit(item.id);
                        if (e.key === 'Escape') cancelEdit();
                      }}
                      autoFocus
                      fullWidth
                      sx={{ maxWidth: 320 }}
                    />
                  ) : (
                    <>
                      {item.color && (
                        <Box
                          data-testid="circle-color-dot"
                          sx={{
                            width: 12,
                            height: 12,
                            borderRadius: '50%',
                            flexShrink: 0,
                            bgcolor: item.color,
                          }}
                        />
                      )}
                      <ListItemText
                        primary={item.name}
                        secondary={
                          item.description
                            ? `${memberCountLabel(item.memberCount)} · ${item.description}`
                            : memberCountLabel(item.memberCount)
                        }
                        slotProps={{ secondary: { sx: { overflowWrap: 'anywhere' } } }}
                      />
                    </>
                  )}
                </ListItem>
              );
            })}
          </List>
        )}
      </Paper>
      {/* T71 precedent: flexWrap + minWidth:0 keeps this add row usable at
          phone widths instead of overflowing. */}
      <Stack
        direction="row"
        spacing={1}
        sx={{
          flexWrap: 'wrap',
          gap: 1,
          mt: 2,
        }}
      >
        <TextField
          size="small"
          placeholder={newPlaceholder}
          value={newName}
          onChange={(e) => {
            setNewName(e.target.value);
            setAddError(null);
          }}
          error={Boolean(addError)}
          helperText={addError ?? undefined}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && newName.trim()) void handleAdd();
          }}
          sx={{ flexGrow: 1, minWidth: 0 }}
        />
        <Button
          variant="contained"
          onClick={(e) => {
            refocus(e.currentTarget);
            void handleAdd();
          }}
          disabled={!newName.trim() || creating}
        >
          {addLabel}
        </Button>
      </Stack>
    </Box>
  );
}
