import {
  Button,
  Dialog,
  DialogActions,
  DialogContent,
  DialogContentText,
  DialogTitle,
} from '@mui/material';
import { useTranslation } from 'react-i18next';
import type { FieldDefinition } from '../api/fieldDefinitions';

interface RetireFieldDialogProps {
  // The definition being retired; null keeps the dialog closed.
  target: FieldDefinition | null;
  busy: boolean;
  onCancel: () => void;
  onConfirm: () => void;
}

// ADR 0046 decision 3: the default "delete this field" action RETIRES the
// definition. The copy must say plainly that values are kept and that the
// field can be restored; permanent deletion is a separate, later step.
export default function RetireFieldDialog({
  target,
  busy,
  onCancel,
  onConfirm,
}: RetireFieldDialogProps) {
  const { t } = useTranslation();
  return (
    <Dialog open={!!target} onClose={onCancel} aria-labelledby="retire-field-title">
      <DialogTitle id="retire-field-title">
        {t('settings.customFields.retireDialog.title')}
      </DialogTitle>
      <DialogContent>
        <DialogContentText>
          {t('settings.customFields.retireDialog.message', { fieldName: target?.label || '' })}
        </DialogContentText>
      </DialogContent>
      <DialogActions>
        <Button onClick={onCancel} disabled={busy} sx={{ minHeight: 44 }}>
          {t('settings.customFields.retireDialog.cancel')}
        </Button>
        <Button
          onClick={onConfirm}
          color="warning"
          disabled={busy}
          autoFocus
          sx={{ minHeight: 44 }}
        >
          {t('settings.customFields.retireDialog.confirm')}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
