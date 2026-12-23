import { mdiHomePlusOutline, mdiMapMarkerMultipleOutline } from '@mdi/js';
import { Alert, Box, Button, LinearProgress, SvgIcon, Typography } from '@mui/material';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { type Contact, getContactsByUid } from './api/contacts';
import { suggestContactAddresses } from './api/dataSuggestions';
import {
  type AddressHouseholdSuggestion,
  acceptAddressHouseholdSuggestion,
  dismissAddressHouseholdSuggestion,
  type Household,
  type HouseholdMember,
  suggestAddressHouseholds,
} from './api/households';
import AddressHouseholdSuggestions from './components/AddressHouseholdSuggestions';
import GroupViewSwitcher from './components/GroupViewSwitcher';
import HouseholdApplyAddressDialog from './components/HouseholdApplyAddressDialog';
import HouseholdDialog, { type HouseholdFormData } from './components/HouseholdDialog';
import HouseholdList from './components/HouseholdList';
import LoadError from './components/LoadError';
import PageHeader from './components/PageHeader';
import { useSnackbar } from './context/SnackbarContext';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { useHouseholds } from './hooks/useHouseholds';
import { handleFetchError } from './utils/errorHandler';

export default function HouseholdsPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('nav.households'));
  const { showError, showSuccess, showInfo } = useSnackbar();

  const {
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
  } = useHouseholds({ showError });

  const [dialogOpen, setDialogOpen] = useState(false);
  const [editingHousehold, setEditingHousehold] = useState<Household | null>(null);
  const [applyingHousehold, setApplyingHousehold] = useState<Household | null>(null);
  const [suggestPendingId, setSuggestPendingId] = useState<string | null>(null);
  const [contactsVersion, setContactsVersion] = useState(0);

  // T40: shared-address household suggestions, loaded on demand.
  const [addressSuggestions, setAddressSuggestions] = useState<AddressHouseholdSuggestion[]>([]);
  const [suggestionsLoaded, setSuggestionsLoaded] = useState(false);
  const [suggestionsLoading, setSuggestionsLoading] = useState(false);
  const [suggestionsError, setSuggestionsError] = useState('');

  // Resolve member VCardUIDs to contact names for display. Re-resolved on
  // every membership change (the async result replaces the map wholesale).
  const [contactsByUid, setContactsByUid] = useState<Map<string, Contact>>(new Map());
  useEffect(() => {
    const uids = members.map((m) => m.member_vcard_uid);
    getContactsByUid(uids)
      .then(setContactsByUid)
      .catch((err) => {
        handleFetchError(err, 'resolving household members');
        setContactsByUid(new Map());
      });
  }, [members, contactsVersion]);

  const handleOpenCreate = () => {
    setEditingHousehold(null);
    setDialogOpen(true);
  };

  const handleOpenEdit = (household: Household) => {
    setEditingHousehold(household);
    setDialogOpen(true);
  };

  const handleOpenApplyAddress = (household: Household) => {
    setApplyingHousehold(household);
  };

  // Contact writes on members make any cached contact-derived data stale;
  // re-resolve the page's contact map and refresh households.
  const handleAddressApplied = () => {
    setContactsVersion((v) => v + 1);
    void refresh();
  };

  const handleSave = async (data: HouseholdFormData) => {
    if (editingHousehold) {
      await handleUpdate(editingHousehold.id, data);
      showSuccess(t('household.updated'));
    } else {
      await handleCreate(data);
      showSuccess(t('household.created'));
      // 167 creation-time trigger: a new household implies a shared address
      // for its members — surface the Data-page scan as a nudge. Best-effort.
      try {
        const result = await suggestContactAddresses();
        if ((result.suggestions?.length ?? 0) > 0) {
          showInfo(t('household.addressSuggestionsAvailable'));
        }
      } catch {
        // Best-effort nudge only.
      }
    }
  };

  const handleConfirmDelete = async (id: string) => {
    if (!window.confirm(t('household.deleteMessage'))) return;
    try {
      await handleDelete(id);
      showSuccess(t('household.deleted'));
    } catch {
      // Error already surfaced by the hook.
    }
  };

  const handleSuggest = async (household: Household) => {
    setSuggestPendingId(household.id);
    try {
      const count = await handleSuggestRelationships(household.id);
      if (count > 0) {
        showSuccess(t('household.suggestionsGenerated', { count }));
      } else {
        showInfo(t('household.noNewSuggestions'));
      }
    } catch {
      // Error already surfaced by the hook.
    } finally {
      setSuggestPendingId(null);
    }
  };

  // Update a member's role in-place via PATCH (T1 review: B3+B4).
  const handleRoleChange = async (householdId: string, member: HouseholdMember, role: string) => {
    try {
      await handleUpdateMember(householdId, member.member_vcard_uid, role);
    } catch {
      await refresh();
    }
  };

  const handleScanAddressSuggestions = async () => {
    setSuggestionsLoading(true);
    setSuggestionsError('');
    try {
      const result = await suggestAddressHouseholds();
      // T64: the backend can send `null` for an empty result (a nil Go slice
      // marshals that way) even though the TS type says non-nullable —
      // normalize before it enters state so a `null` never reaches a
      // consumer expecting an array.
      setAddressSuggestions(result.suggestions ?? []);
      setSuggestionsLoaded(true);
    } catch (err) {
      handleFetchError(err, 'scanning for shared-address suggestions');
      setSuggestionsError(t('household.scanFailed'));
    } finally {
      setSuggestionsLoading(false);
    }
  };

  const handleAcceptSuggestion = async (suggestion: AddressHouseholdSuggestion) => {
    try {
      await acceptAddressHouseholdSuggestion(suggestion.member_vcard_uids);
      setAddressSuggestions((prev) =>
        prev.filter(
          (s) =>
            !(
              s.address_hash === suggestion.address_hash && s.member_hash === suggestion.member_hash
            ),
        ),
      );
      await refresh();
      showSuccess(t('household.suggestionAccepted'));
    } catch (err) {
      handleFetchError(err, 'accepting household suggestion');
      await handleScanAddressSuggestions();
    }
  };

  const handleDismissSuggestion = async (suggestion: AddressHouseholdSuggestion) => {
    try {
      await dismissAddressHouseholdSuggestion(suggestion.member_vcard_uids);
      setAddressSuggestions((prev) =>
        prev.filter(
          (s) =>
            !(
              s.address_hash === suggestion.address_hash && s.member_hash === suggestion.member_hash
            ),
        ),
      );
      showInfo(t('household.suggestionDismissed'));
    } catch (err) {
      handleFetchError(err, 'dismissing household suggestion');
    }
  };

  return (
    <Box sx={{ maxWidth: 960, mx: 'auto', mt: 2, p: 2 }}>
      <PageHeader
        sx={{ mb: 1 }}
        title={t('household.title')}
        actions={
          <>
            <GroupViewSwitcher current="households" />
            <Button
              variant="outlined"
              startIcon={
                <SvgIcon>
                  <path d={mdiMapMarkerMultipleOutline} />
                </SvgIcon>
              }
              onClick={() => void handleScanAddressSuggestions()}
              disabled={suggestionsLoading}
            >
              {suggestionsLoading ? t('household.scanning') : t('household.suggestAddresses')}
            </Button>
            <Button
              variant="contained"
              startIcon={
                <SvgIcon>
                  <path d={mdiHomePlusOutline} />
                </SvgIcon>
              }
              onClick={handleOpenCreate}
            >
              {t('household.newHousehold')}
            </Button>
          </>
        }
      />
      <Typography variant="body2" sx={{ marginBottom: '16px', color: 'text.secondary' }}>
        {t('household.description')}
      </Typography>

      {error && <LoadError message={error} onRetry={() => void refresh()} sx={{ mb: 2 }} />}
      {loading && <LinearProgress sx={{ mb: 2 }} />}

      {suggestionsLoaded && !suggestionsLoading && (
        <AddressHouseholdSuggestions
          suggestions={addressSuggestions}
          onAccept={handleAcceptSuggestion}
          onDismiss={handleDismissSuggestion}
          busy={suggestionsLoading}
        />
      )}
      {suggestionsError && (
        <Alert severity="error" sx={{ mt: 2 }}>
          {suggestionsError}
        </Alert>
      )}

      {/* A failed load must not fall through to HouseholdList's "no households" copy. */}
      {(!error || households.length > 0) && (
        <HouseholdList
          households={households}
          members={members}
          contactsByUid={contactsByUid}
          suggestPendingId={suggestPendingId}
          onEdit={handleOpenEdit}
          onDelete={(p0) => void handleConfirmDelete(p0)}
          onSuggest={(p0) => void handleSuggest(p0)}
          onApplyAddress={handleOpenApplyAddress}
          onAddMember={(householdId, uid, role) => {
            handleAddMember(householdId, uid, role).catch(() => {});
          }}
          onRemoveMember={(householdId, uid) => {
            handleRemoveMember(householdId, uid).catch(() => {});
          }}
          onRoleChange={(p0, p1, p2) => void handleRoleChange(p0, p1, p2)}
        />
      )}

      <HouseholdDialog
        open={dialogOpen}
        onClose={() => setDialogOpen(false)}
        onSave={handleSave}
        onApplyAddress={handleOpenApplyAddress}
        household={editingHousehold}
      />

      <HouseholdApplyAddressDialog
        open={!!applyingHousehold}
        household={applyingHousehold}
        contactsByUid={contactsByUid}
        onClose={() => setApplyingHousehold(null)}
        onApplied={handleAddressApplied}
      />
    </Box>
  );
}
