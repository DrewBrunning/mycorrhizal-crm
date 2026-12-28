import { mdiCalendarPlus } from '@mdi/js';
import CakeIcon from '@mui/icons-material/Cake';
import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import EmailIcon from '@mui/icons-material/Email';
import InfoOutlinedIcon from '@mui/icons-material/InfoOutlined';
import NotificationsIcon from '@mui/icons-material/Notifications';
import RepeatIcon from '@mui/icons-material/Repeat';
import ShuffleIcon from '@mui/icons-material/Shuffle';
import SkipNextIcon from '@mui/icons-material/SkipNext';
import StarIcon from '@mui/icons-material/Star';
import WarningIcon from '@mui/icons-material/Warning';
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  Chip,
  IconButton,
  Popover,
  Stack,
  SvgIcon,
  Tooltip,
  Typography,
} from '@mui/material';
import { alpha } from '@mui/material/styles';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router';
import { createActivity } from './api/activities';
import type { OverdueCadence } from './api/cadencePolicies';
import {
  type ContactSyncConflict,
  dismissContactSyncConflict,
  restoreContactSyncConflict,
} from './api/contactSyncConflicts';
import type { Birthday, Contact } from './api/contacts';
import {
  type DashboardContactRelationship,
  type DashboardRandomContact,
  type DashboardReminder,
  getDashboard,
} from './api/dashboard';
import type { OverdueDataDecayPolicy } from './api/dataDecayPolicies';
import { getUpcomingOccasions, type UpcomingOccasion } from './api/occasionObligations';
import { dismissReachOutSuggestion, type ReachOutSuggestion } from './api/reachOutSuggestions';
import { completeReminder, skipReminder } from './api/reminders';
import AddActivityDialog from './components/AddActivityDialog';
import ContactAvatar from './components/ContactAvatar';
import DataDecayOverdueList from './components/DataDecayOverdueList';
import FormattedDate from './components/FormattedDate';
import { ContactListSkeleton } from './components/LoadingSkeletons';
import OverdueCadenceList from './components/OverdueCadenceList';
import PageHeader from './components/PageHeader';
import ReachOutSuggestionsList from './components/ReachOutSuggestionsList';
import { ReminderDueChip, ReminderGroups } from './components/ReminderGroups';
import SyncConflictList from './components/SyncConflictList';
import UpcomingOccasionsWidget from './components/UpcomingOccasionsWidget';
import { useSnackbar } from './context/SnackbarContext';
import { useDateFormat } from './DateFormatProvider';
import { useCircles } from './hooks/useCircles';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { activityWireDates, endDateFieldError } from './utils/activityRange';
import { upcomingBirthdayAge } from './utils/birthdayAge';
import { dashboardGridSx } from './utils/dashboardGrid';
import { getErrorMessage, handleError, handleFetchError } from './utils/errorHandler';
import { itemLabel } from './utils/itemLabel';
import { isBeforeLocalToday } from './utils/localDate';
import { reminderTitle } from './utils/reminderTitle';
import { UserFacingError } from './utils/userFacingError';

// "Showing 25 of 112" under a block the server capped (issue #1791). Renders
// nothing when the block was not truncated.
function TruncationNote({ shown, total }: { shown: number; total: number }) {
  const { t } = useTranslation();
  if (total <= shown) return null;
  return (
    <Typography variant="caption" sx={{ display: 'block', mt: 1, color: 'text.secondary' }}>
      {t('dashboard.showingOf', { shown, total })}
    </Typography>
  );
}

// Issue #1761: the one-line "why is this contact here" subtitle on a Stay in
// Touch card. The server already reduced the cadence to calendar-day counts,
// so this only chooses the sentence (and its plural) — no client date math.
function StayInTouchReason({
  relationship,
}: {
  relationship?: DashboardContactRelationship | null;
}) {
  const { t } = useTranslation();
  let reason: string;
  if (relationship?.has_cadence && relationship.days_until_due != null) {
    const days = relationship.days_until_due;
    reason =
      days < 0
        ? t('cadence.overdueBy', { count: Math.abs(days) })
        : days === 0
          ? t('dashboard.dueToday')
          : t('dashboard.dueIn', { count: days });
  } else if (relationship?.days_since_last_interaction != null) {
    const days = relationship.days_since_last_interaction;
    reason =
      days === 0 ? t('dashboard.lastTalkedToday') : t('dashboard.lastTalkedAgo', { count: days });
  } else if (relationship) {
    reason = t('dashboard.noInteractionsYet');
  } else {
    // Older server: the relationship block is absent, so we cannot claim
    // anything about the last interaction.
    reason = t('dashboard.keepInTouch');
  }
  return (
    <Typography variant="caption" sx={{ display: 'block', mt: 0.25, color: 'text.secondary' }}>
      {reason}
    </Typography>
  );
}

