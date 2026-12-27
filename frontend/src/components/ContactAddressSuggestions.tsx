import CheckIcon from '@mui/icons-material/Check';
import { Alert, Box, Button, Chip, Divider, Paper, Stack, Typography } from '@mui/material';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  applyContactAddressSuggestion,
  type ContactAddressSuggestion,
  formatSuggestionAddress,
} from '../api/dataSuggestions';
import { handleFetchError } from '../utils/errorHandler';

// Address-suggestion review surface (inverse of T40): proposes addresses a
// contact probably shares — from a confirmed parent/child, spouse, or
// roommate edge, or from household membership. Presentational: the Data page
// runs the single generation scan on an explicit click and passes its result
// down. Still keeps local state for applying and removing an applied row.
interface ContactAddressSuggestionsProps {
  suggestions: ContactAddressSuggestion[];
  loading: boolean;
}

export default function ContactAddressSuggestions({
  suggestions,
  loading,
}: ContactAddressSuggestionsProps) {
  const { t } = useTranslation();
  const [items, setItems] = useState<ContactAddressSuggestion[]>(suggestions);
  const [success, setSuccess] = useState(false);
  const [busyKey, setBusyKey] = useState<string | null>(null);

  useEffect(() => {
    setItems(suggestions);
  }, [suggestions]);

  const handleApply = async (suggestion: ContactAddressSuggestion) => {
    setBusyKey(`${suggestion.contact_vcard_uid}|${suggestion.address_key}`);
    try {
      await applyContactAddressSuggestion({
        contact_vcard_uid: suggestion.contact_vcard_uid,
        source_kind: suggestion.source_kind,
        source_id: suggestion.source_id,
        address_key: suggestion.address_key,
      });
      setItems((prev) =>
        prev.filter(
          (s) =>
            !(
              s.contact_vcard_uid === suggestion.contact_vcard_uid &&
              s.address_key === suggestion.address_key
            ),
        ),
      );
      setSuccess(true);
    } catch (err) {
      handleFetchError(err, 'applying address suggestion');
    } finally {
      setBusyKey(null);
    }
  };

  const reasonLabel = (s: ContactAddressSuggestion): string => {
    if (s.source_kind === 'household') {
      return t('settings.data.propose.addressReasonHousehold', { name: s.source_name });
    }
    return t('settings.data.propose.addressReasonRelationship', {
      name: s.source_name,
      relation: t(`relationships.types.${s.relation_type ?? 'related_to'}`),
    });
  };

  return (
    <Box sx={{ mt: 2 }}>
      <Divider sx={{ mb: 1.5 }} />
      <Typography
        variant="subtitle2"
        component="h3"
        sx={{
          color: 'text.secondary',
          mb: 1,
        }}
      >
        {t('settings.data.propose.addressSuggestionsTitle')}
      </Typography>
      {success && !loading && (
        <Alert severity="success" sx={{ mb: 1 }} onClose={() => setSuccess(false)}>
          {t('settings.data.propose.addressApplied')}
        </Alert>
      )}
      {loading && (
        <Alert severity="info" role="status" sx={{ mb: 1 }}>
          {t('settings.data.propose.loadingSuggestions')}
        </Alert>
      )}
      {items.length === 0 && !loading && (
        <Alert severity="info" role="status">
          {t('settings.data.propose.noAddressSuggestions')}
        </Alert>
      )}
      <Stack spacing={1}>
        {items.map((suggestion) => {
          const key = `${suggestion.contact_vcard_uid}|${suggestion.address_key}`;
          const busy = busyKey === key;
          return (
            <Paper key={key} variant="outlined" sx={{ p: 1.5 }}>
              <Box
                sx={{
                  display: 'flex',
                  justifyContent: 'space-between',
                  alignItems: 'center',
                  gap: 1,
                }}
              >
                <Box sx={{ minWidth: 0 }}>
                  <Typography variant="body2" noWrap>
                    {suggestion.contact_name}
                  </Typography>
                  <Typography
                    variant="body2"
                    noWrap
                    sx={{
                      color: 'text.secondary',
                    }}
                  >
                    {formatSuggestionAddress(suggestion.address)}
                  </Typography>
                  <Chip
                    label={reasonLabel(suggestion)}
                    size="small"
                    sx={{ height: 18, mt: 0.5, maxWidth: '100%' }}
                  />
                </Box>
                <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
                  <Button
                    variant="contained"
                    size="small"
                    startIcon={<CheckIcon />}
                    disabled={busy}
                    onClick={() => void handleApply(suggestion)}
                  >
                    {t('settings.data.propose.applyAddress')}
                  </Button>
                </Box>
              </Box>
            </Paper>
          );
        })}
      </Stack>
    </Box>
  );
}
