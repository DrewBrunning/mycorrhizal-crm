import { Box } from '@mui/material';
import { useTranslation } from 'react-i18next';
import ContactFieldSettings from './components/ContactFieldSettings';
import CustomFieldsSettings from './components/CustomFieldsSettings';
import LinkFieldTypesSettings from './components/LinkFieldTypesSettings';
import PageHeader from './components/PageHeader';
import { useDocumentTitle } from './hooks/useDocumentTitle';

export default function ContactFieldsSettingsPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('settings.sections.contactFields.title'));

  return (
    <Box sx={{ maxWidth: 960, mx: 'auto', mt: 2, p: 2 }}>
      <PageHeader title={t('settings.sections.contactFields.title')} sx={{ mb: 1.5 }} />
      <ContactFieldSettings />
      <CustomFieldsSettings />
      <LinkFieldTypesSettings />
    </Box>
  );
}
