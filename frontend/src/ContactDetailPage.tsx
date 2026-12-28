import { mdiCalendarPlus, mdiNotePlusOutline } from '@mdi/js';
import AddIcon from '@mui/icons-material/Add';
import ArrowBackIcon from '@mui/icons-material/ArrowBack';
import ChevronLeftIcon from '@mui/icons-material/ChevronLeft';
import ChevronRightIcon from '@mui/icons-material/ChevronRight';
import ListIcon from '@mui/icons-material/List';
import NotificationsActiveIcon from '@mui/icons-material/NotificationsActive';
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  Divider,
  IconButton,
  SvgIcon,
  Typography,
  useMediaQuery,
  useTheme,
} from '@mui/material';
import MenuItem from '@mui/material/MenuItem';
import Select, { type SelectChangeEvent } from '@mui/material/Select';
import { type ReactNode, useCallback, useEffect, useId, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate, useParams } from 'react-router';
import type { CadencePolicy, CadencePolicyInput } from './api/cadencePolicies';
import { ApiError } from './api/client';
import {
  type CardAnniversary,
  type CardOrganization,
  type CardPersonalInfo,
  type CardTitle,
  type ContactRecordResponse,
  getContactDisplayName,
  getContactProfilePicture,
  nameComponentValue,
  newCardEntryID,
  uploadProfilePicture,
  upsertEntryPeriod,
  withDepartmentUnits,
} from './api/contacts';
import type { ConversationAgenda } from './api/conversationAgenda';
import type { DataDecayPolicy, DataDecayPolicyInput } from './api/dataDecayPolicies';
import { suggestContactAddresses } from './api/dataSuggestions';
import { isProjectedElementId } from './api/entities';
import { copyContactMarkdown, downloadContactMarkdown, exportContact } from './api/export';
import type { Gift, GiftInput, GiftStatus } from './api/gifts';
import { getImmichPeople } from './api/immich';
import type { LifeEvent } from './api/lifeEvents';
import { getNextcloudDir } from './api/nextcloud';
import type { OccasionObligation } from './api/occasionObligations';
import { getPaperlessDocuments } from './api/paperless';
import {
  GIFTS_TAB_SECTIONS,
  isGiftsTabCategory,
  OVERVIEW_TAB_SECTIONS,
  PREFERENCE_CLOTHING_SIZE,
  type Preference,
} from './api/preferences';
import { getOtherPartyId, type RelationshipEdgeInput } from './api/relationshipEdges';
import { deleteCompletion } from './api/reminders';
import { getSeafileDir, getSeafileLibraries } from './api/seafile';
import { APP_BAR_HEIGHT, APP_BAR_HEIGHT_VAR } from './appBarHeight';
import AddActivityDialog from './components/AddActivityDialog';
import AddNoteDialog from './components/AddNoteDialog';
import AmbientToggle from './components/AmbientToggle';
import AnniversaryDialog, {
  type AnniversaryFormData,
  anniversaryFromForm,
} from './components/AnniversaryDialog';
import AnniversaryList from './components/AnniversaryList';
import AttachmentsSection from './components/AttachmentsSection';
import CadenceDialog from './components/CadenceDialog';
import CadencePanel from './components/CadencePanel';
import ClothingSizesPanel from './components/ClothingSizesPanel';
import ConnectionsPanel from './components/ConnectionsPanel';
import ContactEntityLinksPanel from './components/ContactEntityLinksPanel';
import ContactFieldVisibilityDialog from './components/ContactFieldVisibilityDialog';
import ContactHeader from './components/ContactHeader';
import ContactHouseholds from './components/ContactHouseholds';
import ContactImageGallery from './components/ContactImageGallery';
import ContactInformation from './components/ContactInformation';
import ContactTimeline from './components/ContactTimeline';
import ConversationAgendaDialog, {
  type ConversationAgendaFormData,
} from './components/ConversationAgendaDialog';
import ConversationAgendaList from './components/ConversationAgendaList';
import DataDecayDialog from './components/DataDecayDialog';
import DataDecayPanel from './components/DataDecayPanel';
import EditTimelineItemDialog from './components/EditTimelineItemDialog';
import ExternalLinkPanel from './components/ExternalLinkPanel';
import FeedCreateDialog from './components/FeedCreateDialog';
import GiftDialog, { type GiftFormData } from './components/GiftDialog';
import GiftList from './components/GiftList';
import LifeEventDialog, { type LifeEventFormData } from './components/LifeEventDialog';
import LifeEventList from './components/LifeEventList';
import LifeEventSuggestions from './components/LifeEventSuggestions';
import { ContactDetailHeaderSkeleton, TimelineSkeleton } from './components/LoadingSkeletons';
import MarkDiscussedDialog from './components/MarkDiscussedDialog';
import MergeContactsDialog from './components/MergeContactsDialog';
import NotFoundState from './components/NotFoundState';
import OccasionObligationDialog, {
  type OccasionObligationFormData,
  toOccasionObligationInput,
} from './components/OccasionObligationDialog';
import OccasionObligationList from './components/OccasionObligationList';
import OrganizationDialog, { type OrganizationFormData } from './components/OrganizationDialog';
import { PanelTitleIdContext } from './components/PanelTitleIdContext';
import PersonalInfoDialog, { type PersonalInfoFormData } from './components/PersonalInfoDialog';
import PersonalInfoList from './components/PersonalInfoList';
import PreferenceDialog, {
  type PreferenceFormData,
  toPreferenceInput,
} from './components/PreferenceDialog';
import PreferenceList from './components/PreferenceList';
import ProfilePictureUploadDialog from './components/ProfilePictureUploadDialog';
import RecordConflictDialog from './components/RecordConflictDialog';
import RelationshipEdgeDialog from './components/RelationshipEdgeDialog';
import RelationshipEdgeList from './components/RelationshipEdgeList';
import ReminderDialog from './components/ReminderDialog';
import ReminderList from './components/ReminderList';
import ShareContactDialog from './components/ShareContactDialog';
import Surface from './components/Surface';
import TimelineExplorerDialog from './components/TimelineExplorerDialog';
import TitleDialog, { type TitleFormData } from './components/TitleDialog';
import WorkInformationDialog from './components/WorkInformationDialog';
import WorkList from './components/WorkList';
import { hiddenEmptyFields, renderedFieldSet } from './contactFieldDisplay';
import { CONTACT_FIELDS, type ContactFieldKey } from './contactFields';
import { useSnackbar } from './context/SnackbarContext';
import { useCadencePolicy } from './hooks/useCadencePolicy';
import { useContactDetailData, useContactDetailLoader } from './hooks/useContactDetailData';
import { useContactDialogs } from './hooks/useContactDialogs';
import { useContactEntityLinks } from './hooks/useContactEntityLinks';
import { useContactFieldEditing } from './hooks/useContactFieldEditing';
import { useContactFieldVisibility } from './hooks/useContactFieldVisibility';
import { useContactFileLinks } from './hooks/useContactFileLinks';
import { useContactImmichLink } from './hooks/useContactImmichLink';
import { useContactLifecycleActions } from './hooks/useContactLifecycleActions';
import { useContactMemberships } from './hooks/useContactMemberships';
import { useContactProfileEditing } from './hooks/useContactProfileEditing';
import { useConversationAgenda } from './hooks/useConversationAgenda';
import { useDataDecayPolicy } from './hooks/useDataDecayPolicy';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { useEditDialog } from './hooks/useEditDialog';
import { useExternalLinks } from './hooks/useExternalLinks';
import { useContactFieldValues, useFieldDefinitions } from './hooks/useFieldDefinitions';
import { useGifts } from './hooks/useGifts';
import { useLifeEvents } from './hooks/useLifeEvents';
import { useOccasionObligations } from './hooks/useOccasionObligations';
import { usePreferences } from './hooks/usePreferences';
import { useRelationshipEdges } from './hooks/useRelationshipEdges';
import { useReminderManagement } from './hooks/useReminderManagement';
import { useTimelineEditing } from './hooks/useTimelineEditing';
import { lifeEventPayloadFromForm, markGivenGiftInput } from './utils/contactDetailPayloads';
import { buildTimelineItems } from './utils/contactTimeline';
import { getErrorMessage, handleFetchError } from './utils/errorHandler';

/** Height of the sticky ContactJumpNav, added to the app bar's own scroll padding. */
const JUMP_NAV_HEIGHT_PX = 48;

// T31: the contact detail page is one scrollable page grouped into a handful
// of anchor sections instead of a growing tab strip. PanelCard is the visual
// unit (a titled, bordered card); SectionGroup is the anchor a jump-nav link
// scrolls to; ContactJumpNav is the sticky in-page menu that keeps "which
// section is this under" from becoming "scroll past everything else".
// T74 Level 2: twoColumn lays a section's PanelCards out 2-up at lg+ (the
// "people", "timeline" and "cadence" sections opt in below) via a grid
// inside the section, not masonry across the page -- so every section stays
// a full-width block and T31's anchor targets / scroll padding keep working
// unchanged. Sections that omit it (overview, gifts, external-links,
// attachments) stay exactly as they render today.
function SectionGroup({
  id,
  twoColumn,
  mb = 1,
  children,
}: {
  id: string;
  twoColumn?: boolean;
  // Issue #383: an escape hatch for a section whose OWN trailing content
  // (not the section it precedes) risks landing under the sticky
  // ContactJumpNav once a later section is scrolled to -- scrollMarginTop
  // below only protects a section when it is itself the scroll TARGET, not
  // when it's the one being scrolled past. See the "cadence" SectionGroup's
  // own call site for the concrete case that surfaced this (T45's a11y
  // test, target-size): the Reminders PanelCard's header button ended up
  // within the sticky nav's ~101px footprint once "gifts" (the next
  // section) was scrolled into its aligned position. Defaults to the
  // original 1 (8px) for every other section.
  mb?: number;
  children: ReactNode;
}) {
  return (
    // No scrollMarginTop here: the page-wide scroll-padding-top (set below,
    // on top of the app bar's global one) already clears the AppBar plus the
    // sticky jump nav for an anchor click and for focus/scrollIntoView alike.
    <Box
      component="section"
      id={id}
      sx={{
        mb,
        ...(twoColumn && {
          display: 'grid',
          // T88: minmax(0, ...) floor -- see the identical change/comment on
          // ContactInformation.tsx's own grid.
          gridTemplateColumns: { xs: '1fr', lg: 'repeat(2, minmax(0, 1fr))' },
          columnGap: 3,
          alignItems: 'start',
        }),
      }}
    >
      {children}
    </Box>
  );
}

