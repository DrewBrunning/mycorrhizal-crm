import ClearIcon from '@mui/icons-material/Clear';
import SearchIcon from '@mui/icons-material/Search';
import {
  Autocomplete,
  Box,
  IconButton,
  InputAdornment,
  TextField,
  Typography,
} from '@mui/material';
import type { Theme } from '@mui/material/styles';
import type { TFunction } from 'i18next';
import { type Ref, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router';
import { type SearchResult, searchAll } from '../api/search';
import { SEARCH_SHORTCUT_ARIA } from '../hooks/useSearchShortcut';
import { ENTITY_KIND_KEYS, ENTITY_SENSITIVITY_KEYS } from '../utils/entityLabels';
import {
  activityHref,
  contactHref,
  entityHref,
  noteHref,
  searchResultsHref,
} from '../utils/searchLinks';
import { hitReason } from '../utils/searchMatch';

// #2174/#2472: the top-bar search covers contacts, notes, activities and entities. The
// dropdown shows the top DROPDOWN_LIMIT hits per category and a last row that
// opens the full results page (one tab per category).
const DROPDOWN_LIMIT = 3;
const MIN_QUERY_LENGTH = 2;
const DEBOUNCE_MS = 300;

// Pixel strings, not 1: MUI's sx reads a bare 0..1 number as a fraction.
const visuallyHidden = {
  position: 'absolute',
  width: '1px',
  height: '1px',
  overflow: 'hidden',
  clipPath: 'inset(50%)',
  whiteSpace: 'nowrap',
} as const;

type Kind = 'contacts' | 'notes' | 'activities' | 'entities' | 'all' | 'none' | 'error';

interface Option {
  key: string;
  kind: Kind;
  primary: string;
  secondary?: string;
  // Issue #2744: why a contact hit matched ("Matches: email"); absent for name-only.
  reason?: string;
  to: string;
}

function toOptions(result: SearchResult, query: string, t: TFunction): Option[] {
  const options: Option[] = [];
  for (const c of result.contacts) {
    options.push({
      key: `c${c.id}`,
      kind: 'contacts',
      primary: `${c.firstname} ${c.lastname}`.trim() || c.fn || '',
      secondary: c.primary_email || c.org,
      reason: hitReason(t, c),
      to: contactHref(c.id),
    });
  }
  for (const n of result.notes) {
    options.push({
      key: `n${n.id}`,
      kind: 'notes',
      primary: n.content,
      secondary: n.contact_name,
      to: noteHref(n, query),
    });
  }
  for (const a of result.activities) {
    options.push({
      key: `a${a.id}`,
      kind: 'activities',
      primary: a.title || a.description || '',
      secondary: a.location,
      to: activityHref(query),
    });
  }
  for (const e of result.entities) {
    options.push({
      key: `e${e.id}`,
      kind: 'entities',
      primary: e.name,
      secondary: [
        t(ENTITY_KIND_KEYS[e.kind]),
        e.sensitivity !== 'normal' ? t(ENTITY_SENSITIVITY_KEYS[e.sensitivity]) : '',
      ]
        .filter(Boolean)
        .join(' · '),
      reason: hitReason(t, e),
      to: entityHref(e.id),
    });
  }
  if (options.length === 0) {
    options.push({
      key: 'none',
      kind: 'none',
      primary: t('globalSearch.noResults', { query }),
      to: searchResultsHref(query),
    });
  } else {
    options.push({
      key: 'all',
      kind: 'all',
      primary: t('globalSearch.seeAll', { query }),
      to: searchResultsHref(query),
    });
  }
  return options;
}

// The AppBar's fixed foreground (theme.palette.brandBar, set by buildTheme).
// Falls back to white when rendered outside AppThemeProvider (plain MUI theme).
const barText = (theme: Theme): string =>
  theme.palette.brandBar?.contrastText ?? theme.palette.common.white;
const barMuted = (theme: Theme): string =>
  theme.palette.brandBar?.contrastTextMuted ?? theme.palette.common.white;

// #3048: the shortcut hint shows the platform's modifier.
const isApplePlatform = (): boolean =>
  typeof navigator !== 'undefined' && /Mac|iPhone|iPad|iPod/.test(navigator.userAgent);

export interface GlobalSearchProps {
  /**
   * `bar` (default): styled against the dark AppBar (`palette.brandBar`).
   * `surface` (#3048): the sidebar instance -- full width, ordinary surface
   * text colours and the theme's control outline, plus a Ctrl/⌘ K hint.
   */
  variant?: 'bar' | 'surface';
  /** The text input, for the shell's Ctrl/⌘+K shortcut. */
  inputRef?: Ref<HTMLInputElement>;
}

export default function GlobalSearch({ variant = 'bar', inputRef }: GlobalSearchProps = {}) {
  const surface = variant === 'surface';
  // Icon colour for the adornment buttons.
  const iconColor = surface ? 'text.secondary' : barMuted;
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const [query, setQuery] = useState('');
  const [options, setOptions] = useState<Option[]>([]);
  const [loading, setLoading] = useState(false);
  // #2695: the dropdown's count (or failure) for screen readers, in a visually
  // hidden status region; the listbox itself announces nothing on a new response.
  const [announcement, setAnnouncement] = useState('');
  const highlighted = useRef<Option | null>(null);

  // Stale-response guard (issue #960): a slow response for an abandoned query
  // must never overwrite the results (or spinner) for a newer one.
  const requestRef = useRef(0);

  useEffect(() => {
    const requestId = ++requestRef.current;
    const term = query.trim();
    if ([...term].length < MIN_QUERY_LENGTH) {
      setOptions([]);
      setAnnouncement('');
      return;
    }
    const timer = setTimeout(() => {
      void (async () => {
        setLoading(true);
        try {
          const result = await searchAll(term, DROPDOWN_LIMIT);
          if (requestRef.current !== requestId) return;
          setOptions(toOptions(result, term, t));
          const hits =
            result.contacts.length +
            result.notes.length +
            result.activities.length +
            result.entities.length;
          setAnnouncement(
            hits > 0
              ? t('globalSearch.resultCount', { count: hits })
              : t('globalSearch.noResults', { query: term }),
          );
        } catch (err) {
          if (requestRef.current !== requestId) return;
          console.error('Search error:', err);
          // #2710: say so instead of showing an empty, silent popup.
          setOptions([
            {
              key: 'error',
              kind: 'error',
              primary: t('globalSearch.failed'),
              to: searchResultsHref(term),
            },
          ]);
          setAnnouncement(t('globalSearch.failed'));
        } finally {
          if (requestRef.current === requestId) setLoading(false);
        }
      })();
    }, DEBOUNCE_MS);
    return () => clearTimeout(timer);
  }, [query, t]);

  // Any navigation (a result click, the logo, the nav drawer) starts the box
  // over, so a stale query never lingers over an unrelated page.
  useEffect(() => reset(), [pathname]);

  const reset = () => {
    setQuery('');
    setOptions([]);
    setAnnouncement('');
    highlighted.current = null;
  };

  const submit = () => {
    const term = query.trim();
    if (!term) return;
    void navigate(searchResultsHref(term));
    reset();
  };

  const groupLabel = (kind: string) => {
    switch (kind) {
      case 'contacts':
        return t('globalSearch.groupContacts');
      case 'notes':
        return t('globalSearch.groupNotes');
      case 'activities':
        return t('globalSearch.groupActivities');
      case 'entities':
        return t('globalSearch.groupEntities');
      default:
        return '';
    }
  };

  return (
    <>
      <Box role="status" sx={visuallyHidden}>
        {announcement}
      </Box>
      <Autocomplete<Option, false, false, true>
        freeSolo
        size="small"
        options={options}
        // The server already ranked and limited the hits; MUI's own text filter
        // would drop FTS matches whose label does not contain the typed text
        // (a stemmed or address match) and the synthetic rows.
        filterOptions={(o) => o}
        groupBy={(o) => o.kind}
        getOptionLabel={(o) => (typeof o === 'string' ? o : '')}
        isOptionEqualToValue={(a, b) => typeof b !== 'string' && a.key === b.key}
        loading={loading}
        inputValue={query}
        onInputChange={(_, value, reason) => {
          if (reason === 'reset') return; // selecting an option must not rewrite the box
          // #2697: typing, clearing or Escape ends any highlight; a stale one made
          // Enter skip submit().
          highlighted.current = null;
          setQuery(value);
        }}
        onClose={() => {
          highlighted.current = null;
        }}
        slotProps={{
          // MUI points the listbox's aria-labelledby at a label element that does
          // not exist here (#2695); name it directly instead.
          listbox: { 'aria-labelledby': undefined, 'aria-label': t('globalSearch.label') },
        }}
        onHighlightChange={(_, option) => {
          highlighted.current = option;
        }}
        onChange={(_, value) => {
          if (typeof value === 'string') {
            submit(); // freeSolo: Enter on typed text
          } else if (value) {
            void navigate(value.to);
            reset();
          }
        }}
        onKeyDown={(event) => {
          // With a highlighted row MUI selects it; otherwise Enter submits the
          // typed text to the results page.
          if (event.key === 'Enter' && !highlighted.current) {
            submit();
            // Stop MUI also reporting the typed string through onChange.
            (event as typeof event & { defaultMuiPrevented?: boolean }).defaultMuiPrevented = true;
          }
        }}
        renderGroup={(params) => (
          // #2695: a listbox may only own options and groups, so the wrapper is
          // presentational and the options sit in a named role="group".
          <li key={params.key} role="presentation">
            {groupLabel(params.group) && (
              <Typography
                id={`gs-group-${params.group}`}
                variant="overline"
                component="div"
                sx={{ px: 2, pt: 1, color: 'text.secondary', lineHeight: 2 }}
              >
                {groupLabel(params.group)}
              </Typography>
            )}
            {/* biome-ignore lint/a11y/useSemanticElements: <fieldset> is not valid inside role="listbox"; axe wants options in a role="group" list (#2695) */}
            <ul
              role="group"
              aria-labelledby={groupLabel(params.group) ? `gs-group-${params.group}` : undefined}
              style={{ padding: 0 }}
            >
              {params.children}
            </ul>
          </li>
        )}
        renderOption={(props, option) => {
          const { key: _k, ...liProps } = props as typeof props & { key?: string };
          return (
            <li {...liProps} key={option.key}>
              <Box sx={{ minWidth: 0, width: '100%' }}>
                <Typography
                  variant="body2"
                  noWrap
                  sx={{
                    color:
                      option.kind === 'all' || option.kind === 'none' || option.kind === 'error'
                        ? 'text.secondary'
                        : undefined,
                  }}
                >
                  {option.primary}
                </Typography>
                {option.secondary && (
                  <Typography
                    variant="caption"
                    noWrap
                    sx={{ color: 'text.secondary', display: 'block' }}
                  >
                    {option.secondary}
                  </Typography>
                )}
                {option.reason && (
                  <Typography
                    variant="caption"
                    noWrap
                    sx={{ color: 'text.secondary', display: 'block', fontStyle: 'italic' }}
                  >
                    {option.reason}
                  </Typography>
                )}
              </Box>
            </li>
          );
        }}
        renderInput={(params) => (
          <TextField
            {...params}
            placeholder={t('globalSearch.placeholder')}
            variant="outlined"
            inputRef={inputRef}
            sx={
              surface
                ? {
                    width: '100%',
                    '& .MuiInputBase-input': { color: 'text.primary' },
                    '& .MuiInputBase-input::placeholder': { color: 'text.secondary', opacity: 1 },
                  }
                : {
                    width: { xs: 150, sm: 200, md: 300 },
                    mr: 2,
                    '& .MuiOutlinedInput-root': {
                      // #3097: no alpha tints; roles guaranteed against primary.main.
                      backgroundColor: 'transparent',
                      '&:hover': { backgroundColor: 'transparent' },
                      '& fieldset': { borderColor: barMuted },
                      '&:hover fieldset': { borderColor: barText },
                      '&.Mui-focused fieldset': { borderColor: barText },
                    },
                    '& .MuiInputBase-input': { color: barText },
                    '& .MuiInputBase-input::placeholder': { color: barMuted, opacity: 1 },
                  }
            }
            slotProps={{
              ...params.slotProps,
              htmlInput: {
                ...params.slotProps.htmlInput,
                'aria-label': t('globalSearch.label'),
                'aria-keyshortcuts': SEARCH_SHORTCUT_ARIA,
              },
              input: {
                ...params.slotProps.input,
                startAdornment: (
                  <InputAdornment position="start">
                    <IconButton
                      size="small"
                      onClick={submit}
                      aria-label={t('app.submitSearch')}
                      sx={{ color: iconColor, p: 0.5 }}
                    >
                      <SearchIcon />
                    </IconButton>
                  </InputAdornment>
                ),
                endAdornment: query ? (
                  <InputAdornment position="end">
                    <IconButton
                      size="small"
                      onClick={reset}
                      aria-label={t('contacts.searchClear')}
                      sx={{ color: iconColor, p: 0.5 }}
                    >
                      <ClearIcon fontSize="small" />
                    </IconButton>
                  </InputAdornment>
                ) : surface ? (
                  // The shortcut itself is exposed through aria-keyshortcuts;
                  // the visible hint is decoration for sighted users.
                  <InputAdornment position="end" aria-hidden>
                    <Box
                      component="kbd"
                      sx={{
                        px: 0.75,
                        py: 0.25,
                        border: 1,
                        borderColor: 'divider',
                        borderRadius: 1,
                        color: 'text.secondary',
                        fontFamily: 'inherit',
                        fontSize: '0.75rem',
                        lineHeight: 1.4,
                        whiteSpace: 'nowrap',
                      }}
                    >
                      {isApplePlatform() ? '⌘ K' : t('globalSearch.shortcutHint')}
                    </Box>
                  </InputAdornment>
                ) : null,
              },
            }}
          />
        )}
      />
    </>
  );
}
