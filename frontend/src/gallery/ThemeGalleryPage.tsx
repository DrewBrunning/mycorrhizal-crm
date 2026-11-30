import { Box, Typography } from '@mui/material';
import { useThemePreference } from '../AppThemeProvider';
import RolesPanel from './RolesPanel';
import { SECTIONS } from './sections';

/**
 * Internal, test-only page showing every kind of UI element under one theme and
 * mode, so a theme can be judged at a glance and axe/screenshot checks can target a
 * single page. Never linked from the app; built only by vite.gallery.config.ts.
 */
export default function ThemeGalleryPage() {
  const { themeId, mode } = useThemePreference();
  return (
    <Box
      component="main"
      sx={{
        bgcolor: 'background.default',
        color: 'text.primary',
        minHeight: '100vh',
        p: { xs: 2, md: 4 },
      }}
    >
      <Typography variant="h5" component="h1" gutterBottom data-testid="gallery-title">
        Theme gallery
      </Typography>
      <Typography variant="body2" sx={{ mb: 3 }} data-testid="gallery-current">
        theme: <strong>{themeId}</strong> · mode: <strong>{mode}</strong>
      </Typography>
      {SECTIONS.map((section) => (
        <Box
          component="section"
          key={section.id}
          aria-labelledby={`gallery-h-${section.id}`}
          sx={{ mb: 4 }}
        >
          <Typography
            id={`gallery-h-${section.id}`}
            variant="h6"
            component="h2"
            gutterBottom
            data-testid={`gallery-${section.id}`}
          >
            {section.title}
          </Typography>
          {section.render()}
        </Box>
      ))}
      <Box component="section" aria-labelledby="gallery-h-roles" sx={{ mb: 4 }}>
        <Typography
          id="gallery-h-roles"
          variant="h6"
          component="h2"
          gutterBottom
          data-testid="gallery-roles"
        >
          Roles and contrast
        </Typography>
        <RolesPanel themeId={themeId} mode={mode} />
      </Box>
    </Box>
  );
}
