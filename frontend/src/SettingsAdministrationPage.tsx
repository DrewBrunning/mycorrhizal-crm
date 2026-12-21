import { Box, Card, CardActionArea, CardContent, Typography } from '@mui/material';
import { useTranslation } from 'react-i18next';
import { Link as RouterLink } from 'react-router';
import PageHeader from './components/PageHeader';
import { useDocumentTitle } from './hooks/useDocumentTitle';

const ADMIN_LINKS = [
  { path: '/users', titleKey: 'nav.users' },
  { path: '/system-events', titleKey: 'nav.systemEvents' },
  { path: '/system-status', titleKey: 'nav.systemStatus' },
] as const;

export default function SettingsAdministrationPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('settings.sections.administration.title'));

  return (
    <Box sx={{ maxWidth: 960, mx: 'auto', mt: 2, p: 2 }}>
      <PageHeader title={t('settings.sections.administration.title')} sx={{ mb: 1.5 }} />
      {ADMIN_LINKS.map((item) => (
        <Card key={item.path} sx={{ mb: 2 }}>
          <CardActionArea component={RouterLink} to={item.path}>
            <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
              <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
                {t(item.titleKey)}
              </Typography>
            </CardContent>
          </CardActionArea>
        </Card>
      ))}
    </Box>
  );
}
