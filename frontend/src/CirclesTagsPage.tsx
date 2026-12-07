import { Box, LinearProgress, Tab, Tabs, Typography } from '@mui/material';
import { type SyntheticEvent, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useSearchParams } from 'react-router';
import { getCardDAVSyncScope } from './api/carddavSyncScope';
import CircleDetailDialog from './components/CircleDetailDialog';
import CircleTagEntityList from './components/CircleTagEntityList';
import LoadError from './components/LoadError';
import PageHeader from './components/PageHeader';
import StandingShareDialog from './components/StandingShareDialog';
import { useSnackbar } from './context/SnackbarContext';
import { useCircles } from './hooks/useCircles';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { useTags } from './hooks/useTags';
import { circleColorHex } from './utils/circleColors';

// T65: the backend, API client and hooks (useCircles/useTags) already had
// full rename/delete support — no page called it. This is the missing
// entry point, mirroring Android's standalone CirclesScreen/TagsScreen
// rather than bolting rename/delete onto the existing side-effect-only
// surfaces (ContactHeader's per-contact add rows, the Contacts filter
// dropdown) — those stay create-only, exactly as they are today.
type TabKey = 'circles' | 'tags';

export default function CirclesTagsPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('nav.circlesTags'));
  const { showError, showSuccess } = useSnackbar();
  const [searchParams, setSearchParams] = useSearchParams();
  const tab: TabKey = searchParams.get('tab') === 'tags' ? 'tags' : 'circles';

  const {
    circles,
    members: circleMembers,
    loading: circlesLoading,
    error: circlesError,
    refresh: refreshCircles,
    handleCreate: handleCreateCircle,
    handleUpdate: handleUpdateCircle,
    handleDelete: handleDeleteCircle,
  } = useCircles({ showError });

  const {
    tags,
    contacts: tagContacts,
    loading: tagsLoading,
    error: tagsError,
    refresh: refreshTags,
    handleCreate: handleCreateTag,
    handleUpdate: handleUpdateTag,
    handleDelete: handleDeleteTag,
  } = useTags({ showError });

  const [openCircleId, setOpenCircleId] = useState<string | null>(null);
  // Standing share (ADR 0042, #2292): the circle whose Share dialog is open.
  const [sharingCircleId, setSharingCircleId] = useState<string | null>(null);
  const openCircle = circles.find((c) => c.id === openCircleId) ?? null;

  const circleItems = useMemo(() => {
    const counts = new Map<string, number>();
    for (const m of circleMembers) counts.set(m.circle_id, (counts.get(m.circle_id) || 0) + 1);
    return circles.map((c) => ({
      id: c.id,
      name: c.name,
      memberCount: counts.get(c.id) || 0,
      description: c.description,
      color: circleColorHex(c.color),
    }));
  }, [circles, circleMembers]);

  const tagItems = useMemo(() => {
    const counts = new Map<string, number>();
    for (const ct of tagContacts) counts.set(ct.tag_id, (counts.get(ct.tag_id) || 0) + 1);
    return tags.map((tg) => ({ id: tg.id, name: tg.name, memberCount: counts.get(tg.id) || 0 }));
  }, [tags, tagContacts]);

  const handleTabChange = (_event: SyntheticEvent, value: TabKey) => {
    setSearchParams(value === 'circles' ? {} : { tab: value }, { replace: true });
  };

  return (
    <Box sx={{ maxWidth: 720, mx: 'auto', mt: 2, p: 2 }}>
      <PageHeader title={t('circlesTags.title')} sx={{ mb: 1 }} />
      <Typography variant="body2" sx={{ marginBottom: '16px', color: 'text.secondary' }}>
        {t('circlesTags.description')}
      </Typography>

      <Tabs value={tab} onChange={handleTabChange} sx={{ mb: 2 }}>
        <Tab label={t('circlesTags.tabCircles')} value="circles" />
        <Tab label={t('circlesTags.tabTags')} value="tags" />
      </Tabs>
      <Typography variant="body2" sx={{ marginBottom: '16px', color: 'text.secondary' }}>
        {tab === 'circles' ? t('circlesTags.circlesDescription') : t('circlesTags.tagsDescription')}
      </Typography>

      {tab === 'circles' ? (
        <>
          {circlesError && (
            <LoadError
              message={circlesError}
              onRetry={() => void refreshCircles()}
              sx={{ mb: 2 }}
            />
          )}
          {circlesLoading && <LinearProgress sx={{ mb: 2 }} />}
          <CircleTagEntityList
            items={circleItems}
            loading={circlesLoading}
            loadFailed={Boolean(circlesError)}
            newPlaceholder={t('circlesTags.newCirclePlaceholder')}
            addLabel={t('circlesTags.add')}
            emptyLabel={t('circlesTags.noCircles')}
            memberCountLabel={(count) => t('circlesTags.memberCount', { count })}
            deleteConfirmLabel={async (name, id) => {
              const base = t('circlesTags.deleteCircleConfirm', { name });
              // ADR 0041: deleting a circle in the sync scope changes what
              // syncs, so warn before the destructive action. A failed read
              // (CardDAV disabled/unavailable) just falls back to the base
              // confirmation.
              try {
                const scope = await getCardDAVSyncScope();
                if (scope.mode === 'include') {
                  if (scope.default_circle_id === id) {
                    return `${base} ${t('circlesTags.deleteCircleScopeDefault')}`;
                  }
                  if (scope.circle_ids.includes(id)) {
                    return `${base} ${t('circlesTags.deleteCircleScopeInclude')}`;
                  }
                } else if (scope.mode === 'exclude' && scope.circle_ids.includes(id)) {
                  return `${base} ${t('circlesTags.deleteCircleScopeExclude')}`;
                }
              } catch {
                // fall through to the ordinary confirmation
              }
              return base;
            }}
            onCreate={async (name) => {
              // handleCreateCircle doesn't refresh internally (ContactDetailPage's
              // handleCircleAdd orchestrates that itself the same way) — do it here.
              await handleCreateCircle(name);
              await refreshCircles();
              showSuccess(t('circlesTags.circleCreated'));
            }}
            onRename={async (id, name) => {
              await handleUpdateCircle(id, name);
              showSuccess(t('circlesTags.circleRenamed'));
            }}
            onOpen={setOpenCircleId}
            onShare={(item) => setSharingCircleId(item.id)}
            onDelete={async (id) => {
              await handleDeleteCircle(id);
              showSuccess(t('circlesTags.circleDeleted'));
            }}
          />
        </>
      ) : (
        <>
          {tagsError && (
            <LoadError message={tagsError} onRetry={() => void refreshTags()} sx={{ mb: 2 }} />
          )}
          {tagsLoading && <LinearProgress sx={{ mb: 2 }} />}
          <CircleTagEntityList
            items={tagItems}
            loading={tagsLoading}
            loadFailed={Boolean(tagsError)}
            newPlaceholder={t('circlesTags.newTagPlaceholder')}
            addLabel={t('circlesTags.add')}
            emptyLabel={t('circlesTags.noTags')}
            memberCountLabel={(count) => t('circlesTags.memberCount', { count })}
            deleteConfirmLabel={(name) => t('circlesTags.deleteTagConfirm', { name })}
            onCreate={async (name) => {
              await handleCreateTag(name);
              await refreshTags();
              showSuccess(t('circlesTags.tagCreated'));
            }}
            onRename={async (id, name) => {
              await handleUpdateTag(id, name);
              showSuccess(t('circlesTags.tagRenamed'));
            }}
            onDelete={async (id) => {
              await handleDeleteTag(id);
              showSuccess(t('circlesTags.tagDeleted'));
            }}
          />
        </>
      )}
      {sharingCircleId && (
        <StandingShareDialog
          open
          onClose={() => setSharingCircleId(null)}
          entityType="circle"
          entityId={sharingCircleId}
          onShared={(grant) =>
            showSuccess(t('standingShares.form.created', { username: grant.to_username }))
          }
        />
      )}
      <CircleDetailDialog
        key={openCircleId ?? 'closed'}
        circle={openCircle}
        memberCount={circleMembers.filter((m) => m.circle_id === openCircleId).length}
        onClose={() => setOpenCircleId(null)}
        onSave={async (id, name, metadata) => {
          await handleUpdateCircle(id, name, metadata);
          showSuccess(t('circlesTags.circleUpdated'));
        }}
      />
    </Box>
  );
}
