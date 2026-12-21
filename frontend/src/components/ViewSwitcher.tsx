import { Box, ToggleButton, ToggleButtonGroup } from '@mui/material';
import { Link } from 'react-router';

// Issues #3844/#3845 (ADR 0050): the shared view-switcher pattern. It is a
// MUI ToggleButtonGroup in a labelled group role whose options are router
// links (not buttons) carrying aria-current="page" on the current view. It
// lives inside the page header, never as a second navigation landmark.
interface ViewSwitcherItem {
  to: string;
  label: string;
}

interface ViewSwitcherProps {
  label: string;
  current: string;
  items: readonly ViewSwitcherItem[];
}

// ToggleButton adds aria-pressed to its button; these are links, where the
// current view is conveyed by aria-current instead. Spreading undefined removes
// the attribute without passing an invalid literal ARIA value.
const NO_TOGGLE_PRESSED = { 'aria-pressed': undefined } as const;

export default function ViewSwitcher({ label, current, items }: ViewSwitcherProps) {
  return (
    <Box sx={{ maxWidth: '100%', minWidth: 0 }}>
      <ToggleButtonGroup
        role="group"
        aria-label={label}
        exclusive
        color="primary"
        size="small"
        value={current}
        sx={{
          flexWrap: 'wrap',
          maxWidth: '100%',
          '& .MuiToggleButton-root': {
            // WCAG 2.5.5 / Material: 44px target at phone widths.
            minHeight: 44,
            minWidth: 44,
            px: { xs: 1.25, sm: 1.5 },
            py: 0.5,
            color: 'text.secondary',
            whiteSpace: 'normal',
            overflowWrap: 'anywhere',
            textAlign: 'center',
            lineHeight: 1.2,
            textTransform: 'none',
          },
          '& .MuiToggleButton-root.Mui-selected': {
            color: 'primary.main',
          },
        }}
      >
        {items.map((item) => (
          <ToggleButton
            key={item.to}
            component={Link}
            to={item.to}
            value={item.to}
            aria-current={item.to === current ? 'page' : undefined}
            {...NO_TOGGLE_PRESSED}
          >
            {item.label}
          </ToggleButton>
        ))}
      </ToggleButtonGroup>
    </Box>
  );
}