function PanelCard({
  title,
  titleId: titleIdProp,
  actions,
  children,
  fullWidth,
}: {
  title: string;
  // Set when an `actions` control describes itself by the title; children
  // read it from PanelTitleIdContext either way.
  titleId?: string;
  actions?: ReactNode;
  children: ReactNode;
  // T74: for a card that needs the section's full width even inside a
  // twoColumn SectionGroup (a graph, the merged timeline) -- a no-op unless
  // the parent SectionGroup is actually a grid.
  fullWidth?: boolean;
}) {
  const generatedTitleId = useId();
  const titleId = titleIdProp ?? generatedTitleId;
  return (
    <Card sx={{ mb: 2, ...(fullWidth && { gridColumn: { lg: '1 / -1' } }) }}>
      <CardContent sx={{ py: 2 }}>
        <Box
          sx={{
            display: 'flex',
            justifyContent: 'space-between',
            alignItems: 'center',
            gap: 1,
            flexWrap: 'wrap',
            mb: 1,
          }}
        >
          <Typography id={titleId} variant="subtitle1" component="h2" sx={{ fontWeight: 600 }}>
            {title}
          </Typography>
          {actions}
        </Box>
        <Divider sx={{ mb: 1.5 }} />
        <PanelTitleIdContext.Provider value={titleId}>{children}</PanelTitleIdContext.Provider>
      </CardContent>
    </Card>
  );
}

// Issue #3165: a jump-nav entry may carry the number of items in its section.
// Only sections whose complete list the page already holds pass one (no
// request is made for a count); 0 and undefined both show the bare label, so a
// count is accurate or absent.
type JumpNavSection = { id: string; label: string; count?: number };

function ContactJumpNav({
  ariaLabel,
  sections,
}: {
  ariaLabel: string;
  sections: JumpNavSection[];
}) {
  const { t } = useTranslation();
  const theme = useTheme();
  const labelOf = (s: JumpNavSection) =>
    s.count ? t('contactDetail.section.withCount', { label: s.label, count: s.count }) : s.label;
  const isNarrow = useMediaQuery(theme.breakpoints.down('md'));
  const pendingFocusRef = useRef<HTMLElement | null>(null);

  // WCAG 2.3.3: no animated scroll for people who ask for reduced motion.
  const reduceMotion = useMediaQuery('(prefers-reduced-motion: reduce)');

  const handleSelectChange = (event: SelectChangeEvent<string>) => {
    const section = document.getElementById(event.target.value);
    section?.scrollIntoView({ behavior: reduceMotion ? 'auto' : 'smooth' });
    // #2682: scrolling alone leaves keyboard focus up in the select, so the
    // next Tab lands at the top of the page. Remember the section; the focus
    // move happens once the menu has closed (handleMenuExited), because closing
    // the menu hands focus back to the select and would otherwise undo it.
    pendingFocusRef.current = section;
  };

  // Move focus to the chosen section's heading (the wide-screen anchor links get
  // this from the browser). preventScroll: the scroll above already positions it.
  const handleMenuExited = () => {
    const target =
      pendingFocusRef.current?.querySelector<HTMLElement>('h2') ?? pendingFocusRef.current;
    pendingFocusRef.current = null;
    target?.setAttribute('tabindex', '-1');
    target?.focus({ preventScroll: true });
  };

  if (isNarrow) {
    return (
      <Surface
        component="nav"
        aria-label={ariaLabel}
        sx={{
          position: 'sticky',
          top: APP_BAR_HEIGHT,
          zIndex: 10,
          px: 1,
          py: 0.5,
          mb: 2,
        }}
      >
        <Select
          fullWidth
          size="small"
          value=""
          displayEmpty
          onChange={handleSelectChange}
          MenuProps={{ slotProps: { transition: { onExited: handleMenuExited } } }}
          sx={{ '& .MuiSelect-select': { py: 0.75 } }}
          renderValue={() => ariaLabel}
          // The `nav`'s aria-label above names the landmark, not this
          // control -- axe's aria-input-field-name rule (issue #259) checks
          // the combobox itself, which MUI otherwise renders with no
          // accessible name of its own.
          inputProps={{ 'aria-label': ariaLabel }}
        >
          {sections.map((s) => (
            <MenuItem key={s.id} value={s.id}>
              {labelOf(s)}
            </MenuItem>
          ))}
        </Select>
      </Surface>
    );
  }

  return (
    <Surface
      component="nav"
      aria-label={ariaLabel}
      sx={{
        position: 'sticky',
        top: APP_BAR_HEIGHT,
        zIndex: 10,
        px: 0.5,
        mb: 2,
      }}
    >
      <JumpNavStrip reduceMotion={reduceMotion}>
        {sections.map((s) => (
          <Button
            key={s.id}
            component="a"
            href={`#${s.id}`}
            size="small"
            color="inherit"
            // Issue #1782: flexShrink 0 -- the default shrink squeezed the
            // nowrap labels into each other instead of scrolling the strip.
            sx={{ whiteSpace: 'nowrap', textTransform: 'none', flexShrink: 0 }}
          >
            {labelOf(s)}
          </Button>
        ))}
      </JumpNavStrip>
    </Surface>
  );
}

// The theme's focus ring is a 3px outline offset by 2px; the strip pads by
// that much so its scroll clipping never cuts the ring off.
const JUMP_NAV_FOCUS_ROOM_PX = 5;

