// Entry of the internal theme gallery build (gallery.html). Never imported by
// the shipped app. Static sample data only: no router, no API client, no auth.
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import '../colors.css';
import '../i18n/config';
import { AppThemeProvider } from '../AppThemeProvider';
import { forcedThemeFromSearch } from './query';
import ThemeGalleryPage from './ThemeGalleryPage';

const root = document.getElementById('root');
if (root) {
  createRoot(root).render(
    <StrictMode>
      <AppThemeProvider forced={forcedThemeFromSearch(window.location.search)}>
        <ThemeGalleryPage />
      </AppThemeProvider>
    </StrictMode>,
  );
}
