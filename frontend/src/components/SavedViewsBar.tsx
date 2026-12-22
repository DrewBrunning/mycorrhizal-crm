import BookmarkAddIcon from '@mui/icons-material/BookmarkAdd';
import MoreVertIcon from '@mui/icons-material/MoreVert';
import {
  Alert,
  Box,
  Button,
  Chip,
  DialogActions,
  DialogContent,
  DialogTitle,
  IconButton,
  Menu,
  MenuItem,
  TextField,
  Typography,
} from '@mui/material';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { Circle } from '../api/circles';
import {
  createSavedContactView,
  deleteSavedContactView,
  listSavedContactViews,
  renameSavedContactView,
  type SavedContactView,
} from '../api/savedViews';
import { useSnackbar } from '../context/SnackbarContext';
import { useFocusAfterRemoval } from '../hooks/useFocusAfterRemoval';
import { getErrorMessageOr } from '../utils/errorHandler';
import AppDialog from './AppDialog';
import ShareConfirmDialog from './ShareConfirmDialog';

// The contact list's current filters and sort, as the page holds them.
export interface ContactListFilters {
  search: string;
  circleName: string;
  favorites: boolean;
  hasContactInfo: boolean;
  includeArchived: boolean;
  sort: SavedContactView['sort'];
  order: SavedContactView['order'];
}

interface SavedViewsBarProps {
  filters: ContactListFilters;
  circles: Circle[];
  // Must replace every filter with the view's, including ones it leaves empty.
  onApply: (view: SavedContactView) => void;
}

const byName = (a: SavedContactView, b: SavedContactView) => a.name.localeCompare(b.name);

const circleIsGone = (view: SavedContactView) => !!view.circle_id && view.circle_name === null;

function matches(view: SavedContactView, filters: ContactListFilters) {
  return (
    !circleIsGone(view) &&
    (view.circle_name ?? '') === filters.circleName &&
    view.search === filters.search &&
    view.favorites === filters.favorites &&
    view.has_contact_info === filters.hasContactInfo &&
    view.include_archived === filters.includeArchived &&
    view.sort === filters.sort &&
    view.order === filters.order
  );
}

