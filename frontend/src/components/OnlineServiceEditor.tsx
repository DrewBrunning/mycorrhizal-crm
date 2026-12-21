import AddIcon from '@mui/icons-material/Add';
import DeleteIcon from '@mui/icons-material/Delete';
import {
  Autocomplete,
  Box,
  Button,
  IconButton,
  Paper,
  Stack,
  SvgIcon,
  TextField,
  Typography,
} from '@mui/material';
import { useTranslation } from 'react-i18next';
import {
  type CardOnlineService,
  type OnlineServiceRow,
  onlineServicesToRows,
  rowsToOnlineServices,
} from '../api/contacts';
import type { LinkFieldType } from '../api/linkFieldTypes';
import { CONTEXT_OPTIONS } from '../contactFields';
import { useRowKeys } from '../hooks/useRowKeys';
import { resolveLinkFieldTypeIcon } from '../linkFieldTypeIcons';
import {
  looksLikeAbsoluteUri,
  matchLinkFieldType,
  resolveOnlineServiceLink,
} from '../utils/linkResolution';

interface OnlineServiceEditorProps {
  label: string;
  value: CardOnlineService[];
  onChange: (next: CardOnlineService[]) => void;
  /** When true, the service-name field is editable (social/other services). */
  showService?: boolean;
  /** When true, the URI field is the only value input (IMPP-style). */
  uriOnly?: boolean;
  /** The user's LinkFieldType registry (T44) — offered as freeSolo Autocomplete
   * suggestions for the service field so a registry entry is discoverable from
   * the editor itself. Optional: without it the field degrades to a plain
   * free-text input, exactly as it behaved before this ticket. */
  linkFieldTypes?: LinkFieldType[];
}

const EMPTY_ROW: OnlineServiceRow = {
  service: '',
  uri: '',
  user: '',
  label: '',
  contexts: [],
};
export default function OnlineServiceEditor({
  label,
  value,
  onChange,
  showService = true,
  uriOnly = false,
  linkFieldTypes,
}: OnlineServiceEditorProps) {
  const { t } = useTranslation();
  const rowKeys = useRowKeys(value.length);
  const rows = onlineServicesToRows(value);

  const updateRow = (index: number, patch: Partial<OnlineServiceRow>) => {
    const next = rows.map((r, i) => (i === index ? { ...r, ...patch } : r));
    onChange(rowsToOnlineServices(next));
  };

  const removeRow = (index: number) => {
    rowKeys.onRemove(index);
    onChange(rowsToOnlineServices(rows.filter((_, i) => i !== index)));
  };

  const addRow = () => {
    rowKeys.onAdd();
    onChange([...value, { ...EMPTY_ROW }]);
  };

  return (
    <Box>
      <Typography variant="subtitle2" component="p" gutterBottom>
        {label}
      </Typography>
      <Stack spacing={1}>
        {rows.map((row, index) => {
          const types = linkFieldTypes ?? [];
          const resolvedHref = uriOnly ? null : resolveOnlineServiceLink(row, types);
          const matched = uriOnly ? undefined : matchLinkFieldType(row.service, types);
          const uriIsBareHandle = row.uri.trim() !== '' && !looksLikeAbsoluteUri(row.uri);
          const uriHelperText =
            !uriOnly && uriIsBareHandle
              ? matched?.protocol?.includes('{value}')
                ? t('contacts.onlineServices.uriTreatedAsHandle', { service: matched.name })
                : t('contacts.onlineServices.uriNotLink')
              : undefined;
          const userHelperText =
            !uriOnly && resolvedHref
              ? t('contacts.onlineServices.linksTo', { url: resolvedHref })
              : undefined;
          return (
            <Paper key={rowKeys.keyAt(index)} variant="outlined" sx={{ p: 1.5 }}>
              <Stack spacing={1}>
                {showService && (
                  <Autocomplete
                    freeSolo
                    size="small"
                    options={linkFieldTypes ?? []}
                    value={row.service}
                    onChange={(_, newValue) => {
                      // A selected option arrives as a LinkFieldType object.
                      const service =
                        typeof newValue === 'string' ? newValue : (newValue?.name ?? '');
                      updateRow(index, { service });
                    }}
                    onInputChange={(_, newInput, reason) => {
                      // Persist free text keystroke-by-keystroke (like the old
                      // TextField) so an unregistered/one-off service name
                      // survives even if the row is saved without committing
                      // the dropdown -- same freeSolo pattern MultiValueField
                      // uses for its type field.
                      if (reason === 'input') updateRow(index, { service: newInput });
                    }}
                    getOptionLabel={(opt) => (typeof opt === 'string' ? opt : opt.name)}
                    renderOption={({ key, ...optionProps }, opt) => (
                      <Box
                        component="li"
                        key={key}
                        {...optionProps}
                        sx={{ display: 'flex', alignItems: 'center', gap: 1 }}
                      >
                        <SvgIcon fontSize="small">
                          <path d={resolveLinkFieldTypeIcon(opt.icon)} />
                        </SvgIcon>
                        {opt.name}
                      </Box>
                    )}
                    renderInput={(params) => (
                      <TextField
                        {...params}
                        label={t('contacts.onlineServices.service')}
                        size="small"
                      />
                    )}
                  />
                )}
                <TextField
                  label={
                    uriOnly ? t('contacts.onlineServices.impp') : t('contacts.onlineServices.uri')
                  }
                  size="small"
                  fullWidth
                  type="url"
                  placeholder={
                    uriOnly ? t('contacts.formatExamples.handle') : t('contacts.formatExamples.url')
                  }
                  value={row.uri}
                  onChange={(e) => updateRow(index, { uri: e.target.value })}
                  helperText={uriHelperText}
                />
                {!uriOnly && (
                  <TextField
                    label={t('contacts.onlineServices.user')}
                    size="small"
                    fullWidth
                    placeholder={t('contacts.formatExamples.handle')}
                    value={row.user}
                    onChange={(e) => updateRow(index, { user: e.target.value })}
                    helperText={userHelperText}
                  />
                )}
                <Autocomplete
                  multiple
                  freeSolo
                  size="small"
                  options={CONTEXT_OPTIONS as readonly string[]}
                  value={row.contexts}
                  onChange={(_, newValue) => updateRow(index, { contexts: newValue as string[] })}
                  getOptionLabel={(opt) => t(`contacts.contexts.${opt}`, opt)}
                  renderInput={(params) => (
                    <TextField
                      {...params}
                      label={t('contacts.onlineServices.contexts')}
                      size="small"
                    />
                  )}
                />
                <Stack
                  direction="row"
                  spacing={1}
                  sx={{
                    alignItems: 'center',
                  }}
                >
                  <TextField
                    label={t('contacts.onlineServices.label')}
                    size="small"
                    fullWidth
                    value={row.label}
                    onChange={(e) => updateRow(index, { label: e.target.value })}
                  />
                  <IconButton
                    size="small"
                    color="error"
                    onClick={() => removeRow(index)}
                    aria-label={t('common.deleteEntry', { number: index + 1 })}
                  >
                    <DeleteIcon fontSize="small" />
                  </IconButton>
                </Stack>
              </Stack>
            </Paper>
          );
        })}
        <Box>
          <Button size="small" startIcon={<AddIcon />} onClick={addRow} variant="outlined">
            {t('common.add')}
          </Button>
        </Box>
      </Stack>
    </Box>
  );
}
