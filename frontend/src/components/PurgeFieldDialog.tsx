import {
  Alert,
  Button,
  Dialog,
  DialogActions,
  DialogContent,
  DialogContentText,
  DialogTitle,
  TextField,
} from '@mui/material';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { FieldDefinition } from '../api/fieldDefinitions';

interface PurgeFieldDialogProps {
  // The retired definition being purged; null keeps the dialog closed.
  target: FieldDefinition | null;
  busy: boolean;
  onCancel: () => void;
  onConfirm: () => void;
}

// ADR 0046 decision 3: purge permanently deletes a retired definition and its
// values. It carries the irreversible warning and cannot be confirmed until the
// field's machine key is typed exactly (the server enforces the same key).
export default function PurgeFieldDialog({
  target,
  busy,
  onCancel,
  onConfirm,
}: PurgeFieldDialogProps) {
  const { t } = useTranslation();
  const [typed, setTyped] = useState('');

  // A reopened dialog never remembers a previous, abandoned confirmation.
  useEffect(() => {
    setTyped('');
  }, [target]);

  const key = target?.key ?? '';
  const matches = key !== '' && typed === key;

  return (
    <Dialog open={!!target} onClose={onCancel} aria-labelledby="purge-field-title">
      <DialogTitle id="purge-field-title">
        {t('settings.customFields.purgeDialog.title')}
      </DialogTitle>
      <DialogContent>
        <Alert severity="error" sx={{ mb: 2 }}>
          {t('settings.customFields.purgeDialog.warning', { fieldName: target?.label || '' })}
        </Alert>
        <DialogContentText sx={{ mb: 2 }}>
          {t('settings.customFields.purgeDialog.backupHint')}
        </DialogContentText>
        <TextField
          fullWidth
          size="small"
          value={typed}
          onChange={(e) => setTyped(e.target.value)}
          label={t('settings.customFields.purgeDialog.confirmLabel', { key })}
          disabled={busy}
          slotProps={{
            htmlInput: { autoComplete: 'off', autoCapitalize: 'off', spellCheck: false },
          }}
        />
      </DialogContent>
      <DialogActions>
        <Button onClick={onCancel} disabled={busy} sx={{ minHeight: 44 }}>
          {t('settings.customFields.purgeDialog.cancel')}
        </Button>
        <Button
          onClick={onConfirm}
          color="error"
          variant="contained"
          disabled={busy || !matches}
          sx={{ minHeight: 44 }}
        >
          {t('settings.customFields.purgeDialog.confirm')}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