// Saved contact-list views (issue #3835): one chip per view, each with a
// Rename/Delete menu, and "Save view" for the current filters and sort.
export default function SavedViewsBar({ filters, circles, onApply }: SavedViewsBarProps) {
  const { t } = useTranslation();
  const { showError } = useSnackbar();
  const [views, setViews] = useState<SavedContactView[]>([]);
  const [nameDialog, setNameDialog] = useState<
    { mode: 'create' } | { mode: 'rename'; view: SavedContactView } | null
  >(null);
  const [name, setName] = useState('');
  const [nameError, setNameError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [menu, setMenu] = useState<{ anchor: HTMLElement; view: SavedContactView } | null>(null);
  const [deleting, setDeleting] = useState<SavedContactView | null>(null);
  const [circleGone, setCircleGone] = useState(false);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const deleteFocus = useFocusAfterRemoval(headingRef, views);

  // A best-effort preference list: if it cannot be fetched the bar stays empty
  // and the contact list works as before.
  useEffect(() => {
    let cancelled = false;
    listSavedContactViews()
      .then((loaded) => {
        if (!cancelled) setViews(loaded);
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, []);

  // A view stores the circle's ID, so the selected name has to be found in the
  // loaded circles; until it can be, there is nothing correct to save.
  const circleId = filters.circleName
    ? circles.find((c) => c.name === filters.circleName)?.id
    : null;
  const somethingToSave =
    !!filters.search ||
    !!filters.circleName ||
    filters.favorites ||
    filters.hasContactInfo ||
    filters.includeArchived ||
    filters.sort !== 'name' ||
    filters.order !== 'asc';

  const apply = (view: SavedContactView) => {
    setCircleGone(circleIsGone(view));
    onApply(view);
  };

  const openNameDialog = (next: NonNullable<typeof nameDialog>) => {
    setName(next.mode === 'rename' ? next.view.name : '');
    setNameError(null);
    setNameDialog(next);
  };

  const closeNameDialog = () => {
    if (!saving) setNameDialog(null);
  };

  const submitName = async () => {
    const trimmed = name.trim();
    if (!nameDialog || !trimmed || saving) return;
    setSaving(true);
    setNameError(null);
    try {
      const saved =
        nameDialog.mode === 'rename'
          ? await renameSavedContactView(nameDialog.view.id, trimmed)
          : await createSavedContactView({
              name: trimmed,
              search: filters.search,
              circle_id: circleId ?? null,
              favorites: filters.favorites,
              has_contact_info: filters.hasContactInfo,
              include_archived: filters.includeArchived,
              sort: filters.sort,
              order: filters.order,
            });
      setViews((prev) => [...prev.filter((v) => v.id !== saved.id), saved].sort(byName));
      setNameDialog(null);
    } catch (err) {
      setNameError(getErrorMessageOr(err, t('contacts.savedViews.saveFailed')));
    } finally {
      setSaving(false);
    }
  };

  const confirmDelete = async () => {
    const view = deleting;
    if (!view) return;
    setDeleting(null);
    try {
      await deleteSavedContactView(view.id);
      deleteFocus.request(
        views.map((v) => v.id),
        view.id,
      );
      setViews((prev) => prev.filter((v) => v.id !== view.id));
    } catch (err) {
      showError(getErrorMessageOr(err, t('contacts.savedViews.deleteFailed')));
    }
  };

  return (
    <>
      <Box
        component="section"
        aria-labelledby="saved-views-heading"
        sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 1, mb: 1.5 }}
      >
        <Typography
          id="saved-views-heading"
          ref={headingRef}
          tabIndex={-1}
          variant="subtitle2"
          component="h2"
          sx={{ color: 'text.secondary', mr: 0.5 }}
        >
          {t('contacts.savedViews.label')}
        </Typography>
        {views.map((view) => {
          const active = matches(view, filters);
          return (
            <Box
              key={view.id}
              sx={{ display: 'flex', alignItems: 'center', minWidth: 0, maxWidth: '100%' }}
            >
              <Chip
                component="button"
                type="button"
                label={view.name}
                title={view.name}
                clickable
                color={active ? 'primary' : 'default'}
                variant={active ? 'filled' : 'outlined'}
                aria-pressed={active}
                onClick={() => apply(view)}
                // A long name shrinks and truncates (the label already has an
                // ellipsis); 44px touch targets on phones.
                sx={{ minWidth: 0, height: { xs: 44, sm: 36 } }}
              />
              <IconButton
                ref={deleteFocus.register(view.id)}
                size="small"
                aria-label={t('contacts.savedViews.actionsFor', { name: view.name })}
                aria-haspopup="menu"
                onClick={(e) => setMenu({ anchor: e.currentTarget, view })}
                sx={{ flexShrink: 0, minWidth: { xs: 44, sm: 36 }, minHeight: { xs: 44, sm: 36 } }}
              >
                <MoreVertIcon fontSize="small" />
              </IconButton>
            </Box>
          );
        })}
        <Button
          size="small"
          variant="outlined"
          startIcon={<BookmarkAddIcon />}
          disabled={!somethingToSave || circleId === undefined}
          onClick={() => openNameDialog({ mode: 'create' })}
          sx={{ whiteSpace: 'nowrap', minHeight: { xs: 44, sm: 36 } }}
        >
          {t('contacts.savedViews.saveCurrent')}
        </Button>
      </Box>
      {circleGone && (
        <Alert
          severity="warning"
          data-testid="saved-view-notice"
          onClose={() => setCircleGone(false)}
          sx={{ mb: 1.5 }}
        >
          {t('contacts.savedViews.missingCircle')}
        </Alert>
      )}
      <Menu anchorEl={menu?.anchor ?? null} open={!!menu} onClose={() => setMenu(null)}>
        <MenuItem
          onClick={() => {
            if (menu) openNameDialog({ mode: 'rename', view: menu.view });
            setMenu(null);
          }}
        >
          {t('contacts.savedViews.rename')}
        </MenuItem>
        <MenuItem
          onClick={() => {
            if (menu) setDeleting(menu.view);
            setMenu(null);
          }}
        >
          {t('contacts.savedViews.delete')}
        </MenuItem>
      </Menu>
      <AppDialog open={nameDialog !== null} onClose={closeNameDialog} fullWidth maxWidth="xs">
        <DialogTitle>
          {nameDialog?.mode === 'rename'
            ? t('contacts.savedViews.renameTitle')
            : t('contacts.savedViews.saveCurrent')}
        </DialogTitle>
        <DialogContent>
          <TextField
            margin="dense"
            fullWidth
            size="small"
            label={t('contacts.savedViews.nameLabel')}
            value={name}
            onChange={(e) => {
              setName(e.target.value);
              setNameError(null);
            }}
            error={!!nameError}
            helperText={nameError ?? undefined}
            slotProps={{ htmlInput: { maxLength: 100 } }}
            onKeyDown={(e) => {
              if (e.key === 'Enter') {
                e.preventDefault();
                void submitName();
              }
            }}
          />
        </DialogContent>
        <DialogActions>
          <Button onClick={closeNameDialog}>{t('common.cancel')}</Button>
          <Button
            variant="contained"
            onClick={() => void submitName()}
            disabled={!name.trim() || saving}
          >
            {t('contacts.savedViews.save')}
          </Button>
        </DialogActions>
      </AppDialog>
      <ShareConfirmDialog
        open={deleting !== null}
        title={t('contacts.savedViews.deleteTitle')}
        body={t('contacts.savedViews.deleteConfirm', { name: deleting?.name ?? '' })}
        confirmLabel={t('contacts.savedViews.delete')}
        onConfirm={() => void confirmDelete()}
        onCancel={() => setDeleting(null)}
      />
    </>
  );
}
