import {
  Box,
  Button,
  DialogActions,
  DialogContent,
  DialogTitle,
  MenuItem,
  TextField,
  Typography,
} from '@mui/material';
import { useEffect, useId, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  type CardAddress,
  type ContactAddress,
  cardAddressesToValues,
  valuesToCardAddresses,
} from '../api/contacts';
import {
  formatHouseholdAddress,
  HOUSEHOLD_TYPES,
  type Household,
  type HouseholdType,
} from '../api/households';
import { useDirtyDialog } from '../hooks/useDirtyDialog';
import AddressFields from './AddressFields';
import AppDialog from './AppDialog';

export interface HouseholdFormData {
  name: string;
  type: HouseholdType;
  // Omitted = leave unchanged (server keeps it), null = clear, object = set.
  address?: CardAddress | null;
}

interface HouseholdDialogProps {
  open: boolean;
  onClose: () => void;
  onSave: (data: HouseholdFormData) => Promise<void>;
  onApplyAddress?: (household: Household) => void;
  household?: Household | null;
}

export default function HouseholdDialog({
  open,
  onClose,
  onSave,
  onApplyAddress,
  household,
}: HouseholdDialogProps) {
  const { t } = useTranslation();
  const isEditing = !!household;

  const [name, setName] = useState('');
  const [type, setType] = useState<HouseholdType>('family_unit');
  const [addressRows, setAddressRows] = useState<ContactAddress[]>([]);
  const [addressDirty, setAddressDirty] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const { isDirty, markDirty, requestClose, guardElement } = useDirtyDialog(open, onClose);
  const saveFirstId = useId();
  const canOfferApply = !!(
    household &&
    onApplyAddress &&
    formatHouseholdAddress(household.address)
  );

  useEffect(() => {
    if (open) {
      setName(household?.name || '');
      setType(household?.type || 'family_unit');
      setAddressRows(household?.address ? cardAddressesToValues([household.address]) : []);
      setAddressDirty(false);
      setError('');
    }
  }, [open, household]);

  const handleSave = async () => {
    if (!name.trim()) {
      setError(t('household.nameRequired'));
      return;
    }
    setSaving(true);
    try {
      const data: HouseholdFormData = { name: name.trim(), type };
      if (addressDirty) {
        // A household has one shared address; extra rows are not offered.
        const [card] = valuesToCardAddresses(addressRows.slice(0, 1));
        // Cleared (all fields emptied) means an explicit null on update, and
        // no address on create.
        if (card) data.address = card;
        else if (isEditing) data.address = null;
      }
      await onSave(data);
      onClose();
    } catch {
      setError(t('household.saveFailed'));
    } finally {
      setSaving(false);
    }
  };

  return (
    <AppDialog open={open} onClose={requestClose} maxWidth="sm" fullWidth>
      <DialogTitle>
        {isEditing ? t('household.editHousehold') : t('household.createHousehold')}
      </DialogTitle>
      <DialogContent>
        <Box sx={{ pt: 1, display: 'flex', flexDirection: 'column', gap: 2 }}>
          <TextField
            label={t('household.name')}
            value={name}
            onChange={(e) => {
              markDirty();
              setName(e.target.value);
              setError('');
            }}
            fullWidth
            required
            autoFocus
          />
          <TextField
            select
            label={t('household.type')}
            value={type}
            onChange={(e) => {
              markDirty();
              setType(e.target.value as HouseholdType);
              setError('');
            }}
            fullWidth
            required
          >
            {HOUSEHOLD_TYPES.map((token) => (
              <MenuItem key={token} value={token}>
                {t(`household.types.${token}`, token)}
              </MenuItem>
            ))}
          </TextField>
          <AddressFields
            label={t('household.address')}
            value={addressRows}
            onChange={(next) => {
              markDirty();
              setAddressDirty(true);
              setAddressRows(next.slice(0, 1));
              setError('');
            }}
          />
          {error && (
            <Typography color="error" variant="body2">
              {error}
            </Typography>
          )}
        </Box>
      </DialogContent>
      {/* The server applies the stored address, so unsaved edits must be saved first. */}
      {canOfferApply && isDirty && (
        <Typography id={saveFirstId} variant="caption" sx={{ px: 3, color: 'text.secondary' }}>
          {t('household.applyAddress.saveFirst')}
        </Typography>
      )}
      <DialogActions>
        {canOfferApply && (
          <Button
            onClick={(event) => {
              event.currentTarget.focus();
              onApplyAddress(household);
            }}
            disabled={saving || isDirty}
            aria-describedby={isDirty ? saveFirstId : undefined}
            sx={{ mr: 'auto', minHeight: 44 }}
          >
            {t('household.applyAddress.button')}
          </Button>
        )}
        <Button onClick={requestClose} disabled={saving}>
          {t('household.cancel')}
        </Button>
        <Button onClick={() => void handleSave()} variant="contained" disabled={saving}>
          {t('household.save')}
        </Button>
      </DialogActions>
      {guardElement}
    </AppDialog>
  );
}
