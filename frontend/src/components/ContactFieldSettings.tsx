import ViewListIcon from '@mui/icons-material/ViewList';
import {
  Alert,
  Box,
  Card,
  CardContent,
  Divider,
  FormControlLabel,
  Stack,
  Switch,
  Typography,
} from '@mui/material';
import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  getEnabledContactFields,
  getHideEmptyFields,
  updateEnabledContactFields,
  updateHideEmptyFields,
} from '../api/users';
import {
  CONTACT_FIELD_GROUPS,
  CONTACT_FIELDS,
  type ContactFieldKey,
  DEFAULT_ENABLED_CONTACT_FIELDS,
} from '../contactFields';
import { getErrorMessageOr } from '../utils/errorHandler';
import LoadError from './LoadError';

export default function ContactFieldSettings() {
  const { t } = useTranslation();
  const [enabled, setEnabled] = useState<Set<ContactFieldKey>>(
    new Set(DEFAULT_ENABLED_CONTACT_FIELDS),
  );
  const [hideEmpty, setHideEmpty] = useState(false);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [loadError, setLoadError] = useState('');

  const load = useCallback(async () => {
    try {
      setLoading(true);
      setLoadError('');
      const [stored, storedHideEmpty] = await Promise.all([
        getEnabledContactFields(),
        getHideEmptyFields(),
      ]);
      setHideEmpty(storedHideEmpty);
      const keys = stored == null ? DEFAULT_ENABLED_CONTACT_FIELDS : (stored as ContactFieldKey[]);
      setEnabled(new Set(keys));
    } catch (err) {
      setLoadError(getErrorMessageOr(err, t('settings.contactFields.loadError')));
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    void load();
  }, [load]);

  const handleToggle = async (key: ContactFieldKey) => {
    const previous = enabled;
    const next = new Set(enabled);
    if (next.has(key)) {
      next.delete(key);
    } else {
      next.add(key);
    }
    setEnabled(next);
    try {
      setSaving(true);
      setError('');
      await updateEnabledContactFields(Array.from(next));
    } catch (err) {
      setEnabled(previous);
      setError(getErrorMessageOr(err, t('settings.contactFields.saveError')));
    } finally {
      setSaving(false);
    }
  };

  // Issue #1997: the account-wide hide-empty default (a contact can override it).
  const handleHideEmptyToggle = async () => {
    const previous = hideEmpty;
    const next = !hideEmpty;
    setHideEmpty(next);
    try {
      setSaving(true);
      setError('');
      await updateHideEmptyFields(next);
    } catch (err) {
      setHideEmpty(previous);
      setError(getErrorMessageOr(err, t('settings.contactFields.saveError')));
    } finally {
      setSaving(false);
    }
  };

  return (
    <Card sx={{ mb: 2 }}>
      <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
        <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
          <ViewListIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
          <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
            {t('settings.contactFields.title')}
          </Typography>
        </Box>
        <Divider sx={{ mb: 1.5 }} />

        <Stack spacing={1.5}>
          <Typography
            variant="body2"
            sx={{
              color: 'text.secondary',
            }}
          >
            {t('settings.contactFields.description')}
          </Typography>

          {error && (
            <Alert severity="error" sx={{ py: 0 }}>
              {error}
            </Alert>
          )}

          {loading ? (
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
              }}
            >
              {t('settings.contactFields.loading')}
            </Typography>
          ) : loadError ? (
            <LoadError message={loadError} onRetry={() => void load()} />
          ) : (
            <>
              <Box>
                <FormControlLabel
                  control={
                    <Switch
                      size="small"
                      checked={hideEmpty}
                      disabled={saving}
                      onChange={() => void handleHideEmptyToggle()}
                    />
                  }
                  label={t('settings.contactFields.hideEmpty.label')}
                />
                <Typography
                  variant="caption"
                  component="p"
                  sx={{ display: 'block', ml: 4, color: 'text.secondary' }}
                >
                  {t('settings.contactFields.hideEmpty.description')}
                </Typography>
              </Box>

              {CONTACT_FIELD_GROUPS.map((group) => {
                const fields = CONTACT_FIELDS.filter((f) => f.group === group);
                if (fields.length === 0) return null;
                return (
                  <Box key={group}>
                    <Typography
                      variant="overline"
                      sx={{
                        color: 'text.secondary',
                      }}
                    >
                      {t(`settings.contactFields.groups.${group}`)}
                    </Typography>
                    <Stack>
                      {fields.map((f) => (
                        <Box key={f.key}>
                          <FormControlLabel
                            control={
                              <Switch
                                size="small"
                                checked={enabled.has(f.key)}
                                disabled={saving}
                                onChange={() => void handleToggle(f.key)}
                              />
                            }
                            label={t(f.labelKey)}
                          />
                          {f.descriptionKey && (
                            <Typography
                              variant="caption"
                              component="p"
                              sx={{ display: 'block', ml: 4, color: 'text.secondary' }}
                            >
                              {t(f.descriptionKey)}
                            </Typography>
                          )}
                        </Box>
                      ))}
                    </Stack>
                  </Box>
                );
              })}
            </>
          )}
        </Stack>
      </CardContent>
    </Card>
  );
}
