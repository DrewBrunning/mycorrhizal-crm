import {
  Box,
  Chip,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Typography,
} from '@mui/material';
import { getThemeDefinition, type ThemeMode } from '../themes';
import { contrastRows } from './contrast';

const ROLE_PATHS = [
  'primary.main',
  'primary.dark',
  'primary.contrastText',
  'secondary.main',
  'secondary.dark',
  'secondary.contrastText',
  'success.main',
  'warning.main',
  'error.main',
  'info.main',
  'background.default',
  'background.paper',
  'surface.default',
  'surface.raised',
  'surface.sunken',
  'action.selected',
  'action.hover',
  'text.primary',
  'text.secondary',
  'text.onBrand',
  'text.onBrandMuted',
  'border.subtle',
  'border.strong',
  'focus.ring',
  'divider',
] as const;

function roleValue(roles: object, path: string): string {
  return path
    .split('.')
    .reduce<unknown>((o, k) => (o as Record<string, unknown>)[k], roles) as string;
}

/** Every semantic role as a swatch, plus live contrast of each checked pair with a tier verdict. */
export default function RolesPanel({ themeId, mode }: { themeId: string; mode: ThemeMode }) {
  const def = getThemeDefinition(themeId);
  const roles = def.tokens[mode];
  const rows = contrastRows(roles, def.tier);
  const failing = rows.filter((r) => !r.pass).length;
  return (
    <Box>
      <Typography variant="body2" sx={{ mb: 1 }} data-testid="gallery-roles-verdict">
        Tier <strong>{def.tier}</strong>:{' '}
        {failing === 0 ? 'all pairs pass' : `${failing} pair(s) fail`}
      </Typography>
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fill, minmax(190px, 1fr))',
          gap: 1,
          mb: 3,
        }}
      >
        {ROLE_PATHS.map((path) => {
          const hex = roleValue(roles, path);
          return (
            <Box key={path} sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
              <Box
                aria-hidden
                sx={{
                  width: 28,
                  height: 28,
                  flexShrink: 0,
                  bgcolor: hex,
                  border: 1,
                  borderColor: 'divider',
                  borderRadius: 1,
                }}
              />
              <Typography variant="body2" component="span">
                {path} <code>{hex}</code>
              </Typography>
            </Box>
          );
        })}
      </Box>
      <Table size="small" aria-label="Contrast of checked pairs">
        <TableHead>
          <TableRow>
            <TableCell>Pair</TableCell>
            <TableCell align="right">Ratio</TableCell>
            <TableCell align="right">Required</TableCell>
            <TableCell>Result</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {rows.map((row) => (
            <TableRow key={row.pair} data-pass={row.pass}>
              <TableCell>{row.pair}</TableCell>
              <TableCell align="right">{row.ratio.toFixed(2)}</TableCell>
              <TableCell align="right">{row.required}</TableCell>
              <TableCell>
                <Chip
                  size="small"
                  label={row.pass ? 'pass' : 'fail'}
                  color={row.pass ? 'success' : 'error'}
                  variant="outlined"
                />
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </Box>
  );
}
