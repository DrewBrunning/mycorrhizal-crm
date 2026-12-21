import { Box, Link } from '@mui/material';
import { useTranslation } from 'react-i18next';
import { Link as RouterLink } from 'react-router';
import { isAdmin } from './auth';
import BuildVersionCard from './components/BuildVersionCard';
import PageHeader from './components/PageHeader';
import { useDocumentTitle } from './hooks/useDocumentTitle';

export default function SettingsAboutPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('settings.sections.about.title'));

  return (
    <Box sx={{ maxWidth: 960, mx: 'auto', mt: 2, p: 2 }}>
      <PageHeader title={t('settings.sections.about.title')} sx={{ mb: 1.5 }} />
      {/* Which build is running -- what a user quotes in a bug report. */}
      <BuildVersionCard />
      {/* The full operational snapshot lives on its own admin page (issue
          #649); admins get a cross-link from here, non-admins never see it. */}
      {isAdmin() && (
        <Box sx={{ mb: 2 }}>
          <Link component={RouterLink} to="/system-status">
            {t('settings.about.viewSystemStatus')}
          </Link>
        </Box>
      )}
    </Box>
  );
}