// #4386: the wide jump nav's links scroll sideways with the scrollbar hidden,
// between two arrow buttons that appear only when the links overflow. The
// buttons are a mouse affordance, hidden from keyboard and screen readers as in
// MUI's scrollable Tabs: Tab already reaches every link and scrolls it in view.
function JumpNavStrip({ reduceMotion, children }: { reduceMotion: boolean; children: ReactNode }) {
  const outerRef = useRef<HTMLDivElement>(null);
  const scrollerRef = useRef<HTMLDivElement>(null);
  const [edges, setEdges] = useState({ overflow: false, atStart: true, atEnd: true });

  const measure = useCallback(() => {
    const outer = outerRef.current;
    const scroller = scrollerRef.current;
    if (!outer || !scroller) return;
    const next = {
      // Against the whole strip, not the scroller: the buttons narrow the
      // scroller, which would otherwise keep them shown once they appeared.
      overflow: scroller.scrollWidth > outer.clientWidth + 1,
      atStart: scroller.scrollLeft <= 1,
      atEnd: scroller.scrollLeft + scroller.clientWidth >= scroller.scrollWidth - 1,
    };
    setEdges((prev) =>
      prev.overflow === next.overflow && prev.atStart === next.atStart && prev.atEnd === next.atEnd
        ? prev
        : next,
    );
  }, []);

  // Every render, because a late-arriving section or count changes the width of
  // the links without resizing anything observed below.
  useEffect(measure);

  useEffect(() => {
    const scroller = scrollerRef.current;
    if (!scroller || typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(measure);
    observer.observe(scroller);
    return () => observer.disconnect();
  }, [measure]);

  const scrollByPage = (direction: -1 | 1) => {
    const scroller = scrollerRef.current;
    scroller?.scrollBy({
      left: direction * scroller.clientWidth,
      behavior: reduceMotion ? 'auto' : 'smooth',
    });
  };

  const arrow = (direction: -1 | 1, testId: string, disabled: boolean, icon: ReactNode) => (
    <IconButton
      size="small"
      aria-hidden
      tabIndex={-1}
      data-testid={testId}
      disabled={disabled}
      onClick={() => scrollByPage(direction)}
    >
      {icon}
    </IconButton>
  );

  return (
    <Box ref={outerRef} sx={{ display: 'flex', alignItems: 'center' }}>
      {edges.overflow &&
        arrow(-1, 'jump-nav-previous', edges.atStart, <ChevronLeftIcon fontSize="small" />)}
      <Box
        ref={scrollerRef}
        onScroll={measure}
        sx={{
          display: 'flex',
          flex: 1,
          minWidth: 0,
          gap: 0.5,
          overflowX: 'auto',
          p: `${JUMP_NAV_FOCUS_ROOM_PX}px`,
          scrollPaddingInline: `${JUMP_NAV_FOCUS_ROOM_PX}px`,
          scrollbarWidth: 'none',
          '&::-webkit-scrollbar': { display: 'none' },
        }}
      >
        {children}
      </Box>
      {edges.overflow &&
        arrow(1, 'jump-nav-next', edges.atEnd, <ChevronRightIcon fontSize="small" />)}
    </Box>
  );
}

// #1783: below `sm` the Timeline header's three buttons collapse to icon-only
// (their text label is hidden, the aria-label keeps the accessible name) so
// they stay on one row instead of wrapping to two lines at 390px.
const timelineActionButtonSx = {
  minWidth: { xs: 44, sm: 64 },
  minHeight: { xs: 44, sm: 'auto' },
  '& .MuiButton-startIcon': { ml: { xs: 0, sm: '-4px' }, mr: { xs: 0, sm: '8px' } },
};

export default function ContactDetailPage() {
  const { t } = useTranslation();
  // Two "Add Preference" buttons (Preferences panel, gift preferences);
  // each is described by its own heading (#2920 repeated-name check).
  const preferencesTitleId = useId();
  const giftPreferencesHeadingId = useId();
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const { showError, showSuccess, showInfo } = useSnackbar();

  const {
    record,
    setRecord,
    selfContactUid,
    setSelfContactUid,
    profilePic,
    setProfilePic,
    setLoading,
    loading,
    notes,
    activities,
    completions,
    enabledFields: accountEnabledFields,
    timelineRevision,
    applyCore,
    refreshNotesAndActivities,
    reloadRecord,
    reloadRecordAndPhoto,
  } = useContactDetailData(id);

  // Issue #1997: per-contact field visibility. The server resolves per-contact
  // override > account default > built-in default; until it answers (or if it
  // fails) the account default this page already has is used. Hide-empty then
  // suppresses enabled fields with no value in this detail view, while the
  // "Add a field" menu keeps them reachable (`revealedFields`). Cosmetic only.
  const fieldVisibility = useContactFieldVisibility(record?.id);
  // A reveal belongs to one contact: it is stored with that contact's id, so
  // navigating to another contact starts with nothing revealed.
  const [revealed, setRevealed] = useState<{ id?: number; keys: Set<ContactFieldKey> }>({
    keys: new Set(),
  });
  const revealedFields = useMemo(
    () => (revealed.id === record?.id ? revealed.keys : new Set<ContactFieldKey>()),
    [revealed, record?.id],
  );
  const revealField = (key: ContactFieldKey) =>
    setRevealed({ id: record?.id, keys: new Set(revealedFields).add(key) });
  const [fieldVisibilityOpen, setFieldVisibilityOpen] = useState(false);
  const resolvedEnabledFields = useMemo(() => {
    const resolved = fieldVisibility.visibility?.resolved;
    if (!resolved) return accountEnabledFields;
    return new Set(CONTACT_FIELDS.map((f) => f.key).filter((key) => resolved.fields[key]));
  }, [fieldVisibility.visibility, accountEnabledFields]);
  const hideEmptyMode = fieldVisibility.visibility?.resolved.hide_empty ?? false;
  const fieldDisplayInput = useMemo(
    () =>
      record
        ? {
            card: record.card,
            crm: record.crm,
            gender: record.gender,
            enabled: resolvedEnabledFields,
            hideEmpty: hideEmptyMode,
            revealed: revealedFields,
          }
        : null,
    [record, resolvedEnabledFields, hideEmptyMode, revealedFields],
  );
  const enabledFields = useMemo(
    () =>
      fieldDisplayInput
        ? renderedFieldSet(fieldDisplayInput, resolvedEnabledFields)
        : resolvedEnabledFields,
    [fieldDisplayInput, resolvedEnabledFields],
  );
  const hiddenEmptyKeys = useMemo(
    () => (fieldDisplayInput ? hiddenEmptyFields(fieldDisplayInput) : []),
    [fieldDisplayInput],
  );

  const [loadError, setLoadError] = useState<unknown>(null);
  const isMe = !!record && !!selfContactUid && record.uid === selfContactUid;
  // Issue #2901: this page and the NotFoundState child both set the title. When
  // the record is missing, pass the SAME not-found title here; otherwise a
  // later effect (the parent runs after the child, and re-runs on a language
  // change) clobbers it with "Contacts" while the not-found state is on screen.
  const settledNotFound =
    !record &&
    !loading &&
    (!loadError || (loadError instanceof ApiError && loadError.status === 404));
  useDocumentTitle(
    record
      ? getContactDisplayName(record)
      : settledNotFound
        ? t('contactDetail.notFound')
        : t('nav.contacts'),
  );
  const firstname = record ? nameComponentValue(record.card?.name?.components, 'given') || '' : '';
  const lastname = record ? nameComponentValue(record.card?.name?.components, 'surname') || '' : '';
  const contactName = `${firstname}${lastname ? ` ${lastname}` : ''}`;

  // T78: the timeline explorer dialog.
  const [loadAttempt, setLoadAttempt] = useState(0);
  const [timelineExplorerOpen, setTimelineExplorerOpen] = useState(false);
  const [profilePictureDialogOpen, setProfilePictureDialogOpen] = useState(false);
  // Contact merge dialog state (ticket N1)
  const [mergeDialogOpen, setMergeDialogOpen] = useState(false);
  // Contact share dialog state (ticket P1)
  const [shareDialogOpen, setShareDialogOpen] = useState(false);
  const [feedDialogOpen, setFeedDialogOpen] = useState(false);

  // Circle/Tag membership (T4 — real entities instead of flat strings)
  const {
    allCircles,
    allTags,
    contactCircles,
    contactTags,
    refreshCircles,
    refreshTags,
    handleCircleAdd,
    handleCircleRemove,
    handleTagAdd,
    handleTagRemove,
  } = useContactMemberships(record?.uid, { showError });

  const {
    noteDialogOpen,
    activityDialogOpen,
    setNoteDialogOpen,
    setActivityDialogOpen,
    handleSaveNote,
    handleSaveActivity,
  } = useContactDialogs(id, refreshNotesAndActivities, { showError });

  // ADR 0008: a save or delete answered with 412 means the record changed elsewhere
  // since this page loaded it. Per ADR 0010 nothing is merged -- the user
  // reloads the latest version or keeps their edit open to copy from.
  const [conflictOpen, setConflictOpen] = useState(false);
  const handleConflict = () => setConflictOpen(true);

  const {
    editingTimelineItem,
    editTimelineValues,
    allContacts,
    handleStartEditTimelineItem,
    handleCancelEditTimelineItem,
    handleUpdateNote,
    handleUpdateActivity,
    handleDeleteNote,
    handleDeleteActivity,
    setEditTimelineValues,
    endDateError: activityEndDateError,
  } = useTimelineEditing(
    record?.id,
    refreshNotesAndActivities,
    { showError },
    handleConflict,
    contactName,
  );

  const {
    reminders,
    reminderDialogOpen,
    editingReminder,
    refreshReminders,
    handleSaveReminder,
    handleCompleteReminder,
    handleEditReminder,
    handleDeleteReminder,
    handleAddReminder,
    setReminderDialogOpen,
    setEditingReminder,
  } = useReminderManagement(id, { showError }, handleConflict);

  // Pre-filled reminder values (used by Stay in Touch)
  const [reminderInitialValues, setReminderInitialValues] = useState<
    | {
        message?: string;
        recurrence?: 'once' | 'weekly' | 'monthly' | 'quarterly' | 'six-months' | 'yearly';
      }
    | undefined
  >(undefined);

  const {
    confirmedEdges,
    suggestedEdges,
    hasMore: relationshipEdgesHasMore,
    contactsByUid,
    relationshipDialogOpen,
    editingEdge,
    refreshRelationshipEdges,
    handleSaveRelationshipEdge,
    handleEditRelationshipEdge,
    handleDeleteRelationshipEdge,
    handleAcceptSuggestion,
    handleRejectSuggestion,
    handleAddRelationshipEdge,
    setRelationshipDialogOpen,
    setEditingEdge,
  } = useRelationshipEdges(record?.uid, { showError });

  const {
    events: lifeEvents,
    contactsByUid: lifeEventsContactsByUid,
    refresh: refreshLifeEvents,
    handleCreate: handleCreateLifeEvent,
    handleUpdate: handleUpdateLifeEvent,
    handleDelete: handleDeleteLifeEvent,
  } = useLifeEvents(record?.uid, handleConflict);

  const {
    preferences,
    handleSave: handleSavePreference,
    handleDelete: handleDeletePreference,
  } = usePreferences(record?.uid, { showError });

  // 167: creation-time trigger for the address-suggestion engine. After a
  // relationship link is saved, a quick scan may surface addresses the other
  // party's record implies (a spouse/roommate linked whose address was entered
  // separately). Best-effort: nudge the user toward the Data-page review
  // surface; a failing scan must never break the save flow.
  const handleRelationshipSaved = async (input: RelationshipEdgeInput) => {
    await handleSaveRelationshipEdge(input);
    try {
      const result = await suggestContactAddresses();
      if ((result.suggestions?.length ?? 0) > 0) {
        showInfo(t('relationships.addressSuggestionsAvailable'));
      }
    } catch {
      // Best-effort nudge only.
    }
  };

  const {
    policy: cadencePolicy,
    loading: cadenceLoading,
    handleSave: handleSaveCadence,
    handleDelete: handleDeleteCadence,
    refresh: refreshCadence,
  } = useCadencePolicy(record?.uid, { showError });
  const cadenceDialog = useEditDialog<CadencePolicy>();

  const handleSaveCadenceSubmit = async (input: CadencePolicyInput) => {
    if (!record?.uid) return;
    await handleSaveCadence(input);
  };

  // Issue #1735: toggling crm.ambient is a full-record save that carries the
  // rest of crm unchanged (handleUpdateCard spreads record.crm). The cadence
  // health is server-derived, so refetch it afterwards.
  const handleAmbientChange = async (next: boolean) => {
    try {
      await fieldEditing.handleUpdateCard({}, { ambient: next });
    } catch {
      return; // handleUpdateCard already reported the failure
    }
    await refreshCadence();
  };

  const handleCadenceDelete = async (_id: string) => {
    if (!window.confirm(t('cadence.confirmDelete'))) return;
    await handleDeleteCadence();
  };

  // Data decay (issue #352): periodic reminders to re-verify this contact's
  // stored info is still accurate -- distinct from cadence above (staying in
  // touch vs. the freshness of the facts themselves).
  const {
    policy: dataDecayPolicy,
    loading: dataDecayLoading,
    handleSave: handleSaveDataDecay,
    handleDelete: handleDeleteDataDecay,
    handleVerify: handleVerifyDataDecay,
  } = useDataDecayPolicy(record?.uid, { showError });

  const [dataDecayDialogOpen, setDataDecayDialogOpen] = useState(false);
  const [editingDataDecay, setEditingDataDecay] = useState<DataDecayPolicy | null>(null);

  const handleAddDataDecay = () => {
    setEditingDataDecay(null);
    setDataDecayDialogOpen(true);
  };

  const handleEditDataDecay = (policy: DataDecayPolicy) => {
    setEditingDataDecay(policy);
    setDataDecayDialogOpen(true);
  };

  const handleSaveDataDecaySubmit = async (input: DataDecayPolicyInput) => {
    if (!record?.uid) return;
    await handleSaveDataDecay(input);
  };

  const handleDataDecayDelete = async (_id: string) => {
    if (!window.confirm(t('dataDecay.confirmDelete'))) return;
    await handleDeleteDataDecay();
  };

  // Conversation agenda (T21): contextual memory for this contact, resolved by
  // marking items discussed — never date-scheduled.
  const {
    items: agendaItems,
    refresh: refreshAgenda,
    handleCreate: handleCreateAgenda,
    handleUpdate: handleUpdateAgenda,
    handleDiscuss: handleDiscussAgenda,
    handleDelete: handleDeleteAgenda,
  } = useConversationAgenda(record?.uid);
  const agendaEditDialog = useEditDialog<ConversationAgenda>();
  const agendaDiscussDialog = useEditDialog<ConversationAgenda>();

  const handleAddAgendaItem = async (content: string) => {
    if (!record?.uid) return;
    await handleCreateAgenda({ entity_id: record.uid, content });
  };

  const handleSaveAgendaItem = async (data: ConversationAgendaFormData) => {
    const item = agendaEditDialog.editing;
    if (!record?.uid || !item) return;
    await handleUpdateAgenda(item.id, { entity_id: record.uid, ...data });
  };

  const handleConfirmDiscussAgendaItem = async (activityId?: number) => {
    const item = agendaDiscussDialog.editing;
    if (!item) return;
    await handleDiscussAgenda(item.id, activityId);
  };

  // Gifts (T20b): "what did I give them last year?" — inline idea capture,
  // one-click mark-given, and a full edit dialog for the details.
  const {
    items: gifts,
    hasMore: giftsHasMore,
    refresh: refreshGifts,
    handleCreate: handleCreateGift,
    handleUpdate: handleUpdateGift,
    handleDelete: handleDeleteGift,
  } = useGifts(record?.uid);
  const giftDialog = useEditDialog<Gift>();
  // What a brand-new gift starts as (T46): the section whose "Add with
  // details" was clicked pre-seeds the dialog, so recording something already
  // given/received costs no dropdown change. Irrelevant while editing.
  const [giftDialogInitialStatus, setGiftDialogInitialStatus] = useState<GiftStatus>('idea');

  const handleAddGiftItem = async (description: string, status: GiftStatus) => {
    if (!record?.uid) return;
    await handleCreateGift({ entity_id: record.uid, description, status });
  };

  // The full-form entry point (T35 + T46): the same dialog as edit, with no
  // gift behind it, pre-seeded with the status of the section it was opened
  // from.
  const handleAddFullGift = (status: GiftStatus) => {
    setGiftDialogInitialStatus(status);
    giftDialog.openCreate();
  };

  const handleMarkGivenGift = async (gift: Gift) => {
    if (!record?.uid) return;
    try {
      await handleUpdateGift(gift.id, markGivenGiftInput(gift, record.uid));
    } catch {
      showError(t('gifts.validation.saveFailed'));
    }
  };

  const handleSaveGift = async (data: GiftFormData) => {
    if (!record?.uid) return;
    const input: GiftInput = { entity_id: record.uid, ...data };
    if (giftDialog.editing) {
      await handleUpdateGift(giftDialog.editing.id, input);
    } else {
      await handleCreateGift(input);
    }
  };

  // Occasions (ADR 0024, issue #387): the standing card/gift/invite
  // obligation registry. Delete's own confirm() lives inside
  // OccasionObligationList, so its delete is a direct passthrough.
  const {
    obligations: occasionObligations,
    hasMore: occasionObligationsHasMore,
    handleSave: handleSaveOccasionObligation,
    handleDelete: handleDeleteOccasionObligation,
  } = useOccasionObligations(record?.uid, { showError });
  const occasionDialog = useEditDialog<OccasionObligation>();

  const handleSaveOccasionObligationSubmit = async (data: OccasionObligationFormData) => {
    if (!record?.uid) return;
    await handleSaveOccasionObligation(
      occasionDialog.editing,
      toOccasionObligationInput(record.uid, data),
    );
  };

  // External links substrate (T14): this contact's ExternalIdentities and
  // ExternalActivities (enrichment events that land on the timeline).
  const {
    identities: externalIdentities,
    identitiesHasMore: externalIdentitiesHasMore,
    activities: externalActivities,
    loading: externalLinksLoading,
    refresh: refreshExternalLinks,
  } = useExternalLinks(record?.uid);

  // Immich (T15/T16) and the file-sharing integrations (P2a/P2b/P2c).
  const immich = useContactImmichLink(record?.uid, refreshExternalLinks);
  const fileLinks = useContactFileLinks(record?.uid, refreshExternalLinks);

  // T31's sticky ContactJumpNav sits above every SectionGroup at zIndex 10.
  // The theme's global scroll-padding-top already clears the fixed AppBar
  // (#3210); this page adds the jump nav's own height on top of it. A single
  // scroll-padding-top on the scrolling root applies to every scroll-into-view
  // of any descendant -- an anchor click, keyboard focus, or Playwright's
  // auto-scroll before a click -- so none lands under the nav. Scoped to this
  // page via mount/unmount since no other page has a sticky in-page nav.
  useEffect(() => {
    const root = document.documentElement;
    const previous = root.style.scrollPaddingTop;
    root.style.scrollPaddingTop = `calc(var(${APP_BAR_HEIGHT_VAR}) + ${JUMP_NAV_HEIGHT_PX}px)`;
    return () => {
      root.style.scrollPaddingTop = previous;
    };
  }, []);

  // Issue #2301 (ADR 0043): this contact's entity links. A write to one can
  // change what the record projects (ORG/ADR), so the record is reloaded after.
  const entityLinks = useContactEntityLinks(record?.id, { onRecordChanged: reloadRecord });

  // Issue #3165: the photo gallery and attachments list own their fetches; they
  // report their (unpaginated) item counts up for the jump nav.
  const [photoCount, setPhotoCount] = useState<number | undefined>();
  const [attachmentCount, setAttachmentCount] = useState<number | undefined>();

  // Custom field definitions (user-wide) + this contact's values (T7). Only
  // contact-targeted definitions belong on a contact: organisation/place/pet
  // ones are edited on their entity's page.
  const { definitions: allFieldDefinitions, refresh: refreshFieldDefinitions } =
    useFieldDefinitions();
  // The hook has no mount effect of its own; without this the page never
  // fetches definitions and custom fields silently never render (#2447).
  // Remounting (e.g. returning from Settings after editing definitions)
  // refetches, so edits made there show up here.
  useEffect(() => {
    void refreshFieldDefinitions();
  }, [refreshFieldDefinitions]);
  const fieldDefinitions = useMemo(
    () => allFieldDefinitions.filter((d) => (d.target ?? 'contact') === 'contact'),
    [allFieldDefinitions],
  );
  const {
    valuesByDefinition: fieldValuesByDefinition,
    loaded: fieldValuesLoaded,
    error: fieldValuesError,
    refresh: refreshFieldValues,
    save: saveFieldValues,
  } = useContactFieldValues(record?.id, { showError });

  const handleSaveFieldValue = async (definitionId: string, value: unknown) => {
    if (!record) return;
    await saveFieldValues(definitionId, value);
  };

  // Overview-tab preferences, and a second dialog instance for the
  // gift-shopping-relevant ones (jewelry/flowers/color/fragrance/cause/
  // gift-avoid) in the Gifts section, scoped via `sections` so it can't
  // create a food/media/hobby preference that would then only show up in the
  // Overview panel instead.
  const preferenceDialog = useEditDialog<Preference>();
  const giftPreferenceDialog = useEditDialog<Preference>();

  const handleSavePreferenceSubmit = async (data: PreferenceFormData) => {
    if (!record?.uid) return;
    await handleSavePreference(preferenceDialog.editing, toPreferenceInput(record.uid, data));
  };

  const handleSaveGiftPreferenceSubmit = async (data: PreferenceFormData) => {
    if (!record?.uid) return;
    await handleSavePreference(giftPreferenceDialog.editing, toPreferenceInput(record.uid, data));
  };

  const handlePreferenceDelete = async (prefId: string) => {
    if (!window.confirm(t('preference.deleteMessage'))) return;
    await handleDeletePreference(prefId);
  };

  // Clothing sizes are clothing_size preferences surfaced in the Gifts tab
  // (where you check sizes before buying) rather than the preference dialog.
  // `key` holds a free-solo clothing type (shirt, ring, ...), not a
  // disposition — sizing is a fact, not a taste.
  const handleAddClothingSize = async (key: string, value: string) => {
    if (!record?.uid) return;
    await handleSavePreference(
      null,
      toPreferenceInput(record.uid, {
        category: PREFERENCE_CLOTHING_SIZE,
        key: key || undefined,
        value,
        sensitivity: 'normal',
      }),
    );
  };

  const handleEditClothingSize = async (pref: Preference, key: string, value: string) => {
    if (!record?.uid) return;
    await handleSavePreference(
      pref,
      toPreferenceInput(record.uid, {
        category: pref.category,
        key: key || undefined,
        value,
        notes: pref.notes,
        sensitivity: pref.sensitivity,
      }),
    );
  };

  // Issue #1729: skills/interests, work and non-birth anniversaries live in
  // their own contact-page sections with add/edit dialogs instead of inside
  // the General Information edit form.
  const personalInfoDialog = useEditDialog<CardPersonalInfo>();
  const organizationDialog = useEditDialog<CardOrganization>();
  const titleDialog = useEditDialog<CardTitle>();
  const anniversaryDialog = useEditDialog<CardAnniversary>();
  const [workInformationDialogOpen, setWorkInformationDialogOpen] = useState(false);

  const lifeEventDialog = useEditDialog<LifeEvent>();
  const editingLifeEvent = lifeEventDialog.editing;

  // Memoized, not an inline object literal at the JSX call site: LifeEventDialog's
  // own reset effect keys off `initial`'s *reference* (dep array `[open,
  // initial]`), so an inline literal -- a new object on literally every
  // ContactDetailPage render, whether or not editingLifeEvent itself changed
  // -- re-fires that effect on any unrelated re-render while the dialog is
  // open, silently reverting whatever the user had just changed (e.g.
  // re-filing a life event's category) back to the original values. Keying
  // this on editingLifeEvent keeps the reference stable across renders that
  // don't touch it. Confirmed live: without this, selecting a new category
  // in the edit dialog visibly reverted to the original category/type
  // moments later.
  const lifeEventDialogInitial = useMemo(
    () =>
      editingLifeEvent
        ? {
            type: editingLifeEvent.type,
            category: editingLifeEvent.category,
            date: editingLifeEvent.date,
            endDate: editingLifeEvent.end_date,
            description: editingLifeEvent.description,
            relatedEntityIds: editingLifeEvent.related_entity_ids,
            remind: editingLifeEvent.remind,
          }
        : undefined,
    [editingLifeEvent],
  );

  const handleSaveLifeEvent = async (data: LifeEventFormData) => {
    if (!record?.uid) return;
    const payload = lifeEventPayloadFromForm(record.uid, data);
    if (editingLifeEvent) {
      await handleUpdateLifeEvent(editingLifeEvent.id, payload, editingLifeEvent.revision);
    } else {
      await handleCreateLifeEvent({ ...payload, source: 'user' });
    }
    // A married event is mirrored onto the card's wedding anniversary by the
    // backend (services/wedding_sync.go); reload so the anniversary shows.
    if (data.type === 'married' || editingLifeEvent?.type === 'married') {
      await reloadRecord();
    }
  };

  const handleLifeEventDelete = async (eventId: string) => {
    if (!window.confirm(t('lifeEvent.confirmDelete'))) return;
    const event = lifeEvents.find((e) => e.id === eventId);
    await handleDeleteLifeEvent(eventId);
    if (event?.type === 'married') {
      await reloadRecord();
    }
  };

  const editingEdgeOtherParty = useMemo(() => {
    if (!editingEdge || !record) return undefined;
    return contactsByUid.get(getOtherPartyId(editingEdge, record.uid));
  }, [editingEdge, record, contactsByUid]);

  const refreshImmichSummary = immich.refreshSummary;
  // Second load batch: every per-contact hook's refresh, given the freshly
  // fetched record. Memoized on the refreshers so its identity -- the
  // loader's re-run trigger -- only changes when one of them does.
  const loadDependents = useCallback(
    (rec: ContactRecordResponse) =>
      Promise.all([
        refreshReminders(),
        refreshRelationshipEdges(rec.uid),
        refreshLifeEvents(rec.uid),
        refreshAgenda(rec.uid),
        refreshGifts(rec.uid),
        refreshFieldValues(rec.id),
        refreshExternalLinks(rec.uid),
        refreshImmichSummary(rec.uid),
      ]),
    [
      refreshReminders,
      refreshRelationshipEdges,
      refreshLifeEvents,
      refreshAgenda,
      refreshGifts,
      refreshFieldValues,
      refreshExternalLinks,
      refreshImmichSummary,
    ],
  );

  useContactDetailLoader(id, {
    applyCore,
    setProfilePic,
    setLoading,
    loadDependents,
    onAuxFetchFailed: () => showError(t('contactDetail.timelineLoadError')),
    onLoadError: setLoadError,
    attempt: loadAttempt,
  });

  const timelineItems = buildTimelineItems({
    notes,
    activities,
    completions,
    lifeEvents,
    externalActivities,
    gifts,
  });

  const handleDeleteCompletion = async (completionId: number) => {
    if (!window.confirm(t('timeline.deleteCompletionConfirm'))) {
      return;
    }
    try {
      await deleteCompletion(completionId);
      await refreshNotesAndActivities();
    } catch (err) {
      handleFetchError(err, 'deleting completion');
    }
  };

  const fieldEditing = useContactFieldEditing({
    id,
    record,
    setRecord,
    refreshLifeEvents,
    showError,
    onConflict: handleConflict,
  });

  const {
    editingProfile,
    profileValues,
    setProfileValues,
    handleStartEditProfile,
    handleCancelEditProfile,
    handleSaveProfile,
  } = useContactProfileEditing({ id, record, setRecord, showError, onConflict: handleConflict });

  const {
    handleDeleteContact,
    handleArchiveContact,
    handleUnarchiveContact,
    handleToggleFavorite,
    handleSetTargetCloseness,
    handleToggleMe,
  } = useContactLifecycleActions({
    id,
    record,
    setRecord,
    displayName: `${firstname} ${lastname}`,
    selfContactUid,
    setSelfContactUid,
    showError,
    showSuccess,
    onConflict: handleConflict,
  });

  const rangeFromYears = (start?: number, end?: number) =>
    start == null && end == null
      ? undefined
      : {
          ...(start != null ? { start: { year: start } } : {}),
          ...(end != null ? { end: { year: end } } : {}),
        };

  const periodForEntry = (kind: 'organization' | 'title', entryId?: string) =>
    entryId
      ? record?.crm?.periods?.find((p) => p.kind === kind && p.entry_id === entryId)?.range
      : undefined;

  // Skills & interests: Card.PersonalInfo is the canonical entry list; the
  // per-entry sensitivity/favorite/notes live in crm.personalInfoMeta keyed by
  // the entry's stable ID (issue #1738). Removing an entry also removes its
  // metadata so no dangling key survives the save.
  const handleSavePersonalInfo = async (data: PersonalInfoFormData) => {
    if (!record) return;
    const editing = personalInfoDialog.editing;
    const id = editing?.id ?? newCardEntryID();
    const entry: CardPersonalInfo = {
      ...(editing ?? {}),
      id,
      kind: data.kind,
      value: data.value,
      level: data.level,
      label: data.label,
    };
    const entries = record.card.personalInfo ?? [];
    const index = editing ? entries.indexOf(editing) : -1;
    const next =
      index >= 0 ? entries.map((e, i) => (i === index ? entry : e)) : [...entries, entry];

    const metaById = { ...(record.crm.personalInfoMeta ?? {}) };
    const meta = { ...(metaById[id] ?? {}) };
    if (data.notes) meta.notes = data.notes;
    else delete meta.notes;
    if (data.favorite) meta.favorite = true;
    else delete meta.favorite;
    if (data.sensitivity === 'normal') delete meta.sensitivity;
    else meta.sensitivity = data.sensitivity;
    if (Object.keys(meta).length > 0) metaById[id] = meta;
    else delete metaById[id];

    await fieldEditing.handleUpdateCard(
      { personalInfo: next.length ? next : undefined },
      { personalInfoMeta: Object.keys(metaById).length ? metaById : undefined },
    );
  };

  const handleDeletePersonalInfo = async (entry: CardPersonalInfo) => {
    if (!record) return;
    const next = (record.card.personalInfo ?? []).filter((e) => e !== entry);
    const metaById = { ...(record.crm.personalInfoMeta ?? {}) };
    if (entry.id) delete metaById[entry.id];
    await fieldEditing.handleUpdateCard(
      { personalInfo: next.length ? next : undefined },
      { personalInfoMeta: Object.keys(metaById).length ? metaById : undefined },
    );
  };

  const replaceWorkEntry = <T extends { id?: string }>(
    list: T[],
    editing: T | null,
    entry: T,
  ): T[] => {
    const index = editing ? list.indexOf(editing) : -1;
    return index >= 0 ? list.map((item, i) => (i === index ? entry : item)) : [...list, entry];
  };

  const handleSaveOrganization = async (data: OrganizationFormData) => {
    if (!record) return;
    const editing = organizationDialog.editing;
    const id = editing?.id ?? newCardEntryID();
    const entry: CardOrganization = {
      ...(editing ?? {}),
      id,
      name: data.name,
      units: withDepartmentUnits(editing?.units, data.department || ''),
    };
    const organizations = replaceWorkEntry(record.card.organizations ?? [], editing, entry);
    const periods = upsertEntryPeriod(
      record.crm.periods,
      'organization',
      id,
      rangeFromYears(data.startYear, data.endYear),
    );
    await fieldEditing.handleUpdateCard({ organizations }, { periods });
  };

  const handleDeleteOrganization = async (organization: CardOrganization) => {
    if (!record) return;
    const organizations = (record.card.organizations ?? []).filter((o) => o !== organization);
    const periods = organization.id
      ? upsertEntryPeriod(record.crm.periods, 'organization', organization.id, undefined)
      : record.crm.periods;
    await fieldEditing.handleUpdateCard(
      { organizations: organizations.length ? organizations : undefined },
      { periods },
    );
  };

  const handleSaveTitle = async (data: TitleFormData) => {
    if (!record) return;
    const editing = titleDialog.editing;
    const id = editing?.id ?? newCardEntryID();
    const entry: CardTitle = {
      ...(editing ?? {}),
      id,
      kind: data.kind,
      name: data.name,
    };
    const titles = replaceWorkEntry(record.card.titles ?? [], editing, entry);
    const periods = upsertEntryPeriod(
      record.crm.periods,
      'title',
      id,
      rangeFromYears(data.startYear, data.endYear),
    );
    await fieldEditing.handleUpdateCard({ titles }, { periods });
  };

  const handleDeleteTitle = async (title: CardTitle) => {
    if (!record) return;
    const titles = (record.card.titles ?? []).filter((t) => t !== title);
    const periods = title.id
      ? upsertEntryPeriod(record.crm.periods, 'title', title.id, undefined)
      : record.crm.periods;
    await fieldEditing.handleUpdateCard(
      { titles: titles.length ? titles : undefined },
      { periods },
    );
  };

  const handleSaveWorkInformation = async (value: string) => {
    await fieldEditing.handleUpdateCard({}, { work_information: value });
  };

  const handleSaveAnniversary = async (data: AnniversaryFormData) => {
    if (!record) return;
    const editing = anniversaryDialog.editing;
    const entry = anniversaryFromForm(editing, data);
    if (!editing?.id) entry.id = newCardEntryID();
    const entries = record.card.anniversaries ?? [];
    const index = editing ? entries.indexOf(editing) : -1;
    const next =
      index >= 0 ? entries.map((e, i) => (i === index ? entry : e)) : [...entries, entry];
    await fieldEditing.handleUpdateCard({ anniversaries: next });
  };

  const handleDeleteAnniversary = async (anniversary: CardAnniversary) => {
    if (!record) return;
    const next = (record.card.anniversaries ?? []).filter((a) => a !== anniversary);
    await fieldEditing.handleUpdateCard({ anniversaries: next.length ? next : undefined });
  };

  const handleStayInTouch = () => {
    if (!record) return;
    setReminderInitialValues({
      message: t('contactDetail.catchUpWith', { name: contactName }),
      recurrence: 'quarterly',
    });
    setEditingReminder(null);
    setReminderDialogOpen(true);
  };

  const handleUploadProfilePicture = async (croppedImageBlob: Blob) => {
    if (!id) return;

    await uploadProfilePicture(id, croppedImageBlob);
    // The upload persists the contact (bumping its revision); re-read it so the
    // next save sends the current If-Match.
    await reloadRecord();

    // Refresh the profile picture
    const blob = await getContactProfilePicture(id);
    if (blob) {
      // Revoke old URL to prevent memory leaks
      if (profilePic) {
        URL.revokeObjectURL(profilePic);
      }
      setProfilePic(URL.createObjectURL(blob));
    }
  };

  // Issue #3290: a route Link (not navigate(-1)) so a deep-linked contact --
  // notification, share, mycorrhizal://contacts/{id} -- always has an in-app
  // way back to the list, including in a standalone PWA with no browser chrome.
  // Matches the entity detail page's control. A flat 44px min-height keeps the
  // phone touch target without depending on a media query, and is harmless at
  // wider widths.
  const back = (
    <Button
      component={Link}
      to="/contacts"
      startIcon={<ArrowBackIcon />}
      sx={{ mb: 1, minHeight: 44 }}
    >
      {t('contactDetail.back')}
    </Button>
  );

  if (loading) {
    return (
      <Box sx={{ maxWidth: 1200, mx: 'auto', mt: 1, px: 2, pb: 2 }}>
        <ContactDetailHeaderSkeleton />
        <Box sx={{ mt: 3 }}>
          <TimelineSkeleton count={5} />
        </Box>
      </Box>
    );
  }

  if (!record && loadError && !(loadError instanceof ApiError && loadError.status === 404)) {
    // The record fetch failed for a reason other than "no such contact" (5xx,
    // network down): say so and offer a retry rather than claiming the contact
    // doesn't exist (issue #1478).
    return (
      <Box sx={{ maxWidth: 800, mx: 'auto', mt: 2, p: 2 }}>
        {back}
        <Alert
          severity="error"
          action={
            <Button
              color="inherit"
              size="small"
              onClick={() => {
                setLoading(true);
                setLoadAttempt((n) => n + 1);
              }}
            >
              {t('common.tryAgain')}
            </Button>
          }
        >
          {t('contactDetail.loadError')} {getErrorMessage(loadError)}
        </Alert>
      </Box>
    );
  }

  if (!record) {
    return (
      <NotFoundState
        title={t('contactDetail.notFound')}
        description={t('contactDetail.notFoundDescription')}
      />
    );
  }

  // Each new section follows the enabled-contact-fields settings; its
  // ContactJumpNav entry is conditional too, so the nav never links to a
  // SectionGroup that isn't rendered.
  const showSkills = enabledFields.has('personalInfo');
  const showOrganizations = enabledFields.has('organizations');
  const showTitles = enabledFields.has('titles');
  const showWorkInformation = enabledFields.has('work_information');
  const showWork = showOrganizations || showTitles || showWorkInformation;
  const showAnniversaries = enabledFields.has('anniversaries') || enabledFields.has('anniversary');

  return (
    <Box sx={{ maxWidth: 1200, mx: 'auto', mt: 1, px: 2, pb: 2 }}>
      {back}
      <ContactFieldVisibilityDialog
        open={fieldVisibilityOpen}
        onClose={() => setFieldVisibilityOpen(false)}
        visibility={fieldVisibility.visibility}
        onSave={async (input) => {
          await fieldVisibility.save(input);
          showSuccess(t('contactDetail.fieldVisibility.dialog.saved'));
        }}
        onReset={async () => {
          await fieldVisibility.reset();
          showSuccess(t('contactDetail.fieldVisibility.dialog.resetDone'));
        }}
      />
      <RecordConflictDialog
        open={conflictOpen}
        onKeepEditing={() => setConflictOpen(false)}
        onReload={() => {
          // "Load latest" discards every open edit and refetches everything the
          // conflict could have come from: the contact, its timeline, reminders
          // and life events.
          handleCancelEditProfile();
          fieldEditing.handleEditCancel();
          handleCancelEditTimelineItem();
          setReminderDialogOpen(false);
          setEditingReminder(null);
          lifeEventDialog.close();
          void Promise.all([
            reloadRecord(),
            refreshNotesAndActivities(),
            refreshReminders(),
            refreshLifeEvents(),
          ]).finally(() => setConflictOpen(false));
        }}
      />
      {/* Contact Header Card */}
      <ContactHeader
        record={record}
        profilePic={profilePic}
        editingProfile={editingProfile}
        profileValues={profileValues}
        enabledFields={enabledFields}
        contactCircles={contactCircles}
        contactTags={contactTags}
        allCircles={allCircles}
        allTags={allTags}
        onStartEditProfile={handleStartEditProfile}
        onCancelEditProfile={handleCancelEditProfile}
        onSaveProfile={(...args) => void handleSaveProfile(...args)}
        onDeleteContact={(...args) => void handleDeleteContact(...args)}
        onProfileValueChange={setProfileValues}
        onAddCircle={(...args) => void handleCircleAdd(...args)}
        onRemoveCircle={(...args) => void handleCircleRemove(...args)}
        onAddTag={(...args) => void handleTagAdd(...args)}
        onRemoveTag={(...args) => void handleTagRemove(...args)}
        onUploadProfilePicture={() => setProfilePictureDialogOpen(true)}
        onStayInTouch={record.archived ? undefined : handleStayInTouch}
        onArchiveContact={
          record.archived ? undefined : (...args) => void handleArchiveContact(...args)
        }
        onUnarchiveContact={
          record.archived ? (...args) => void handleUnarchiveContact(...args) : undefined
        }
        onToggleFavorite={(...args) => void handleToggleFavorite(...args)}
        onAddActivity={() => setActivityDialogOpen(true)}
        onSetTargetCloseness={handleSetTargetCloseness}
        onAcceptCadenceOffer={handleSaveCadence}
        onMergeContact={() => setMergeDialogOpen(true)}
        onPrepView={() => void navigate(`/contacts/${record.id}/prep`)}
        onShareContact={() => setShareDialogOpen(true)}
        onSubscribeFeed={() => setFeedDialogOpen(true)}
        isMe={isMe}
        onToggleMe={(...args) => void handleToggleMe(...args)}
        onExportContact={(format) => {
          if (format === 'markdown') {
            downloadContactMarkdown(record.id)
              .then(() => showSuccess(t('contactDetail.markdownDownloaded')))
              .catch(() => showError(t('contactDetail.exportContactError')));
            return;
          }
          exportContact(format as 'vcf3' | 'vcf4' | 'jscontact', record.uid).catch(() =>
            showError(t('contactDetail.exportContactError')),
          );
        }}
        onCopyContactMarkdown={() => {
          copyContactMarkdown(record.id)
            .then(() => showSuccess(t('contactDetail.markdownCopied')))
            .catch(() => showError(t('contactDetail.copyMarkdownError')));
        }}
      />

      <MergeContactsDialog
        open={mergeDialogOpen}
        onClose={() => setMergeDialogOpen(false)}
        onMerged={async (keeperId) => {
          // T94: this page is the same element for every /contacts/:id, so a
          // param change never unmounts it -- own the dialog's open state
          // here too rather than relying only on the dialog closing itself.
          setMergeDialogOpen(false);
          // T95: the backend repoints circle_members/contact_tags onto the
          // keeper, but useCircles/useTags hold a list fetched for the loser
          // and nothing remounts to refetch it. Without these the keeper
          // renders its pre-merge membership, which looks like the merge
          // dropped the circles.
          await Promise.all([refreshCircles(), refreshTags()]);
          await navigate(`/contacts/${keeperId}`);
        }}
        currentContactId={record.id}
        currentContactUid={record.uid}
        currentContactName={`${firstname} ${lastname}`.trim()}
      />

      <ShareContactDialog
        open={shareDialogOpen}
        onClose={() => setShareDialogOpen(false)}
        vcardUID={record.uid}
        onStandingShared={(grant) =>
          showSuccess(t('standingShares.form.created', { username: grant.to_username }))
        }
      />

      <FeedCreateDialog
        open={feedDialogOpen}
        onClose={() => setFeedDialogOpen(false)}
        contact={{ uid: record.uid, name: getContactDisplayName(record) }}
      />

      {/* T31: one scrollable page grouped into anchor sections, replacing the
          tab strip. ContactJumpNav is the sticky in-page menu; each SectionGroup
          is an anchor holding one or more PanelCards. */}
      <ContactJumpNav
        ariaLabel={t('contactDetail.jumpNav')}
        sections={[
          { id: 'overview', label: t('contactDetail.section.overview') },
          ...(showSkills ? [{ id: 'skills', label: t('contactDetail.section.skills') }] : []),
          ...(showWork ? [{ id: 'work', label: t('contactDetail.section.work') }] : []),
          ...(showAnniversaries
            ? [{ id: 'anniversaries', label: t('contactDetail.section.anniversaries') }]
            : []),
          // Issue #3165: counts only where the page already holds the whole
          // list. A limit-bounded page (gifts, occasions, external identities,
          // relationship edges) counts only when the server said there is no
          // next page; the others are unpaginated endpoints.
          {
            id: 'entities',
            label: t('contactDetail.section.entities'),
            count: entityLinks.error ? undefined : entityLinks.links.length,
          },
          {
            id: 'people',
            label: t('contactDetail.section.people'),
            count: relationshipEdgesHasMore ? undefined : confirmedEdges.length,
          },
          { id: 'timeline', label: t('contactDetail.timeline') },
          { id: 'cadence', label: t('contactDetail.section.cadence') },
          { id: 'data-decay', label: t('contactDetail.section.dataDecay') },
          { id: 'gifts', label: t('gifts.title'), count: giftsHasMore ? undefined : gifts.length },
          {
            id: 'occasions',
            label: t('occasions.obligation.title'),
            count: occasionObligationsHasMore ? undefined : occasionObligations.length,
          },
          {
            id: 'external-links',
            label: t('externalLinks.title'),
            count: externalIdentitiesHasMore ? undefined : externalIdentities.length,
          },
          { id: 'photos', label: t('contactImages.title'), count: photoCount },
          { id: 'attachments', label: t('attachments.title'), count: attachmentCount },
        ]}
      />

      {/* Overview — General Information, custom fields, Preferences */}
      <SectionGroup id="overview">
        <ContactInformation
          contactId={record.id}
          card={record.card}
          crm={record.crm}
          gender={record.gender}
          editingField={fieldEditing.editingField}
          editValue={fieldEditing.editValue}
          validationError={fieldEditing.validationError}
          onEditStart={fieldEditing.handleEditStart}
          onEditCancel={fieldEditing.handleEditCancel}
          onEditSave={(...args) => void fieldEditing.handleEditSave(...args)}
          onEditValueChange={fieldEditing.handleEditValueChange}
          onUpdateCard={fieldEditing.handleUpdateCard}
          enabledFields={enabledFields}
          hiddenEmptyFields={hiddenEmptyKeys}
          onRevealField={revealField}
          onCustomizeFields={() => setFieldVisibilityOpen(true)}
          entityLinks={entityLinks.links}
          fieldDefinitions={fieldDefinitions}
          fieldValuesByDefinition={fieldValuesByDefinition}
          onSaveFieldValue={handleSaveFieldValue}
          fieldValuesLoaded={fieldValuesLoaded}
          fieldValuesError={fieldValuesLoaded ? null : fieldValuesError}
          onRetryFieldValues={() => void refreshFieldValues()}
        />
        <PanelCard
          title={t('preference.title')}
          titleId={preferencesTitleId}
          actions={
            <Button
              aria-describedby={preferencesTitleId}
              startIcon={<AddIcon />}
              onClick={preferenceDialog.openCreate}
              variant="contained"
              color="primary"
              size="small"
            >
              {t('preference.add')}
            </Button>
          }
        >
          <PreferenceList
            // clothing_size and the gift-shopping-relevant categories
            // (jewelry/flowers/color/fragrance/cause/gift-avoid) get their
            // own dedicated home in the Gifts tab below -- showing them here
            // too would duplicate every one as a second, redundant row.
            preferences={preferences.filter(
              (p) => p.category !== PREFERENCE_CLOTHING_SIZE && !isGiftsTabCategory(p.category),
            )}
            onEdit={preferenceDialog.openEdit}
            onDelete={(...args) => void handlePreferenceDelete(...args)}
          />
        </PanelCard>
      </SectionGroup>

      {/* Skills & interests (issue #1729, #1738): Card.PersonalInfo grouped by
          kind. Hobbies are created here and only here now. */}
      {showSkills && (
        <SectionGroup id="skills">
          <PanelCard
            title={t('contactDetail.section.skills')}
            actions={
              <Button
                startIcon={<AddIcon />}
                onClick={personalInfoDialog.openCreate}
                variant="contained"
                color="primary"
                size="small"
              >
                {t('contactDetail.skills.add')}
              </Button>
            }
          >
            <PersonalInfoList
              entries={record.card.personalInfo ?? []}
              metaById={record.crm.personalInfoMeta}
              onEdit={personalInfoDialog.openEdit}
              onDelete={(...args) => void handleDeletePersonalInfo(...args)}
            />
          </PanelCard>
        </SectionGroup>
      )}

      {/* Work (issue #1729): organizations, titles/roles and work_information. */}
      {showWork && (
        <SectionGroup id="work">
          <PanelCard title={t('contactDetail.section.work')}>
            <WorkList
              organizations={record.card.organizations ?? []}
              titles={record.card.titles ?? []}
              periods={record.crm.periods}
              entityLinks={entityLinks.links}
              workInformation={record.crm.work_information}
              showOrganizations={showOrganizations}
              showTitles={showTitles}
              showWorkInformation={showWorkInformation}
              onAddOrganization={organizationDialog.openCreate}
              onEditOrganization={organizationDialog.openEdit}
              onDeleteOrganization={(...args) => void handleDeleteOrganization(...args)}
              onAddTitle={titleDialog.openCreate}
              onEditTitle={titleDialog.openEdit}
              onDeleteTitle={(...args) => void handleDeleteTitle(...args)}
              onEditWorkInformation={() => setWorkInformationDialogOpen(true)}
            />
          </PanelCard>
        </SectionGroup>
      )}

      {/* Anniversaries (issue #1729): non-birth entries only -- birthday stays
          in the identity edit form. */}
      {showAnniversaries && (
        <SectionGroup id="anniversaries">
          <PanelCard
            title={t('contactDetail.section.anniversaries')}
            actions={
              <Button
                startIcon={<AddIcon />}
                onClick={anniversaryDialog.openCreate}
                variant="contained"
                color="primary"
                size="small"
              >
                {t('contactDetail.anniversaries.add')}
              </Button>
            }
          >
            <AnniversaryList
              anniversaries={record.card.anniversaries ?? []}
              onEdit={anniversaryDialog.openEdit}
              onDelete={(...args) => void handleDeleteAnniversary(...args)}
            />
          </PanelCard>
        </SectionGroup>
      )}

      {/* Organisations, places & pets (issue #2301, ADR 0043): shared entities
          this contact is linked to. Needs both this SectionGroup id and the
          ContactJumpNav entry above (the recorded gotcha). */}
      <SectionGroup id="entities">
        <PanelCard title={t('contactDetail.section.entities')}>
          <ContactEntityLinksPanel
            api={entityLinks}
            ownOrganizations={(record.card.organizations ?? []).filter(
              (o) => !isProjectedElementId(o.id),
            )}
            ownAddresses={(record.card.addresses ?? []).filter((a) => !isProjectedElementId(a.id))}
          />
        </PanelCard>
      </SectionGroup>

      {/* People — relationships + connections/graph */}
      <SectionGroup id="people" twoColumn>
        <ContactHouseholds contactUid={record.uid} />
        <PanelCard
          title={t('relationships.title')}
          actions={
            <Button
              startIcon={<AddIcon />}
              onClick={handleAddRelationshipEdge}
              variant="contained"
              color="primary"
              size="small"
            >
              {t('relationships.addRelationship')}
            </Button>
          }
        >
          <RelationshipEdgeList
            confirmedEdges={confirmedEdges}
            suggestedEdges={suggestedEdges}
            contactsByUid={contactsByUid}
            viewedContactUid={record.uid}
            onEdit={handleEditRelationshipEdge}
            onDelete={(...args) => void handleDeleteRelationshipEdge(...args)}
            onAccept={(...args) => void handleAcceptSuggestion(...args)}
            onReject={(...args) => void handleRejectSuggestion(...args)}
          />
        </PanelCard>
        {/* Testing feedback: Connections is a list (T10's ego-centric chain
            panel), not the force-graph, so it belongs in the second column
            next to Relationships at lg+ rather than holding a full-width row
            on its own. */}
        <PanelCard title={t('connections.title')}>
          <ConnectionsPanel contactUid={record.uid} />
        </PanelCard>
      </SectionGroup>

      {/* Timeline — merged timeline, life events, conversation agenda */}
      <SectionGroup id="timeline" twoColumn>
        {/* fullWidth: "the merged timeline" per T74's design -- Life Events
            and Conversation Agenda pair up 2-up in the row below it instead. */}
        <PanelCard
          title={t('contactDetail.timeline')}
          fullWidth
          actions={
            // PanelCard lays title/actions out with justify-content: space-between;
            // a bare fragment here made Add Note/Add Activity two more flex
            // siblings, so space-between spread all three evenly instead of
            // grouping the two buttons together on the right.
            <Box sx={{ display: 'flex', gap: 1 }}>
              {/* T78: "View all" opens the full timeline explorer (filters +
                  pagination) regardless of how many items exist -- the empty
                  state lives in the explorer too, and a small history is the
                  least harmful place to discover it. */}
              <Button
                onClick={() => setTimelineExplorerOpen(true)}
                variant="outlined"
                color="primary"
                size="small"
                // Icon only below sm (the label is hidden there); at sm+ it is a text button.
                startIcon={<ListIcon />}
                aria-label={t('timeline.viewAll')}
                sx={{
                  ...timelineActionButtonSx,
                  '& .MuiButton-startIcon': { display: { xs: 'inherit', sm: 'none' }, m: 0 },
                }}
              >
                <Box component="span" sx={{ display: { xs: 'none', sm: 'inline' } }}>
                  {t('timeline.viewAll')}
                </Box>
              </Button>
              <Button
                startIcon={
                  <SvgIcon>
                    <path d={mdiNotePlusOutline} />
                  </SvgIcon>
                }
                onClick={() => setNoteDialogOpen(true)}
                variant="contained"
                color="primary"
                size="small"
                aria-label={t('contactDetail.addNote')}
                sx={timelineActionButtonSx}
              >
                <Box component="span" sx={{ display: { xs: 'none', sm: 'inline' } }}>
                  {t('contactDetail.addNote')}
                </Box>
              </Button>
              <Button
                startIcon={
                  <SvgIcon>
                    <path d={mdiCalendarPlus} />
                  </SvgIcon>
                }
                onClick={() => setActivityDialogOpen(true)}
                variant="contained"
                color="primary"
                size="small"
                aria-label={t('contactDetail.addActivity')}
                sx={timelineActionButtonSx}
              >
                <Box component="span" sx={{ display: { xs: 'none', sm: 'inline' } }}>
                  {t('contactDetail.addActivity')}
                </Box>
              </Button>
            </Box>
          }
        >
          <ContactTimeline
            timelineItems={timelineItems.slice(0, 5)}
            onEditItem={(...args) => void handleStartEditTimelineItem(...args)}
            onDeleteCompletion={(...args) => void handleDeleteCompletion(...args)}
          />
        </PanelCard>
        <PanelCard
          title={t('lifeEvent.title')}
          actions={
            <Button
              startIcon={<AddIcon />}
              onClick={lifeEventDialog.openCreate}
              variant="contained"
              color="primary"
              size="small"
            >
              {t('lifeEvent.add')}
            </Button>
          }
        >
          {id && (
            <LifeEventSuggestions contactId={id} onAccepted={() => void refreshLifeEvents()} />
          )}
          <LifeEventList
            events={lifeEvents}
            contactsByUid={lifeEventsContactsByUid}
            onEdit={lifeEventDialog.openEdit}
            onDelete={(...args) => void handleLifeEventDelete(...args)}
          />
        </PanelCard>
        <PanelCard title={t('conversationAgenda.title')}>
          <ConversationAgendaList
            items={agendaItems}
            onAdd={handleAddAgendaItem}
            onEdit={agendaEditDialog.openEdit}
            onDiscuss={agendaDiscussDialog.openEdit}
            onDelete={(...args) => void handleDeleteAgenda(...args)}
          />
        </PanelCard>
      </SectionGroup>

      {/* Cadence & follow-up — cadence policy + upcoming reminders */}
      {/* Issue #383: extra mb (see SectionGroup's own comment) -- the
          Reminders PanelCard's header button is close enough to this
          section's trailing edge that the very next section ("gifts")
          being scrolled to its aligned position can leave that button
          within the sticky ContactJumpNav's footprint on narrow
          viewports. */}
      <SectionGroup id="cadence" twoColumn mb={16}>
        <PanelCard title={t('cadence.title')}>
          <AmbientToggle
            checked={!!record.crm?.ambient}
            onChange={(next) => void handleAmbientChange(next)}
          />
          <CadencePanel
            policy={cadencePolicy}
            loading={cadenceLoading}
            onAdd={cadenceDialog.openCreate}
            onEdit={cadenceDialog.openEdit}
            onDelete={(...args) => void handleCadenceDelete(...args)}
          />
        </PanelCard>
        <PanelCard
          title={t('reminders.title')}
          actions={
            <Button
              startIcon={<NotificationsActiveIcon />}
              onClick={handleAddReminder}
              variant="contained"
              color="primary"
              size="small"
            >
              {t('reminders.add')}
            </Button>
          }
        >
          <ReminderList
            reminders={reminders}
            onComplete={handleCompleteReminder}
            onEdit={handleEditReminder}
            onDelete={handleDeleteReminder}
          />
        </PanelCard>
      </SectionGroup>

      {/* Data decay (issue #352) — periodic "is this still accurate" check,
          distinct from the cadence section above (staying in touch vs. the
          freshness of the stored facts themselves). */}
      <SectionGroup id="data-decay">
        <PanelCard title={t('dataDecay.title')}>
          <DataDecayPanel
            policy={dataDecayPolicy}
            loading={dataDecayLoading}
            onAdd={handleAddDataDecay}
            onEdit={handleEditDataDecay}
            onDelete={(...args) => void handleDataDecayDelete(...args)}
            onVerify={(...args) => void handleVerifyDataDecay(...args)}
          />
        </PanelCard>
      </SectionGroup>

      {/* Gifts — ideas, given/received records, clothing sizes */}
      <SectionGroup id="gifts">
        <PanelCard title={t('gifts.title')}>
          <ClothingSizesPanel
            sizes={preferences.filter((p) => p.category === PREFERENCE_CLOTHING_SIZE)}
            onAdd={handleAddClothingSize}
            onEdit={handleEditClothingSize}
            onDelete={handleDeletePreference}
          />
          <Divider sx={{ my: 1.5 }} />
          <Box
            sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', mb: 1 }}
          >
            {/* #196: component="h3" keeps the visual, fixes heading order --
                subtitle2 renders <h6>, jumping h2->h6. Matches GiftList's
                Ideas/Given/Received sub-headings. */}
            <Typography id={giftPreferencesHeadingId} variant="subtitle2" component="h3">
              {t('gifts.preferencesHeading')}
            </Typography>
            <Button
              aria-describedby={giftPreferencesHeadingId}
              startIcon={<AddIcon />}
              onClick={giftPreferenceDialog.openCreate}
              variant="outlined"
              size="small"
            >
              {t('preference.add')}
            </Button>
          </Box>
          {/* Jewelry & Style, Flowers/Color/Fragrance/Charitable Cause, and
              general Gift Avoid notes -- shopping-relevant preferences,
              surfaced here rather than the Overview tab's Preferences panel
              (see PREFERENCE_CATEGORY_CONFIG's GIFTS_TAB_SECTIONS). */}
          <PreferenceList
            preferences={preferences.filter((p) => isGiftsTabCategory(p.category))}
            onEdit={giftPreferenceDialog.openEdit}
            onDelete={(...args) => void handlePreferenceDelete(...args)}
          />
          <Divider sx={{ my: 1.5 }} />
          <GiftList
            items={gifts}
            lifeEvents={lifeEvents}
            activities={activities}
            onAdd={handleAddGiftItem}
            onAddFull={handleAddFullGift}
            onEdit={giftDialog.openEdit}
            onMarkGiven={handleMarkGivenGift}
            onDelete={(...args) => void handleDeleteGift(...args)}
          />
        </PanelCard>
      </SectionGroup>

      {/* Occasions (ADR 0024, issue #387): the standing card/gift/invite
          obligation registry for this contact. */}
      <SectionGroup id="occasions">
        <PanelCard title={t('occasions.obligation.title')}>
          <Box sx={{ display: 'flex', justifyContent: 'flex-end', mb: 1 }}>
            <Button
              startIcon={<AddIcon />}
              onClick={occasionDialog.openCreate}
              variant="outlined"
              size="small"
            >
              {t('occasions.obligation.add')}
            </Button>
          </Box>
          <OccasionObligationList
            obligations={occasionObligations}
            onEdit={occasionDialog.openEdit}
            onDelete={(...args) => void handleDeleteOccasionObligation(...args)}
          />
        </PanelCard>
      </SectionGroup>

      {/* External links — Immich + other ExternalIdentity panels */}
      <SectionGroup id="external-links">
        <PanelCard title={t('externalLinks.title')}>
          <ExternalLinkPanel
            contactUid={record.uid}
            identities={externalIdentities}
            loading={externalLinksLoading}
            immichConfigured={immich.configured}
            immichSummary={immich.summary}
            immichSummaryLoading={immich.summaryLoading}
            onFetchImmichPeople={() => getImmichPeople()}
            onLinkImmich={immich.handleLink}
            onUnlinkImmich={immich.handleUnlink}
            onSyncImmich={immich.handleSync}
            syncing={immich.syncing}
            fileSystemsConfigured={fileLinks.configured}
            onFetchPaperlessDocuments={(query) => getPaperlessDocuments(query)}
            onLinkPaperless={fileLinks.handleLinkPaperless}
            onFetchSeafileLibraries={() => getSeafileLibraries()}
            onFetchSeafileDir={(repoId, path) => getSeafileDir(repoId, path)}
            onLinkSeafile={fileLinks.handleLinkSeafile}
            onFetchNextcloudDir={(path) => getNextcloudDir(path)}
            onLinkNextcloud={fileLinks.handleLinkNextcloud}
            onUnlinkFileSystem={fileLinks.handleUnlink}
          />
        </PanelCard>
      </SectionGroup>

      <SectionGroup id="photos">
        <PanelCard title={t('contactImages.title')}>
          <ContactImageGallery
            contactId={Number(id ?? 0)}
            editable
            mainImageId={record.main_image_id}
            revision={record.revision}
            onContactChanged={() => void reloadRecordAndPhoto()}
            onCountChange={setPhotoCount}
          />
        </PanelCard>
      </SectionGroup>

      {/* Attachments (N7) — files/documents attached to the contact */}
      <SectionGroup id="attachments">
        <PanelCard title={t('attachments.title')}>
          <AttachmentsSection contactId={id ?? ''} onCountChange={setAttachmentCount} />
        </PanelCard>
      </SectionGroup>

      {/* Dialogs */}
      <AddNoteDialog
        open={noteDialogOpen}
        onClose={() => setNoteDialogOpen(false)}
        onSave={handleSaveNote}
        noteContactId={id ? parseInt(id, 10) : undefined}
        noteContactName={contactName}
      />

      <AddActivityDialog
        open={activityDialogOpen}
        onClose={() => setActivityDialogOpen(false)}
        onSave={handleSaveActivity}
        preselectedContactId={record.id}
        onAddedToExisting={() => void refreshNotesAndActivities()}
      />

      <ReminderDialog
        open={reminderDialogOpen}
        onClose={() => {
          setReminderDialogOpen(false);
          setEditingReminder(null);
          setReminderInitialValues(undefined);
        }}
        onSave={handleSaveReminder}
        reminder={editingReminder}
        contactId={record.id}
        initialValues={reminderInitialValues}
      />

      {editingTimelineItem && (
        <EditTimelineItemDialog
          open={!!editingTimelineItem}
          onClose={handleCancelEditTimelineItem}
          onSave={() => {
            if (editingTimelineItem.type === 'note') {
              void handleUpdateNote(editingTimelineItem.id);
            } else {
              void handleUpdateActivity(editingTimelineItem.id);
            }
          }}
          onDelete={() => {
            if (editingTimelineItem.type === 'note') {
              void handleDeleteNote(editingTimelineItem.id);
            } else {
              void handleDeleteActivity(editingTimelineItem.id);
            }
          }}
          type={editingTimelineItem.type}
          values={editTimelineValues}
          onChange={setEditTimelineValues}
          allContacts={allContacts}
          activityEndDateError={activityEndDateError}
        />
      )}

      <ProfilePictureUploadDialog
        open={profilePictureDialogOpen}
        onClose={() => setProfilePictureDialogOpen(false)}
        onUpload={handleUploadProfilePicture}
        immich={
          immich.configured
            ? {
                contactUid: record.uid,
                isLinked: externalIdentities.some((i) => i.system === 'immich'),
                onFetchPeople: () => getImmichPeople(),
                onLinkPerson: immich.handleLink,
              }
            : undefined
        }
      />

      <RelationshipEdgeDialog
        open={relationshipDialogOpen}
        onClose={() => {
          setRelationshipDialogOpen(false);
          setEditingEdge(null);
        }}
        onSave={handleRelationshipSaved}
        edge={editingEdge}
        viewedContactUid={record.uid}
        otherPartyContact={editingEdgeOtherParty}
      />

      <TimelineExplorerDialog
        open={timelineExplorerOpen}
        onClose={() => setTimelineExplorerOpen(false)}
        contactId={record.id}
        onEditItem={(...args) => void handleStartEditTimelineItem(...args)}
        onDeleteCompletion={(...args) => void handleDeleteCompletion(...args)}
        revision={timelineRevision}
      />

      <LifeEventDialog
        open={lifeEventDialog.open}
        onClose={lifeEventDialog.close}
        onSave={handleSaveLifeEvent}
        initial={lifeEventDialogInitial}
        excludeContactUid={record.uid}
      />

      <PreferenceDialog
        open={preferenceDialog.open}
        onClose={preferenceDialog.close}
        onSave={handleSavePreferenceSubmit}
        preference={preferenceDialog.editing}
        sections={OVERVIEW_TAB_SECTIONS}
      />

      <PreferenceDialog
        open={giftPreferenceDialog.open}
        onClose={giftPreferenceDialog.close}
        onSave={handleSaveGiftPreferenceSubmit}
        preference={giftPreferenceDialog.editing}
        sections={GIFTS_TAB_SECTIONS}
      />

      <OccasionObligationDialog
        open={occasionDialog.open}
        onClose={occasionDialog.close}
        onSave={handleSaveOccasionObligationSubmit}
        obligation={occasionDialog.editing}
      />

      <CadenceDialog
        open={cadenceDialog.open}
        onClose={cadenceDialog.close}
        onSave={handleSaveCadenceSubmit}
        entityId={record.uid}
        policy={cadenceDialog.editing}
      />

      <DataDecayDialog
        open={dataDecayDialogOpen}
        onClose={() => {
          setDataDecayDialogOpen(false);
          setEditingDataDecay(null);
        }}
        onSave={handleSaveDataDecaySubmit}
        entityId={record?.uid || ''}
        policy={editingDataDecay}
      />

      <ConversationAgendaDialog
        open={agendaEditDialog.open}
        onClose={agendaEditDialog.close}
        onSave={handleSaveAgendaItem}
        item={agendaEditDialog.editing}
      />

      <MarkDiscussedDialog
        open={agendaDiscussDialog.open}
        onClose={agendaDiscussDialog.close}
        onConfirm={handleConfirmDiscussAgendaItem}
        item={agendaDiscussDialog.editing}
        activities={activities}
      />

      <GiftDialog
        open={giftDialog.open}
        onClose={giftDialog.close}
        onSave={handleSaveGift}
        gift={giftDialog.editing}
        initialStatus={giftDialogInitialStatus}
        lifeEvents={lifeEvents}
        activities={activities}
      />

      <PersonalInfoDialog
        open={personalInfoDialog.open}
        onClose={personalInfoDialog.close}
        onSave={handleSavePersonalInfo}
        entry={personalInfoDialog.editing}
        meta={
          personalInfoDialog.editing?.id
            ? record.crm.personalInfoMeta?.[personalInfoDialog.editing.id]
            : undefined
        }
      />

      <OrganizationDialog
        open={organizationDialog.open}
        onClose={organizationDialog.close}
        onSave={handleSaveOrganization}
        organization={organizationDialog.editing}
        period={periodForEntry('organization', organizationDialog.editing?.id)}
      />

      <TitleDialog
        open={titleDialog.open}
        onClose={titleDialog.close}
        onSave={handleSaveTitle}
        title={titleDialog.editing}
        period={periodForEntry('title', titleDialog.editing?.id)}
      />

      <WorkInformationDialog
        open={workInformationDialogOpen}
        onClose={() => setWorkInformationDialogOpen(false)}
        onSave={handleSaveWorkInformation}
        value={record.crm.work_information}
      />

      <AnniversaryDialog
        open={anniversaryDialog.open}
        onClose={anniversaryDialog.close}
        onSave={handleSaveAnniversary}
        anniversary={anniversaryDialog.editing}
      />
    </Box>
  );
}
