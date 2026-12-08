import DeleteForeverIcon from '@mui/icons-material/DeleteForever';
import RestoreFromTrashIcon from '@mui/icons-material/RestoreFromTrash';
import { Box, Button, Chip, List, ListItem, ListItemText, Typography } from '@mui/material';
import { useTranslation } from 'react-i18next';
import type { FieldDefinition } from '../api/fieldDefinitions';
import { ENTITY_KIND_KEYS } from '../utils/entityLabels';

interface RetiredCustomFieldsProps {
  definitions: FieldDefinition[];
  onRestore: (def: FieldDefinition) => void;
  onPurge: (def: FieldDefinition) => void;
}

// The separate "Retired fields" section of Settings -> Custom fields (ADR 0046
// decision 6). A retired definition cannot be edited or reordered, so its row
// offers only Restore and Delete permanently. Renders nothing when empty.
export default function RetiredCustomFields({
  definitions,
  onRestore,
  onPurge,
}: RetiredCustomFieldsProps) {
  const { t } = useTranslation();
  if (definitions.length === 0) return null;

  return (
    <Box component="section" role="region" aria-labelledby="retired-custom-fields-heading">
      <Typography
        id="retired-custom-fields-heading"
        variant="subtitle2"
        component="h3"
        sx={{ fontWeight: 500 }}
      >
        {t('settings.customFields.retired.title')}
      </Typography>
      <Typography variant="body2" sx={{ color: 'text.secondary' }}>
        {t('settings.customFields.retired.description')}
      </Typography>
      <List dense sx={{ py: 0 }}>
        {definitions.map((def) => (
          <ListItem
            key={def.id}
            sx={{
              px: 0,
              display: 'flex',
              flexDirection: { xs: 'column', sm: 'row' },
              alignItems: { xs: 'stretch', sm: 'center' },
              gap: 0.5,
            }}
          >
            <ListItemText
              sx={{ flex: 1, minWidth: 0, m: 0 }}
              primary={def.label}
              // Chips render <div>s, which a <p> secondary line cannot contain.
              slotProps={{ secondary: { component: 'div' } }}
              secondary={
                <Box sx={{ display: 'flex', gap: 0.5, flexWrap: 'wrap', mt: 0.5 }}>
                  <Chip label={def.key} size="small" variant="outlined" />
                  {def.target && def.target !== 'contact' && (
                    <Chip
                      label={t(ENTITY_KIND_KEYS[def.target])}
                      size="small"
                      color="primary"
                      variant="outlined"
                    />
                  )}
                  <Chip
                    label={t(`customFields.types.${def.type}`)}
                    size="small"
                    variant="outlined"
                  />
                </Box>
              }
            />
            <Box
              sx={{ display: 'flex', flexWrap: 'wrap', justifyContent: 'flex-end', flexShrink: 0 }}
            >
              <Button
                size="small"
                startIcon={<RestoreFromTrashIcon fontSize="small" />}
                onClick={() => onRestore(def)}
                aria-label={t('settings.customFields.retired.restoreAria', { name: def.label })}
                sx={{ minHeight: 44 }}
              >
                {t('settings.customFields.retired.restore')}
              </Button>
              <Button
                size="small"
                color="error"
                startIcon={<DeleteForeverIcon fontSize="small" />}
                onClick={() => onPurge(def)}
                aria-label={t('settings.customFields.retired.purgeAria', { name: def.label })}
                sx={{ minHeight: 44 }}
              >
                {t('settings.customFields.retired.purge')}
              </Button>
            </Box>
          </ListItem>
        ))}
      </List>
    </Box>
  );
}
