import {
  Box,
  FormControl,
  InputLabel,
  ListItemText,
  ListSubheader,
  MenuItem,
  Select,
  Typography,
} from '@mui/material';
import type { SelectChangeEvent } from '@mui/material/Select';
import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import { useThemePreference } from '../AppThemeProvider';
import {
  getThemeDefinition,
  THEME_GROUP_ORDER,
  THEMES,
  type ThemeDefinition,
  themeSwatches,
} from '../themes';

/** Four-swatch preview: background, surface, primary, text -- in the theme's own colours. */
function Swatches({ id, mode }: { id: string; mode: 'light' | 'dark' }) {
  return (
    <Box
      aria-hidden
      data-testid={`theme-swatches-${id}`}
      sx={{ display: 'flex', mr: 1.5, flexShrink: 0 }}
    >
      {themeSwatches(id, mode).map((color, i) => (
        <Box
          // biome-ignore lint/suspicious/noArrayIndexKey: four fixed positions
          key={i}
          sx={{
            width: 16,
            height: 16,
            bgcolor: color,
            border: 1,
            borderColor: 'divider',
            borderRadius: '50%',
            ml: i === 0 ? 0 : -0.5,
          }}
        />
      ))}
    </Box>
  );
}

/**
 * The color-theme picker (assets/themes/*.json). Orthogonal to the light/dark/
 * system mode select next to it: the mode picks the palette within the theme.
 */
export default function ThemeSelect() {
  const { t } = useTranslation();
  const { themeId, setThemeId, mode } = useThemePreference();
  const labelId = useId();
  const current = getThemeDefinition(themeId);
  const themeName = (def: ThemeDefinition) =>
    t(`settings.theme.palette.names.${def.id}`, { defaultValue: def.label });
  const themeDescription = (def: ThemeDefinition) =>
    t(`settings.theme.palette.descriptions.${def.id}`, { defaultValue: def.description });

  const items = THEME_GROUP_ORDER.flatMap((group) => {
    const members = THEMES.filter((def) => def.group === group);
    if (members.length === 0) return [];
    return [
      <ListSubheader key={`group-${group}`}>
        {t(`settings.theme.palette.groups.${group}`)}
      </ListSubheader>,
      ...members.map((def) => (
        <MenuItem key={def.id} value={def.id}>
          <Swatches id={def.id} mode={mode} />
          <ListItemText primary={themeName(def)} secondary={themeDescription(def)} />
        </MenuItem>
      )),
    ];
  });

  return (
    <Box sx={{ mt: 2 }}>
      <FormControl fullWidth size="small">
        <InputLabel id={labelId}>{t('settings.theme.palette.label')}</InputLabel>
        <Select
          labelId={labelId}
          value={current.id}
          label={t('settings.theme.palette.label')}
          onChange={(event: SelectChangeEvent) => setThemeId(event.target.value)}
          renderValue={() => (
            <Box sx={{ display: 'flex', alignItems: 'center' }}>
              <Swatches id={current.id} mode={mode} />
              {themeName(current)}
            </Box>
          )}
        >
          {items}
        </Select>
      </FormControl>
      <Typography variant="caption" sx={{ color: 'text.secondary', mt: 1, display: 'block' }}>
        {t('settings.theme.palette.description')}
      </Typography>
      {current.tier === 'low-contrast' ? (
        <Typography
          variant="caption"
          role="note"
          sx={{ color: 'text.secondary', mt: 0.5, display: 'block' }}
        >
          {t('settings.theme.palette.lowContrastNote')}
        </Typography>
      ) : null}
    </Box>
  );
}
