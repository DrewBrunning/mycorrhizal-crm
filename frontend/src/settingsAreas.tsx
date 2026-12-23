import AdminPanelSettingsOutlinedIcon from '@mui/icons-material/AdminPanelSettingsOutlined';
import ContactsOutlinedIcon from '@mui/icons-material/ContactsOutlined';
import ExtensionOutlinedIcon from '@mui/icons-material/ExtensionOutlined';
import InfoOutlinedIcon from '@mui/icons-material/InfoOutlined';
import LockOutlinedIcon from '@mui/icons-material/LockOutlined';
import NotificationsOutlinedIcon from '@mui/icons-material/NotificationsOutlined';
import PaletteOutlinedIcon from '@mui/icons-material/PaletteOutlined';
import PersonOutlinedIcon from '@mui/icons-material/PersonOutlined';
import type { ReactElement } from 'react';

// ADR 0050 §6: Settings is the eight configuration groups from Android, in
// the same order. The keys are literal strings so the i18n key-usage scan can
// see every one of them.
export type SettingsAreaId =
  | 'account'
  | 'appearance'
  | 'privacy'
  | 'contactFields'
  | 'tracking'
  | 'integrations'
  | 'administration'
  | 'about';

export interface SettingsArea {
  id: SettingsAreaId;
  path: string;
  icon: ReactElement;
  titleKey: string;
  descriptionKey: string;
  /** Hidden from the Settings hub for non-admins. */
  adminOnly?: boolean;
  /** Extra routes whose pages belong to this group (e.g. admin pages). */
  alsoMatches?: string[];
}

export const SETTINGS_AREAS: SettingsArea[] = [
  {
    id: 'account',
    path: '/settings/account',
    icon: <PersonOutlinedIcon />,
    titleKey: 'settings.sections.account.title',
    descriptionKey: 'settings.sections.account.description',
  },
  {
    id: 'appearance',
    path: '/settings/appearance',
    icon: <PaletteOutlinedIcon />,
    titleKey: 'settings.sections.appearance.title',
    descriptionKey: 'settings.sections.appearance.description',
  },
  {
    id: 'privacy',
    path: '/settings/privacy',
    icon: <LockOutlinedIcon />,
    titleKey: 'settings.sections.privacy.title',
    descriptionKey: 'settings.sections.privacy.description',
  },
  {
    id: 'contactFields',
    path: '/settings/contacts-fields',
    icon: <ContactsOutlinedIcon />,
    titleKey: 'settings.sections.contactFields.title',
    descriptionKey: 'settings.sections.contactFields.description',
  },
  {
    id: 'tracking',
    path: '/settings/tracking',
    icon: <NotificationsOutlinedIcon />,
    titleKey: 'settings.sections.tracking.title',
    descriptionKey: 'settings.sections.tracking.description',
  },
  {
    id: 'integrations',
    path: '/settings/integrations',
    icon: <ExtensionOutlinedIcon />,
    titleKey: 'settings.sections.integrations.title',
    descriptionKey: 'settings.sections.integrations.description',
  },
  {
    id: 'administration',
    path: '/settings/administration',
    icon: <AdminPanelSettingsOutlinedIcon />,
    titleKey: 'settings.sections.administration.title',
    descriptionKey: 'settings.sections.administration.description',
    adminOnly: true,
    alsoMatches: ['/users', '/system-events', '/system-status'],
  },
  {
    id: 'about',
    path: '/settings/about',
    icon: <InfoOutlinedIcon />,
    titleKey: 'settings.sections.about.title',
    descriptionKey: 'settings.sections.about.description',
  },
];
