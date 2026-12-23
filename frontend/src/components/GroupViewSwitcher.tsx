import { useTranslation } from 'react-i18next';
import ViewSwitcher from './ViewSwitcher';

type GroupView = 'circles' | 'tags' | 'households';

const PATHS: Record<GroupView, string> = {
  circles: '/circles',
  tags: '/circles?tab=tags',
  households: '/households',
};

export default function GroupViewSwitcher({ current }: { current: GroupView }) {
  const { t } = useTranslation();
  return (
    <ViewSwitcher
      label={t('groupViews.label')}
      current={PATHS[current]}
      items={[
        { to: PATHS.circles, label: t('groupViews.circles') },
        { to: PATHS.tags, label: t('groupViews.tags') },
        { to: PATHS.households, label: t('groupViews.households') },
      ]}
    />
  );
}
