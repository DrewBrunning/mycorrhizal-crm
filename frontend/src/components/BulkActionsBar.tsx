import {
  Box,
  Button,
  Checkbox,
  FormControl,
  FormControlLabel,
  InputLabel,
  MenuItem,
  Select,
  Tooltip,
  Typography,
} from '@mui/material';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { Circle } from '../api/circles';
import type { Tag } from '../api/tags';
import Surface from './Surface';

interface BulkActionsBarProps {
  selectedCount: number;
  loadedCount: number;
  allSelected: boolean;
  circles: Circle[];
  tags: Tag[];
  busy: boolean;
  onSelectAll: () => void;
  onClear: () => void;
  onAddCircle: (circleId: string) => Promise<void>;
  onRemoveCircle: (circleId: string) => Promise<void>;
  onAddTag: (tagId: string) => Promise<void>;
  onRemoveTag: (tagId: string) => Promise<void>;
  onArchive: () => Promise<void>;
  onUnarchive: () => Promise<void>;
  onEditFields: () => void;
  onMerge: () => void;
  onDelete: () => Promise<void>;
}

// The bulk-action bar for the contacts list (N5). The "Select all" control is
// always visible once there are contacts; the actions appear only while a
// selection is active. Selection is keyed by Contact.VCardUID and survives
// pagination ("load more" appends without touching it).
export default function BulkActionsBar({
  selectedCount,
  loadedCount,
  allSelected,
  circles,
  tags,
  busy,
  onSelectAll,
  onClear,
  onAddCircle,
  onRemoveCircle,
  onAddTag,
  onRemoveTag,
  onArchive,
  onUnarchive,
  onEditFields,
  onMerge,
  onDelete,
}: BulkActionsBarProps) {
  const { t } = useTranslation();
  const [circleId, setCircleId] = useState('');
  const [tagId, setTagId] = useState('');

  if (loadedCount === 0) return null;

  return (
    <Surface
      variant="inset"
      sx={{
        mb: { xs: 1, sm: 2 },
        p: { xs: 0.5, sm: 1.5 },
        display: 'flex',
        alignItems: 'center',
        gap: 1,
        flexWrap: 'wrap',
      }}
    >
      <FormControlLabel
        control={
          <Checkbox
            size="small"
            checked={allSelected && selectedCount > 0}
            indeterminate={selectedCount > 0 && !allSelected}
            disabled={busy || loadedCount === 0}
            onChange={onSelectAll}
            slotProps={{
              input: { 'aria-label': t('bulk.selectAll') },
            }}
          />
        }
        label={t('bulk.selectAll')}
        sx={{ mr: 1 }}
      />

      {/* #2365: the actions are always mounted so the bar keeps the same
          height before and after the first selection; with nothing selected
          they are invisible (and out of the tab order / a11y tree) but still
          take their layout space, so the rows below never shift. */}
      <Box
        data-testid="bulk-actions"
        sx={{
          // The children stay flex items of the bar, so wrapping is unchanged.
          display: 'contents',
          visibility: selectedCount > 0 ? 'visible' : 'hidden',
        }}
      >
        <>
          <Typography variant="body2" sx={{ fontWeight: 500, whiteSpace: 'nowrap' }}>
            {t('bulk.selected', { count: selectedCount })}
          </Typography>
          <Button size="small" onClick={onClear} disabled={busy}>
            {t('bulk.clear')}
          </Button>

          <FormControl size="small" sx={{ minWidth: 160 }}>
            <InputLabel id="bulk-circle-label">{t('bulk.selectCircle')}</InputLabel>
            <Select
              labelId="bulk-circle-label"
              label={t('bulk.selectCircle')}
              value={circleId}
              onChange={(e) => setCircleId(e.target.value)}
              disabled={busy}
              size="small"
            >
              {circles.map((circle) => (
                <MenuItem key={circle.id} value={circle.id}>
                  {circle.name}
                </MenuItem>
              ))}
            </Select>
          </FormControl>
          <Button
            size="small"
            variant="outlined"
            disabled={busy || !circleId}
            onClick={() => void onAddCircle(circleId)}
          >
            {t('bulk.addCircle')}
          </Button>
          <Button
            size="small"
            variant="outlined"
            disabled={busy || !circleId}
            onClick={() => void onRemoveCircle(circleId)}
          >
            {t('bulk.removeCircle')}
          </Button>

          <FormControl size="small" sx={{ minWidth: 140 }}>
            <InputLabel id="bulk-tag-label">{t('bulk.selectTag')}</InputLabel>
            <Select
              labelId="bulk-tag-label"
              label={t('bulk.selectTag')}
              value={tagId}
              onChange={(e) => setTagId(e.target.value)}
              disabled={busy}
              size="small"
            >
              {tags.map((tag) => (
                <MenuItem key={tag.id} value={tag.id}>
                  {tag.name}
                </MenuItem>
              ))}
            </Select>
          </FormControl>
          <Button
            size="small"
            variant="outlined"
            disabled={busy || !tagId}
            onClick={() => void onAddTag(tagId)}
          >
            {t('bulk.addTag')}
          </Button>
          <Button
            size="small"
            variant="outlined"
            disabled={busy || !tagId}
            onClick={() => void onRemoveTag(tagId)}
          >
            {t('bulk.removeTag')}
          </Button>

          <Button size="small" variant="outlined" disabled={busy} onClick={() => void onArchive()}>
            {t('bulk.archive')}
          </Button>
          <Button
            size="small"
            variant="outlined"
            disabled={busy}
            onClick={() => void onUnarchive()}
          >
            {t('bulk.unarchive')}
          </Button>
          <Button size="small" variant="outlined" disabled={busy} onClick={onEditFields}>
            {t('bulk.editFields')}
          </Button>
          {/* #2197: merge takes two or more selected contacts; the page folds
              them into one primary, pair by pair. */}
          <Tooltip title={selectedCount >= 2 ? '' : t('bulk.mergeSelectAtLeastTwoHint')}>
            <span>
              <Button
                size="small"
                variant="outlined"
                disabled={busy || selectedCount < 2}
                onClick={onMerge}
              >
                {t('bulk.merge')}
              </Button>
            </span>
          </Tooltip>
          <Button
            size="small"
            variant="outlined"
            color="error"
            // error.main on the action.selected bar is 3.98:1 (< 4.5:1 AA);
            // error.dark clears it in light mode. Dark mode keeps error.main
            // (the brightened dark-theme red already passes on that surface).
            sx={(theme) => ({
              color: 'error.dark',
              ...theme.applyStyles('dark', { color: theme.palette.error.main }),
            })}
            disabled={busy}
            onClick={() => void onDelete()}
          >
            {t('bulk.delete')}
          </Button>
        </>
      </Box>
    </Surface>
  );
}
