import { useTranslation } from 'react-i18next';
import ViewSwitcher from './ViewSwitcher';

type PeopleView = 'list' | 'network' | 'map';

const PATHS: Record<PeopleView, string> = {
  list: '/contacts',
  network: '/network',
  map: '/map',
};

export default function PeopleViewSwitcher({ current }: { current: PeopleView }) {
  const { t } = useTranslation();
  return (
    <ViewSwitcher
      label={t('peopleViews.label')}
      current={PATHS[current]}
      items={[
        { to: PATHS.list, label: t('peopleViews.list') },
        { to: PATHS.network, label: t('nav.network') },
        { to: PATHS.map, label: t('nav.map') },
      ]}
    />
  );
}