// Issue #3809: a quick "add activity" button on a dashboard contact card. It is a
// sibling of the card link (a button inside an anchor is invalid), revealed on
// hover/focus and always visible on touch devices.
const quickAddWrapperSx = {
  position: 'relative',
  '&:hover .quick-add, &:focus-within .quick-add': { opacity: 1 },
  '@media (hover: none)': { '& .quick-add': { opacity: 1 } },
} as const;

function QuickAddActivityButton({ name, onClick }: { name: string; onClick: () => void }) {
  const { t } = useTranslation();
  const label = t('dashboard.addActivityFor', { name });
  return (
    <Tooltip title={label}>
      <IconButton
        className="quick-add"
        size="small"
        color="primary"
        onClick={onClick}
        aria-label={label}
        sx={{
          position: 'absolute',
          top: '50%',
          right: 8,
          transform: 'translateY(-50%)',
          opacity: 0,
          transition: 'opacity 0.2s',
          '&:focus-visible': { opacity: 1 },
        }}
      >
        <SvgIcon fontSize="small">
          <path d={mdiCalendarPlus} />
        </SvgIcon>
      </IconButton>
    </Tooltip>
  );
}

function DashboardPage() {
  const [activityContactId, setActivityContactId] = useState<number | null>(null);
  const handleSaveActivity = async (activity: {
    title: string;
    description: string;
    location: string;
    date: string;
    end_date?: string;
    contact_ids: number[];
  }) => {
    try {
      return await createActivity({
        title: activity.title,
        description: activity.description,
        location: activity.location,
        ...activityWireDates(activity),
        contact_ids: activity.contact_ids,
      });
    } catch (err) {
      if (endDateFieldError(err)) throw err;
      handleError(err, { operation: 'saving activity' });
      throw new UserFacingError(getErrorMessage(err));
    }
  };
  const { t } = useTranslation();
  useDocumentTitle(t('nav.dashboard'));
  const navigate = useNavigate();
  const { formatBirthday: formatBirthdayDate } = useDateFormat();
  const { showError } = useSnackbar();
  // Issue #4146: only the newest complete/skip refetch may write state; an
  // older response arriving late must not replace newer reminders or totals.
  const reminderRefetchSeq = useRef(0);
  const [birthdays, setBirthdays] = useState<Birthday[]>([]);
  const [randomContacts, setRandomContacts] = useState<DashboardRandomContact[]>([]);
  // Issue #173: the favorites quick-access block.
  const [favoriteContacts, setFavoriteContacts] = useState<Contact[]>([]);
  const [upcomingReminders, setUpcomingReminders] = useState<DashboardReminder[]>([]);
  const [overdueCadences, setOverdueCadences] = useState<OverdueCadence[]>([]);
  const [reachOutSuggestions, setReachOutSuggestions] = useState<ReachOutSuggestion[]>([]);
  const [syncConflicts, setSyncConflicts] = useState<ContactSyncConflict[]>([]);
  const [dataDecayOverdue, setDataDecayOverdue] = useState<OverdueDataDecayPolicy[]>([]);
  // Issue #1791: each list block is capped server-side; these are the uncapped
  // sizes, so a truncated block can say "showing 25 of N".
  const [totals, setTotals] = useState({
    birthdays: 0,
    reminders: 0,
    overdue: 0,
    reachOut: 0,
    syncConflicts: 0,
    dataDecay: 0,
  });
  // Issue #3254: summary-strip counts from the same composite call.
  const [summary, setSummary] = useState({ contacts: 0, favorites: 0, dueWeek: 0 });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [birthdaysInfoAnchor, setBirthdaysInfoAnchor] = useState<HTMLElement | null>(null);
  const [remindersInfoAnchor, setRemindersInfoAnchor] = useState<HTMLElement | null>(null);
  const [stayInTouchInfoAnchor, setStayInTouchInfoAnchor] = useState<HTMLElement | null>(null);
  const [favoritesInfoAnchor, setFavoritesInfoAnchor] = useState<HTMLElement | null>(null);

  // Occasions widget (ADR 0024, issue #387): a separate fetch from the M3
  // composite dashboard call above -- /occasions/upcoming is a new,
  // independently-windowed (30/90 day) endpoint, not part of that
  // composite's fixed response shape.
  const [upcomingOccasions, setUpcomingOccasions] = useState<UpcomingOccasion[]>([]);
  const [upcomingOccasionsLoading, setUpcomingOccasionsLoading] = useState(true);
  const [upcomingOccasionsError, setUpcomingOccasionsError] = useState<string | null>(null);
  const [occasionsDays, setOccasionsDays] = useState<30 | 90>(30);

  const { circleNamesByUid } = useCircles();

  const loadDashboardData = useCallback(async () => {
    try {
      setLoading(true);
      setError(null);

      // M3: one composite call replaces the birthdays/random-contacts/
      // upcoming-reminders/overdue-cadences fan-out, plus the per-reminder
      // contact lookup that used to follow it — the backend now embeds each
      // reminder's contact_name directly.
      const dashboard = await getDashboard({ includePets: true });

      setBirthdays(dashboard.birthdays);
      setRandomContacts(dashboard.random_contacts);
      setFavoriteContacts(dashboard.favorites);
      setUpcomingReminders(dashboard.upcoming_reminders);
      setOverdueCadences(dashboard.overdue);
      setReachOutSuggestions(dashboard.reach_out_suggestions);
      setSyncConflicts(dashboard.contact_sync_conflicts);
      setDataDecayOverdue(dashboard.data_decay_overdue);
      setTotals({
        birthdays: dashboard.birthdays_total,
        reminders: dashboard.upcoming_reminders_total,
        overdue: dashboard.overdue_total,
        reachOut: dashboard.reach_out_suggestions_total,
        syncConflicts: dashboard.contact_sync_conflicts_total,
        dataDecay: dashboard.data_decay_overdue_total,
      });
      setSummary({
        contacts: dashboard.contacts_total ?? 0,
        favorites: dashboard.favorites_total ?? 0,
        dueWeek: dashboard.reminders_due_week_total ?? 0,
      });
    } catch (err) {
      const message = handleFetchError(err, 'loading dashboard data');
      setError(message);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadDashboardData();
  }, [loadDashboardData]);

  useEffect(() => {
    let cancelled = false;
    void (async () => {
      setUpcomingOccasionsLoading(true);
      setUpcomingOccasionsError(null);
      try {
        const response = await getUpcomingOccasions({ days: occasionsDays });
        if (!cancelled) setUpcomingOccasions(response.occasions || []);
      } catch (err) {
        if (!cancelled)
          setUpcomingOccasionsError(handleFetchError(err, 'loading upcoming occasions'));
      } finally {
        if (!cancelled) setUpcomingOccasionsLoading(false);
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [occasionsDays]);

  // Issue #4146: re-read the composite dashboard after complete/skip so the
  // capped list arrives with every contact name already embedded, and so the
  // due-week summary reflects the server's new count. Apply only the reminder
  // fields -- other sections (notably random_contacts) must not reshuffle.
  const applyReminderRefetch = async (handledReminderId: number) => {
    const seq = ++reminderRefetchSeq.current;
    try {
      const dashboard = await getDashboard({ includePets: true });
      if (seq !== reminderRefetchSeq.current) return;
      setUpcomingReminders(dashboard.upcoming_reminders);
      setTotals((prev) => ({ ...prev, reminders: dashboard.upcoming_reminders_total }));
      setSummary((prev) => ({
        ...prev,
        dueWeek: dashboard.reminders_due_week_total ?? 0,
      }));
    } catch (err) {
      if (seq !== reminderRefetchSeq.current) return;
      // The complete/skip already succeeded server-side, so drop the handled
      // row locally and keep the rest of the list on screen.
      setUpcomingReminders((prev) => prev.filter((r) => r.ID !== handledReminderId));
      setTotals((prev) => ({ ...prev, reminders: Math.max(prev.reminders - 1, 0) }));
      handleError(err, { operation: 'refreshing dashboard reminders' }, { showError });
    }
  };

  const handleCompleteReminder = async (reminderId: number) => {
    try {
      await completeReminder(reminderId);
      // Reload reminders after completion
      await applyReminderRefetch(reminderId);
    } catch (err) {
      handleError(err, { operation: 'completing reminder' });
    }
  };

  const handleSkipReminder = async (reminderId: number) => {
    if (!window.confirm(t('reminders.skipConfirm'))) {
      return;
    }
    try {
      await skipReminder(reminderId);
      // Reload reminders after skipping
      await applyReminderRefetch(reminderId);
    } catch (err) {
      handleError(err, { operation: 'skipping reminder' });
    }
  };

  const handleDismissReachOutSuggestion = async (id: string) => {
    try {
      await dismissReachOutSuggestion(id);
      setReachOutSuggestions((prev) => prev.filter((s) => s.id !== id));
      setTotals((prev) => ({ ...prev, reachOut: Math.max(prev.reachOut - 1, 0) }));
    } catch (err) {
      handleError(err, { operation: 'dismissing reach-out suggestion' });
    }
  };

  // Issue #395: a CardDAV sync overwrote a local edit. Restore re-applies the
  // local value; dismiss acknowledges the remote one. Both remove the notice.
  const handleRestoreSyncConflict = async (conflict: ContactSyncConflict) => {
    if (!window.confirm(t('syncConflicts.restoreConfirm'))) {
      return;
    }
    try {
      await restoreContactSyncConflict(conflict.id);
      setSyncConflicts((prev) => prev.filter((c) => c.id !== conflict.id));
      setTotals((prev) => ({ ...prev, syncConflicts: Math.max(prev.syncConflicts - 1, 0) }));
    } catch (err) {
      handleError(err, { operation: 'restoring sync conflict' });
    }
  };

  const handleDismissSyncConflict = async (id: string) => {
    try {
      await dismissContactSyncConflict(id);
      setSyncConflicts((prev) => prev.filter((c) => c.id !== id));
      setTotals((prev) => ({ ...prev, syncConflicts: Math.max(prev.syncConflicts - 1, 0) }));
    } catch (err) {
      handleError(err, { operation: 'dismissing sync conflict' });
    }
  };

  // remind_at is a calendar day stored at 00:00Z: compare days, not instants.
  // Comparing the instant to "now" flagged a reminder as overdue from 00:00Z on
  // its own due day, which west of UTC is the evening before (#1778).
  const isOverdue = (remindAt: string) => isBeforeLocalToday(remindAt);

  const isBirthdayToday = (birthday: string | undefined) => {
    if (!birthday) return false;
    // Birthday is either "YYYY-MM-DD" or "--MM-DD"; compare month and day to today
    const parts = birthday.split('-').filter((p) => p !== '');
    if (parts.length < 2) return false;
    const month = parseInt(parts[parts.length - 2], 10);
    const day = parseInt(parts[parts.length - 1], 10);
    if (Number.isNaN(month) || Number.isNaN(day)) return false;
    const today = new Date();
    return today.getMonth() + 1 === month && today.getDate() === day;
  };

  const formatBirthday = (birthday: string | undefined) => {
    if (!birthday) return '';

    // Use the date format provider's birthday formatter
    const formattedDate = formatBirthdayDate(birthday);

    // Check if year is present to calculate age
    if (!birthday.startsWith('--')) {
      const parts = birthday.split('-');
      if (parts.length === 3 && parts[0].length === 4) {
        const birthYear = parseInt(parts[0], 10);
        if (!Number.isNaN(birthYear)) {
          // Issue #2681: this card lists the NEXT occurrence, so a birthday
          // still ahead is the age they will turn ("turns 41"), not the age
          // they are now, and one that wrapped into next year counts from that
          // year. Only a birthday that is today reads "(41 years old)".
          const { age, isToday } = upcomingBirthdayAge(birthYear, parts[1], parts[2]);
          // Remove the year from the formatted date for dashboard display (just show DD.MM. or MM/DD)
          const dateWithoutYear = formatBirthdayDate(`--${parts[1]}-${parts[2]}`);
          return `${dateWithoutYear} ${t(isToday ? 'dashboard.yearsOld' : 'dashboard.turnsAge', { age })}`;
        }
      }
    }

    return formattedDate;
  };

  const getContactName = (contact: Contact) => {
    if (contact.nickname) return `${contact.nickname} ${contact.lastname}`;
    return `${contact.firstname} ${contact.lastname}`;
  };

  if (loading) {
    return (
      <Box sx={{ maxWidth: 1400, mx: 'auto', mt: 2, p: 2 }}>
        <PageHeader title={t('dashboard.title')} />
        <Box
          sx={{
            ...dashboardGridSx,
            gap: 3,
          }}
        >
          <Box>
            <ContactListSkeleton count={5} />
          </Box>
          <Box>
            <ContactListSkeleton count={5} />
          </Box>
          <Box>
            <ContactListSkeleton count={5} />
          </Box>
          <Box>
            <ContactListSkeleton count={5} />
          </Box>
        </Box>
      </Box>
    );
  }

  if (error) {
    return (
      <Box sx={{ maxWidth: 1400, mx: 'auto', mt: 2, p: 2 }}>
        <PageHeader title={t('dashboard.title')} />
        <Alert
          severity="error"
          action={
            <Button color="inherit" size="small" onClick={() => void loadDashboardData()}>
              {t('common.tryAgain')}
            </Button>
          }
        >
          {error}
        </Alert>
      </Box>
    );
  }

  // Issue #3254: non-interactive one-line summary; zero parts are omitted and
  // an all-zero dashboard renders nothing.
  const summaryParts = [
    summary.contacts > 0 && t('dashboard.summaryPeople', { count: summary.contacts }),
    summary.favorites > 0 && t('dashboard.summaryFavorites', { count: summary.favorites }),
    summary.dueWeek > 0 && t('dashboard.summaryDueWeek', { count: summary.dueWeek }),
  ].filter(Boolean);

  return (
    <Box sx={{ maxWidth: 1400, mx: 'auto', mt: 2, p: 2 }}>
      <PageHeader title={t('dashboard.title')} sx={{ mb: summaryParts.length > 0 ? 0.5 : 2 }} />
      {summaryParts.length > 0 && (
        <Typography
          variant="body2"
          data-testid="dashboard-summary"
          sx={{ mb: 2, color: 'text.secondary', overflowWrap: 'anywhere' }}
        >
          {summaryParts.join(' · ')}
        </Typography>
      )}

      {/* Overdue cadences (T19) — the screen people actually live in. Only
          rendered when there is something to show; an all-clear dashboard
          stays clean. */}
      {overdueCadences.length > 0 && (
        <Box sx={{ mb: 3 }}>
          <OverdueCadenceList overdue={overdueCadences} loading={loading} error={null} />
          <TruncationNote shown={overdueCadences.length} total={totals.overdue} />
        </Box>
      )}

      {/* Event-driven reach-out suggestions (issue #177) — an org/title/
          address change detected on a contact. Only rendered when there is
          something to show, same "all-clear dashboard stays clean" rule as
          OverdueCadenceList above. */}
      {reachOutSuggestions.length > 0 && (
        <Box sx={{ mb: 3 }}>
          <ReachOutSuggestionsList
            suggestions={reachOutSuggestions}
            loading={loading}
            error={null}
            onDismiss={(p0) => void handleDismissReachOutSuggestion(p0)}
          />
          <TruncationNote shown={reachOutSuggestions.length} total={totals.reachOut} />
        </Box>
      )}

      {/* CardDAV sync conflicts (issue #395) — a remote change overwrote a
          local edit; the user can restore the local value or accept the
          remote one. Only rendered when there is something to show, same
          "all-clear dashboard stays clean" rule as the blocks above. */}
      {syncConflicts.length > 0 && (
        <Box sx={{ mb: 3 }}>
          <SyncConflictList
            conflicts={syncConflicts}
            loading={loading}
            error={null}
            onRestore={(p0) => void handleRestoreSyncConflict(p0)}
            onDismiss={(p0) => void handleDismissSyncConflict(p0)}
          />
          <TruncationNote shown={syncConflicts.length} total={totals.syncConflicts} />
        </Box>
      )}

      {/* Data decay (issue #352) — contacts whose info is due for
          re-verification. Only rendered when there is something to show,
          same "all-clear dashboard stays clean" rule as the blocks above. */}
      {dataDecayOverdue.length > 0 && (
        <Box sx={{ mb: 3 }}>
          <DataDecayOverdueList overdue={dataDecayOverdue} loading={loading} error={null} />
          <TruncationNote shown={dataDecayOverdue.length} total={totals.dataDecay} />
        </Box>
      )}

      <Box
        sx={{
          ...dashboardGridSx,
          gap: 2,
        }}
      >
        {/* Issue #173: Column 1 — Favorites (quick access). */}
        <Box>
          <Box sx={{ mb: 1.5, display: 'flex', alignItems: 'center', gap: 1 }}>
            <StarIcon color="primary" fontSize="small" />
            <Typography
              variant="subtitle1"
              component="h2"
              sx={{
                fontWeight: 500,
              }}
            >
              {t('dashboard.favorites')}
            </Typography>
            <IconButton
              size="small"
              onClick={(e) => setFavoritesInfoAnchor(e.currentTarget)}
              aria-label={t('common.infoAbout', { name: t('dashboard.favorites') })}
            >
              <InfoOutlinedIcon fontSize="small" />
            </IconButton>
          </Box>
          <Popover
            open={Boolean(favoritesInfoAnchor)}
            anchorEl={favoritesInfoAnchor}
            onClose={() => setFavoritesInfoAnchor(null)}
            anchorOrigin={{ vertical: 'bottom', horizontal: 'left' }}
          >
            <Box sx={{ p: 2, maxWidth: 320 }}>
              <Typography variant="body2">{t('dashboard.favoritesInfo')}</Typography>
            </Box>
          </Popover>

          {favoriteContacts.length === 0 ? (
            <Card>
              <CardContent sx={{ py: 2 }}>
                <Typography
                  variant="body2"
                  sx={{
                    color: 'text.secondary',
                  }}
                >
                  {t('dashboard.noFavorites')}
                </Typography>
              </CardContent>
            </Card>
          ) : (
            <Stack spacing={1.5}>
              {favoriteContacts.map((contact) => (
                <Box key={contact.ID} sx={quickAddWrapperSx}>
                  <Card
                    component={Link}
                    to={`/contacts/${contact.ID}`}
                    sx={{
                      // The card is an <a>; inside the wrapper Box it is no longer a
                      // flex item of the Stack, so it must be blocked explicitly.
                      display: 'block',
                      textDecoration: 'none',
                      '&:hover': {
                        borderColor: 'border.strong',
                        transform: 'translateY(-1px)',
                        transition: 'all 0.2s',
                      },
                    }}
                  >
                    <CardContent sx={{ py: 1.5 }}>
                      <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5 }}>
                        {/* #196: decorative -- the name is in the text beside it.
                          Without aria-hidden the initial doubles into the
                          card link's accessible name ("AAlice Johnson"). */}
                        <ContactAvatar
                          aria-hidden
                          photo={contact.photo_thumbnail}
                          firstname={contact.firstname}
                          lastname={contact.lastname}
                          seed={String(contact.ID)}
                          sx={{ width: 40, height: 40 }}
                        />
                        <Box sx={{ flexGrow: 1 }}>
                          {/* #2536: a contact's name is data, not UI copy — the
                            pseudo-locale pass would otherwise read it as a
                            hardcoded English string. */}
                          <Typography
                            variant="body2"
                            data-user-content
                            sx={{
                              fontWeight: 500,
                            }}
                          >
                            {getContactName(contact)}
                          </Typography>
                          {(circleNamesByUid.get(contact.uid || '') || []).length > 0 && (
                            <Box sx={{ mt: 0.5 }}>
                              {(circleNamesByUid.get(contact.uid || '') || [])
                                .slice(0, 2)
                                .map((circle, idx) => (
                                  <Chip
                                    // biome-ignore lint/suspicious/noArrayIndexKey: sliced lookup, no stable id
                                    key={idx}
                                    label={circle}
                                    size="small"
                                    variant="outlined"
                                    sx={{ mr: 0.5, height: 20, fontSize: '0.7rem' }}
                                  />
                                ))}
                            </Box>
                          )}
                        </Box>
                      </Box>
                    </CardContent>
                  </Card>
                  <QuickAddActivityButton
                    name={getContactName(contact)}
                    onClick={() => setActivityContactId(contact.ID)}
                  />
                </Box>
              ))}
            </Stack>
          )}
        </Box>

        {/* Column 2: Upcoming Birthdays */}
        <Box>
          <Box sx={{ mb: 1.5, display: 'flex', alignItems: 'center', gap: 1 }}>
            <CakeIcon color="primary" fontSize="small" />
            <Typography
              variant="subtitle1"
              component="h2"
              sx={{
                fontWeight: 500,
              }}
            >
              {t('dashboard.upcomingBirthdays')}
            </Typography>
            <IconButton
              size="small"
              onClick={(e) => setBirthdaysInfoAnchor(e.currentTarget)}
              aria-label={t('common.infoAbout', { name: t('dashboard.upcomingBirthdays') })}
            >
              <InfoOutlinedIcon fontSize="small" />
            </IconButton>
          </Box>
          <Popover
            open={Boolean(birthdaysInfoAnchor)}
            anchorEl={birthdaysInfoAnchor}
            onClose={() => setBirthdaysInfoAnchor(null)}
            anchorOrigin={{ vertical: 'bottom', horizontal: 'left' }}
          >
            <Box sx={{ p: 2, maxWidth: 320 }}>
              <Typography variant="body2">{t('dashboard.birthdaysInfo')}</Typography>
            </Box>
          </Popover>

          {birthdays.length === 0 ? (
            <Card>
              <CardContent sx={{ py: 2 }}>
                <Typography
                  variant="body2"
                  sx={{
                    color: 'text.secondary',
                  }}
                >
                  {t('dashboard.noBirthdays')}
                </Typography>
              </CardContent>
            </Card>
          ) : (
            <Stack spacing={1.5}>
              {birthdays.map((birthday, index) => {
                const today = isBirthdayToday(birthday.birthday);
                const isPet = birthday.type === 'pet' && Boolean(birthday.entity_id);

                return (
                  <Card
                    // biome-ignore lint/suspicious/noArrayIndexKey: contact_id may repeat across sections
                    key={`${birthday.type}-${isPet ? birthday.entity_id : birthday.contact_id}-${index}`}
                    component={Link}
                    to={
                      isPet ? `/entities/${birthday.entity_id}` : `/contacts/${birthday.contact_id}`
                    }
                    sx={{
                      textDecoration: 'none',
                      border: '1px solid',
                      borderColor: today ? 'success.main' : 'divider',
                      '&:hover': {
                        borderColor: 'border.strong',
                        transform: 'translateY(-1px)',
                        transition: 'all 0.2s',
                      },
                    }}
                  >
                    <CardContent sx={{ py: 1.5 }}>
                      <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5 }}>
                        {/* #196: decorative -- see the favorites Avatar above. */}
                        <ContactAvatar
                          aria-hidden
                          photo={birthday.photo_thumbnail}
                          name={birthday.name}
                          seed={isPet ? String(birthday.entity_id) : String(birthday.contact_id)}
                          sx={{ width: 40, height: 40 }}
                        />
                        <Box sx={{ flexGrow: 1, minWidth: 0 }}>
                          <Typography
                            variant="body2"
                            noWrap
                            title={birthday.name}
                            data-user-content
                            sx={{
                              fontWeight: 500,
                            }}
                          >
                            {birthday.name}
                          </Typography>
                          <Typography
                            variant="caption"
                            sx={{
                              color: 'text.secondary',
                            }}
                          >
                            <FormattedDate value={birthday.birthday}>
                              {formatBirthday(birthday.birthday)}
                            </FormattedDate>
                            {isPet && (
                              <>
                                {' · '}
                                <span>{t('dashboard.petBirthday')}</span>
                              </>
                            )}
                          </Typography>
                        </Box>
                      </Box>
                    </CardContent>
                  </Card>
                );
              })}
              <TruncationNote shown={birthdays.length} total={totals.birthdays} />
            </Stack>
          )}
        </Box>

        {/* Column 2: Upcoming Reminders */}
        <Box>
          <Box sx={{ mb: 1.5, display: 'flex', alignItems: 'center', gap: 1 }}>
            <NotificationsIcon color="primary" fontSize="small" />
            <Typography
              variant="subtitle1"
              component="h2"
              sx={{
                fontWeight: 500,
              }}
            >
              {t('dashboard.upcomingReminders')}
            </Typography>
            <IconButton
              size="small"
              onClick={(e) => setRemindersInfoAnchor(e.currentTarget)}
              aria-label={t('common.infoAbout', { name: t('dashboard.upcomingReminders') })}
            >
              <InfoOutlinedIcon fontSize="small" />
            </IconButton>
          </Box>
          <Popover
            open={Boolean(remindersInfoAnchor)}
            anchorEl={remindersInfoAnchor}
            onClose={() => setRemindersInfoAnchor(null)}
            anchorOrigin={{ vertical: 'bottom', horizontal: 'left' }}
          >
            <Box sx={{ p: 2, maxWidth: 320 }}>
              <Typography variant="body2">{t('dashboard.remindersInfo')}</Typography>
            </Box>
          </Popover>

          {upcomingReminders.length === 0 ? (
            <Card>
              <CardContent sx={{ py: 2 }}>
                <Typography
                  variant="body2"
                  sx={{
                    color: 'text.secondary',
                  }}
                >
                  {t('dashboard.noReminders')}
                </Typography>
              </CardContent>
            </Card>
          ) : (
            <ReminderGroups
              reminders={upcomingReminders}
              footer={<TruncationNote shown={upcomingReminders.length} total={totals.reminders} />}
              renderItem={(reminder) => {
                const overdue = isOverdue(reminder.remind_at);
                const title = reminderTitle(t, reminder);

                return (
                  <Card
                    key={reminder.ID}
                    sx={{
                      border: '1px solid',
                      borderColor: overdue ? 'warning.main' : 'divider',
                      cursor: 'pointer',
                      '&:hover': {
                        borderColor: 'border.strong',
                        transform: 'translateY(-1px)',
                        transition: 'all 0.2s',
                      },
                    }}
                    onClick={() => void navigate(`/contacts/${reminder.contact_id}`)}
                  >
                    <CardContent sx={{ py: 1.5 }}>
                      <Box sx={{ display: 'flex', alignItems: 'flex-start', gap: 1 }}>
                        <Box sx={{ flexGrow: 1 }}>
                          {/* The keyboard route into the contact (WCAG 2.1.1,
                              #4383). The Box keeps the name caption below. */}
                          <Box>
                            <Typography
                              variant="body2"
                              data-user-content
                              component={Link}
                              to={`/contacts/${reminder.contact_id}`}
                              // Without this the card navigates too, which also
                              // moves the current tab on Ctrl/Cmd+click.
                              onClick={(e) => e.stopPropagation()}
                              sx={{
                                fontWeight: 500,
                                color: 'inherit',
                                textDecoration: 'none',
                                '&:hover, &:focus-visible': { textDecoration: 'underline' },
                                display: 'inline-flex',
                                alignItems: 'center',
                                minHeight: 24,
                              }}
                            >
                              {title}
                            </Typography>
                          </Box>
                          {reminder.contact_name && (
                            <Typography
                              variant="caption"
                              data-user-content
                              sx={{
                                color: 'text.secondary',
                              }}
                            >
                              {reminder.contact_name}
                            </Typography>
                          )}
                          <Box
                            sx={{
                              mt: 0.75,
                              display: 'flex',
                              gap: 0.5,
                              flexWrap: 'wrap',
                              alignItems: 'center',
                            }}
                          >
                            <ReminderDueChip
                              remindAt={reminder.remind_at}
                              icon={overdue ? <WarningIcon fontSize="small" /> : undefined}
                              sx={{ height: 20, fontSize: '0.7rem' }}
                            />
                            {reminder.recurrence !== 'once' && (
                              <Chip
                                icon={<RepeatIcon fontSize="small" />}
                                label={t(`reminders.recurrence.${reminder.recurrence}`)}
                                size="small"
                                variant="outlined"
                                sx={{ height: 20, fontSize: '0.7rem' }}
                              />
                            )}
                            {reminder.by_mail && (
                              <Chip
                                icon={<EmailIcon fontSize="small" />}
                                label={t('reminders.email')}
                                size="small"
                                variant="outlined"
                                sx={{ height: 20, fontSize: '0.7rem' }}
                              />
                            )}
                          </Box>
                        </Box>
                        <Box sx={{ display: 'flex', gap: 0.5 }}>
                          <Tooltip title={t('reminders.skip')}>
                            <IconButton
                              size="small"
                              color="default"
                              onClick={(e) => {
                                e.stopPropagation();
                                void handleSkipReminder(reminder.ID);
                              }}
                              aria-label={t('reminders.skipNamed', {
                                title: itemLabel(title),
                              })}
                              sx={{
                                transition: 'transform 0.15s ease-in-out',
                                '&:hover': {
                                  transform: 'scale(1.15)',
                                },
                              }}
                            >
                              <SkipNextIcon fontSize="small" />
                            </IconButton>
                          </Tooltip>
                          <Tooltip title={t('reminders.complete')}>
                            <IconButton
                              size="small"
                              color="success"
                              onClick={(e) => {
                                e.stopPropagation();
                                void handleCompleteReminder(reminder.ID);
                              }}
                              aria-label={t('reminders.completeNamed', {
                                title: itemLabel(title),
                              })}
                              sx={{
                                transition:
                                  'transform 0.15s ease-in-out, box-shadow 0.15s ease-in-out',
                                '&:hover': {
                                  transform: 'scale(1.15)',
                                  boxShadow: (theme) =>
                                    `0 0 8px ${alpha(theme.palette.success.main, 0.5)}`,
                                },
                              }}
                            >
                              <CheckCircleIcon fontSize="small" />
                            </IconButton>
                          </Tooltip>
                        </Box>
                      </Box>
                    </CardContent>
                  </Card>
                );
              }}
            />
          )}
        </Box>

        {/* Column 3: Random Contacts (Stay in Touch) */}
        <Box>
          <Box sx={{ mb: 1.5, display: 'flex', alignItems: 'center', gap: 1 }}>
            <ShuffleIcon color="primary" fontSize="small" />
            <Typography
              variant="subtitle1"
              component="h2"
              sx={{
                fontWeight: 500,
              }}
            >
              {t('dashboard.randomContacts')}
            </Typography>
            <IconButton
              size="small"
              onClick={(e) => setStayInTouchInfoAnchor(e.currentTarget)}
              aria-label={t('common.infoAbout', { name: t('dashboard.randomContacts') })}
            >
              <InfoOutlinedIcon fontSize="small" />
            </IconButton>
          </Box>
          <Popover
            open={Boolean(stayInTouchInfoAnchor)}
            anchorEl={stayInTouchInfoAnchor}
            onClose={() => setStayInTouchInfoAnchor(null)}
            anchorOrigin={{ vertical: 'bottom', horizontal: 'left' }}
          >
            <Box sx={{ p: 2, maxWidth: 320 }}>
              <Typography variant="body2">{t('dashboard.stayInTouchInfo')}</Typography>
            </Box>
          </Popover>

          {randomContacts.length === 0 ? (
            <Card>
              <CardContent sx={{ py: 2 }}>
                <Typography
                  variant="body2"
                  sx={{
                    color: 'text.secondary',
                  }}
                >
                  {t('dashboard.noContacts')}
                </Typography>
              </CardContent>
            </Card>
          ) : (
            <Stack spacing={1.5}>
              {randomContacts.map((contact) => (
                <Box key={contact.ID} sx={quickAddWrapperSx}>
                  <Card
                    component={Link}
                    to={`/contacts/${contact.ID}`}
                    sx={{
                      // The card is an <a>; inside the wrapper Box it is no longer a
                      // flex item of the Stack, so it must be blocked explicitly.
                      display: 'block',
                      textDecoration: 'none',
                      '&:hover': {
                        borderColor: 'border.strong',
                        transform: 'translateY(-1px)',
                        transition: 'all 0.2s',
                      },
                    }}
                  >
                    <CardContent sx={{ py: 1.5 }}>
                      <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5 }}>
                        {/* #196: decorative -- see the favorites Avatar above. */}
                        <ContactAvatar
                          aria-hidden
                          photo={contact.photo_thumbnail}
                          firstname={contact.firstname}
                          lastname={contact.lastname}
                          seed={String(contact.ID)}
                          sx={{ width: 40, height: 40 }}
                        />
                        <Box sx={{ flexGrow: 1 }}>
                          <Typography
                            variant="body2"
                            data-user-content
                            sx={{
                              fontWeight: 500,
                            }}
                          >
                            {getContactName(contact)}
                          </Typography>
                          <StayInTouchReason relationship={contact.relationship} />
                          {(circleNamesByUid.get(contact.uid || '') || []).length > 0 && (
                            <Box sx={{ mt: 0.5 }}>
                              {(circleNamesByUid.get(contact.uid || '') || [])
                                .slice(0, 2)
                                .map((circle, idx) => (
                                  <Chip
                                    // biome-ignore lint/suspicious/noArrayIndexKey: sliced lookup, no stable id
                                    key={idx}
                                    label={circle}
                                    size="small"
                                    variant="outlined"
                                    sx={{ mr: 0.5, height: 20, fontSize: '0.7rem' }}
                                  />
                                ))}
                            </Box>
                          )}
                        </Box>
                      </Box>
                    </CardContent>
                  </Card>
                  <QuickAddActivityButton
                    name={getContactName(contact)}
                    onClick={() => setActivityContactId(contact.ID)}
                  />
                </Box>
              ))}
            </Stack>
          )}
        </Box>

        {/* Occasions widget (ADR 0024, issue #387): upcoming birthdays/
            anniversaries/life-events/active obligations, next 30 or 90 days. */}
        <UpcomingOccasionsWidget
          occasions={upcomingOccasions}
          loading={upcomingOccasionsLoading}
          error={upcomingOccasionsError}
          days={occasionsDays}
          onDaysChange={setOccasionsDays}
        />
      </Box>
      <AddActivityDialog
        open={activityContactId !== null}
        onClose={() => setActivityContactId(null)}
        onSave={handleSaveActivity}
        preselectedContactId={activityContactId ?? undefined}
      />
    </Box>
  );
}

export default DashboardPage;
