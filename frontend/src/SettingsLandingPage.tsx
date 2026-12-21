import { Box, Card, CardActionArea, CardContent, Stack, Typography } from '@mui/material';
import { useTranslation } from 'react-i18next';
import { Link as RouterLink } from 'react-router';
import { isAdmin } from './auth';
import PageHeader from './components/PageHeader';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { SETTINGS_AREAS } from './settingsAreas';

export default function SettingsLandingPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('settings.title'));
  const admin = isAdmin();
  const areas = SETTINGS_AREAS.filter((area) => !area.adminOnly || admin);

  return (
    <Box sx={{ maxWidth: 960, mx: 'auto', mt: 2, p: 2 }}>
      <PageHeader title={t('settings.title')} sx={{ mb: 1.5 }} />
      <Stack spacing={2} component="ul" sx={{ listStyle: 'none', p: 0, m: 0 }}>
        {areas.map((area) => (
          <Box component="li" key={area.id}>
            <Card>
              <CardActionArea component={RouterLink} to={area.path}>
                <CardContent
                  sx={{
                    display: 'flex',
                    alignItems: 'flex-start',
                    gap: 2,
                    py: 1.5,
                    '&:last-child': { pb: 1.5 },
                  }}
                >
                  <Box sx={{ display: 'flex', pt: 0.25, color: 'text.secondary' }}>{area.icon}</Box>
                  <Box>
                    <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
                      {t(area.titleKey)}
                    </Typography>
                    <Typography variant="body2" color="text.secondary">
                      {t(area.descriptionKey)}
                    </Typography>
                  </Box>
                </CardContent>
              </CardActionArea>
            </Card>
          </Box>
        ))}
      </Stack>
    </Box>
  );
}
