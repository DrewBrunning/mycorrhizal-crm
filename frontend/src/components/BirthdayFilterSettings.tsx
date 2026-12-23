import CakeIcon from '@mui/icons-material/Cake';
import {
  Alert,
  Autocomplete,
  Button,
  Card,
  CardContent,
  CircularProgress,
  Divider,
  FormControl,
  InputLabel,
  MenuItem,
  Select,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  type BirthdayFilter,
  type BirthdayFilterMode,
  getBirthdayFilter,
  putBirthdayFilter,
} from '../api/birthdayFilter';
import { type Circle, listCircles } from '../api/circles';
import { useSnackbar } from '../context/SnackbarContext';
import { getErrorMessageOr } from '../utils/errorHandler';

async function loadAllCircles(): Promise<Circle[]> {
  const circles: Circle[] = [];
  let cursor = '';
  do {
    const page = await listCircles({
      cursor: cursor || undefined,
      limit: 100,
      include_members: false,
    });
    circles.push(...page.circles);
    cursor = page.next_cursor;
  } while (cursor);
  return circles;
}

function sameIDs(a: string[], b: string[]): boolean {
  if (a.length !== b.length) return false;
  const sorted = [...a].sort();
  return [...b].sort().every((id, index) => id === sorted[index]);
}

// Issue #3441: choose whose birthdays are listed (dashboard, birthdays list,
// the daily email and the birthday.occurred webhook). The default, "all", is the
// behaviour before the filter existed. A contact that is filtered out keeps its
// birthday on its card.
export default function BirthdayFilterSettings() {
  const { t } = useTranslation();
  const { showSuccess } = useSnackbar();
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [saved, setSaved] = useState<BirthdayFilter | null>(null);
  const [circles, setCircles] = useState<Circle[]>([]);
  const [mode, setMode] = useState<BirthdayFilterMode>('all');
  const [selectedIDs, setSelectedIDs] = useState<string[]>([]);

  useEffect(() => {
    let cancelled = false;
    void (async () => {
      try {
        const [loaded, allCircles] = await Promise.all([getBirthdayFilter(), loadAllCircles()]);
        if (cancelled) return;
        setSaved(loaded);
        setCircles(allCircles);
        setMode(loaded.mode);
        setSelectedIDs(loaded.circle_ids);
      } catch (err) {
        if (!cancelled) setError(getErrorMessageOr(err, t('birthdayFilter.loadError')));
      } finally {
        if (!cancelled) setLoading(false);
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [t]);

  const circle_ids = mode === 'all' ? [] : selectedIDs;
  const dirty = saved !== null && (mode !== saved.mode || !sameIDs(circle_ids, saved.circle_ids));
  const invalid = mode !== 'all' && selectedIDs.length === 0;

  const handleModeChange = (next: BirthdayFilterMode) => {
    setMode(next);
    if (next === 'all') setSelectedIDs([]);
  };

  const handleSave = async () => {
    if (!saved || invalid) return;
    setSaving(true);
    setError('');
    try {
      const result = await putBirthdayFilter({ mode, circle_ids });
      setSaved(result);
      setMode(result.mode);
      setSelectedIDs(result.circle_ids);
      showSuccess(t('birthdayFilter.saveSuccess'));
    } catch (err) {
      setError(getErrorMessageOr(err, t('birthdayFilter.saveError')));
    } finally {
      setSaving(false);
    }
  };

  return (
    <Card sx={{ mb: 2 }}>
      <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
        <Stack direction="row" spacing={1} sx={{ mb: 1, alignItems: 'center' }}>
          <CakeIcon sx={{ color: 'text.secondary', fontSize: 20 }} />
          <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
            {t('birthdayFilter.title')}
          </Typography>
        </Stack>
        <Divider sx={{ mb: 1.5 }} />
        <Typography variant="body2" color="text.secondary" sx={{ mb: 1.5 }}>
          {t('birthdayFilter.description')}
        </Typography>

        {loading && <CircularProgress size={24} aria-label={t('birthdayFilter.loading')} />}
        {!loading && (
          <Stack spacing={1.5}>
            {error && <Alert severity="error">{error}</Alert>}
            {saved && (
              <>
                <FormControl fullWidth size="small">
                  <InputLabel id="birthday-filter-mode-label">
                    {t('birthdayFilter.modeLabel')}
                  </InputLabel>
                  <Select
                    labelId="birthday-filter-mode-label"
                    label={t('birthdayFilter.modeLabel')}
                    value={mode}
                    onChange={(event) => handleModeChange(event.target.value as BirthdayFilterMode)}
                  >
                    <MenuItem value="all">{t('birthdayFilter.modeAll')}</MenuItem>
                    <MenuItem value="include">{t('birthdayFilter.modeInclude')}</MenuItem>
                    <MenuItem value="exclude">{t('birthdayFilter.modeExclude')}</MenuItem>
                  </Select>
                </FormControl>

                {mode !== 'all' && (
                  <Autocomplete
                    multiple
                    size="small"
                    options={circles}
                    getOptionLabel={(circle) => circle.name}
                    isOptionEqualToValue={(a, b) => a.id === b.id}
                    value={circles.filter((circle) => selectedIDs.includes(circle.id))}
                    onChange={(_, value) => setSelectedIDs(value.map((circle) => circle.id))}
                    renderInput={(params) => (
                      <TextField
                        {...params}
                        label={t(
                          mode === 'include'
                            ? 'birthdayFilter.includedCircles'
                            : 'birthdayFilter.excludedCircles',
                        )}
                      />
                    )}
                  />
                )}

                <Typography variant="caption" color="text.secondary">
                  {t('birthdayFilter.help')}
                </Typography>

                <Button
                  variant="contained"
                  size="small"
                  sx={{ alignSelf: 'flex-start' }}
                  disabled={!dirty || saving || invalid}
                  onClick={() => void handleSave()}
                >
                  {saving ? t('birthdayFilter.saving') : t('birthdayFilter.save')}
                </Button>
              </>
            )}
          </Stack>
        )}
      </CardContent>
    </Card>
  );
}
