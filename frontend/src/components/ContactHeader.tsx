import { mdiCalendarPlus, mdiDownloadOutline, mdiNoteMultipleOutline } from '@mdi/js';
import ArchiveIcon from '@mui/icons-material/Archive';
import AutoModeIcon from '@mui/icons-material/AutoMode';
import CameraAltIcon from '@mui/icons-material/CameraAlt';
import CloseIcon from '@mui/icons-material/Close';
import ContentCopyIcon from '@mui/icons-material/ContentCopy';
import DeleteIcon from '@mui/icons-material/Delete';
import EditIcon from '@mui/icons-material/Edit';
import GroupIcon from '@mui/icons-material/Group';
import LocalOfferIcon from '@mui/icons-material/LocalOffer';
import MergeIcon from '@mui/icons-material/MergeType';
import MoreVertIcon from '@mui/icons-material/MoreVert';
import PersonIcon from '@mui/icons-material/Person';
import RssFeedIcon from '@mui/icons-material/RssFeed';
import SaveIcon from '@mui/icons-material/Save';
import ShareIcon from '@mui/icons-material/Share';
import StarIcon from '@mui/icons-material/Star';
import StarBorderIcon from '@mui/icons-material/StarBorder';
import UnarchiveIcon from '@mui/icons-material/Unarchive';
import {
  Autocomplete,
  Box,
  Button,
  Card,
  CardContent,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogContentText,
  DialogTitle,
  Divider,
  IconButton,
  ListItemIcon,
  ListItemText,
  Menu,
  MenuItem,
  Popover,
  Skeleton,
  Stack,
  SvgIcon,
  TextField,
  Tooltip,
  Typography,
  useMediaQuery,
  useTheme,
} from '@mui/material';
import { type MouseEvent, useId, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { CadencePolicyInput } from '../api/cadencePolicies';
import type { Circle } from '../api/circles';
import type { ContactScoreFacet } from '../api/contactScore';
import {
  type ContactRecordResponse,
  formatAnniversaryDate,
  getContactDisplayName,
  nameComponentValue,
} from '../api/contacts';
import type { Tag } from '../api/tags';
import {
  type ContactTargetClosenessResponse,
  TARGET_CLOSENESS_TIERS,
  type TargetClosenessTier,
} from '../api/targetCloseness';
import { type ContactFieldKey, resolveEnabledFields } from '../contactFields';
import { useDateFormat } from '../DateFormatProvider';
import { useContactScore } from '../hooks/useContactScore';
import { healthBandChipColor, healthBandIcon, targetStatusBand } from '../utils/healthBand';
import { formatScoreReason } from '../utils/scoreReason';
import AmbientExplanation from './AmbientExplanation';
import CadenceOfferDialog from './CadenceOfferDialog';
import ContactAvatar from './ContactAvatar';
import LanguageField from './LanguageField';

export interface ProfileValues {
  prefix: string;
  firstname: string;
  middle_name: string;
  lastname: string;
  suffix: string;
  nickname: string;
  // CRMEnvelope.Kind (T27): human|animal.
  kind: string;
  // Card.Kind (T29): individual|group|org|location|application|device.
  cardKind: string;
  // Card.Language (T29): default language tag.
  language: string;
}

interface ContactHeaderProps {
  record: ContactRecordResponse;
  profilePic: string;
  editingProfile: boolean;
  profileValues: ProfileValues;
  enabledFields?: Set<ContactFieldKey>;
  contactCircles: Circle[];
  contactTags: Tag[];
  allCircles: Circle[];
  allTags: Tag[];
  onStartEditProfile: () => void;
  onCancelEditProfile: () => void;
  onSaveProfile: () => void;
  onDeleteContact: () => void;
  onProfileValueChange: (values: ProfileValues) => void;
  onAddCircle: (circle: Circle) => void;
  onRemoveCircle: (circle: Circle) => void;
  onAddTag: (tag: Tag) => void;
  onRemoveTag: (tag: Tag) => void;
  onUploadProfilePicture: () => void;
  onStayInTouch?: () => void;
  onArchiveContact?: () => void;
  onUnarchiveContact?: () => void;
  // Issue #173: favorite toggle, rendered as a star beside the name.
  onToggleFavorite?: () => void;
  // Issue #3809: opens the add-activity dialog from the header.
  onAddActivity?: () => void;
  // Issue #1797: set/clear the contact's target closeness. Renders the picker
  // in the score popover only when this is provided.
  onSetTargetCloseness?: (
    tier: TargetClosenessTier | null,
  ) => Promise<ContactTargetClosenessResponse | null>;
  // Issue #1797: creates the cadence offered after setting a target.
  onAcceptCadenceOffer?: (offer: CadencePolicyInput) => Promise<void>;
  onMergeContact?: () => void;
  onPrepView?: () => void;
  onShareContact?: () => void;
  // Issue #1276: opens the create-feed dialog pre-set to this contact.
  onSubscribeFeed?: () => void;
  onExportContact: (format: string) => void;
  // Issue #3154: copy the contact's Markdown document; omitted where the
  // export is not offered (share views).
  onCopyContactMarkdown?: () => void;
  // T90: whether this contact is the caller's "Me" contact, and the handler to
  // set/clear that pointer from the header's overflow menu.
  isMe?: boolean;
  onToggleMe?: () => void;
}

export default function ContactHeader({
  record,
  profilePic,
  editingProfile,
  profileValues,
  enabledFields,
  contactCircles,
  contactTags,
  allCircles,
  allTags,
  onStartEditProfile,
  onCancelEditProfile,
  onSaveProfile,
  onDeleteContact,
  onProfileValueChange,
  onAddCircle,
  onRemoveCircle,
  onAddTag,
  onRemoveTag,
  onUploadProfilePicture,
  onStayInTouch,
  onArchiveContact,
  onUnarchiveContact,
  onToggleFavorite,
  onAddActivity,
  onSetTargetCloseness,
  onAcceptCadenceOffer,
  onMergeContact,
  onPrepView,
  onShareContact,
  onSubscribeFeed,
  onExportContact,
  onCopyContactMarkdown,
  isMe,
  onToggleMe,
}: ContactHeaderProps) {
  const { t, i18n } = useTranslation();
  // The three pencils (name, circles, tags) share the name "Edit"; each is
  // described by the text it edits (#2920 repeated-name check). The two name
  // headings are exclusive layout branches, so they share one id.
  const nameHeadingId = useId();
  const circlesLabelId = useId();
  const tagsLabelId = useId();
  const enabled = enabledFields ?? resolveEnabledFields(null);
  // Overflow menu for the header action buttons on narrow viewports (T28).
  const [actionsMenuAnchor, setActionsMenuAnchor] = useState<HTMLElement | null>(null);
  const actionsMenuOpen = Boolean(actionsMenuAnchor);
  // The trigger (icon button < lg, "More actions" button >= lg) names the
  // menu it controls, so assistive tech announces the popup relationship.
  const actionsMenuId = useId();
  // Issue #2192: "This is me" / "This isn't me" confirmation dialog.
  const [meDialogOpen, setMeDialogOpen] = useState(false);
  const meDialogTitleId = useId();
  // Collapse the text buttons (stay in touch / merge / export / archive) into
  // a single overflow menu below the `md` breakpoint. The buttons overflow the
  // viewport well above phone widths as the window shrinks (v0.4.1 testing),
  // so the collapse point is md, not sm. The edit pencil stays visible at
  // every size.
  const theme = useTheme();
  const compactActions = useMediaQuery(theme.breakpoints.down('lg'));
  // Issue #1782: one item list for the overflow menu in both layouts. The
  // compact layout (< lg) carries every action; the wide layout keeps Stay in
  // touch / Prep view / Share inline and lists only the rest. Delete is last of
  // the contact actions, behind a divider; "This is me" follows it (#2192).
  const renderOverflowItems = (includePrimary: boolean) =>
    archived
      ? [
          onUnarchiveContact && (
            <MenuItem
              key="unarchive"
              onClick={() => {
                setActionsMenuAnchor(null);
                onUnarchiveContact();
              }}
            >
              <ListItemIcon>
                <UnarchiveIcon fontSize="small" />
              </ListItemIcon>
              <ListItemText>{t('contactDetail.unarchive')}</ListItemText>
            </MenuItem>
          ),
        ]
      : [
          includePrimary && onStayInTouch && (
            <MenuItem
              key="stay-in-touch"
              onClick={() => {
                setActionsMenuAnchor(null);
                onStayInTouch();
              }}
            >
              <ListItemIcon>
                <AutoModeIcon fontSize="small" />
              </ListItemIcon>
              <ListItemText>{t('contactDetail.stayInTouch')}</ListItemText>
            </MenuItem>
          ),
          onMergeContact && (
            <MenuItem
              key="merge"
              onClick={() => {
                setActionsMenuAnchor(null);
                onMergeContact();
              }}
            >
              <ListItemIcon>
                <MergeIcon fontSize="small" />
              </ListItemIcon>
              <ListItemText>{t('contactMerge.mergeButton')}</ListItemText>
            </MenuItem>
          ),
          includePrimary && onPrepView && (
            <MenuItem
              key="prep"
              onClick={() => {
                setActionsMenuAnchor(null);
                onPrepView();
              }}
            >
              <ListItemIcon>
                <SvgIcon fontSize="small">
                  <path d={mdiNoteMultipleOutline} />
                </SvgIcon>
              </ListItemIcon>
              <ListItemText>{t('prep.title')}</ListItemText>
            </MenuItem>
          ),
          includePrimary && onShareContact && (
            <MenuItem
              key="share"
              onClick={() => {
                setActionsMenuAnchor(null);
                onShareContact();
              }}
            >
              <ListItemIcon>
                <ShareIcon fontSize="small" />
              </ListItemIcon>
              <ListItemText>{t('contactShares.shareDialog.title')}</ListItemText>
            </MenuItem>
          ),
          onSubscribeFeed && (
            <MenuItem
              key="feed"
              onClick={() => {
                setActionsMenuAnchor(null);
                onSubscribeFeed();
              }}
            >
              <ListItemIcon>
                <RssFeedIcon fontSize="small" />
              </ListItemIcon>
              <ListItemText>{t('feeds.subscribeAction')}</ListItemText>
            </MenuItem>
          ),
          <MenuItem
            key="vcf4"
            onClick={() => {
              setActionsMenuAnchor(null);
              onExportContact('vcf4');
            }}
          >
            <ListItemIcon>
              <SvgIcon fontSize="small">
                <path d={mdiDownloadOutline} />
              </SvgIcon>
            </ListItemIcon>
            <ListItemText>{t('contactDetail.exportAs', { format: 'vCard 4.0' })}</ListItemText>
          </MenuItem>,
          <MenuItem
            key="vcf3"
            onClick={() => {
              setActionsMenuAnchor(null);
              onExportContact('vcf3');
            }}
          >
            <ListItemIcon>
              <SvgIcon fontSize="small">
                <path d={mdiDownloadOutline} />
              </SvgIcon>
            </ListItemIcon>
            <ListItemText>{t('contactDetail.exportAs', { format: 'vCard 3.0' })}</ListItemText>
          </MenuItem>,
          <MenuItem
            key="jscontact"
            onClick={() => {
              setActionsMenuAnchor(null);
              onExportContact('jscontact');
            }}
          >
            <ListItemIcon>
              <SvgIcon fontSize="small">
                <path d={mdiDownloadOutline} />
              </SvgIcon>
            </ListItemIcon>
            <ListItemText>{t('contactDetail.exportAs', { format: 'JSContact' })}</ListItemText>
          </MenuItem>,
          <MenuItem
            key="markdown"
            onClick={() => {
              setActionsMenuAnchor(null);
              onExportContact('markdown');
            }}
          >
            <ListItemIcon>
              <SvgIcon fontSize="small">
                <path d={mdiDownloadOutline} />
              </SvgIcon>
            </ListItemIcon>
            <ListItemText>{t('contactDetail.exportAs', { format: 'Markdown' })}</ListItemText>
          </MenuItem>,
          onCopyContactMarkdown && (
            <MenuItem
              key="copy-markdown"
              onClick={() => {
                setActionsMenuAnchor(null);
                onCopyContactMarkdown();
              }}
            >
              <ListItemIcon>
                <ContentCopyIcon fontSize="small" />
              </ListItemIcon>
              <ListItemText>{t('contactDetail.copyAsMarkdown')}</ListItemText>
            </MenuItem>
          ),
          onArchiveContact && (
            <MenuItem
              key="archive"
              onClick={() => {
                setActionsMenuAnchor(null);
                onArchiveContact();
              }}
            >
              <ListItemIcon>
                <ArchiveIcon fontSize="small" />
              </ListItemIcon>
              <ListItemText>{t('contactDetail.archive')}</ListItemText>
            </MenuItem>
          ),
          <Divider key="delete-divider" />,
          <MenuItem
            key="delete"
            onClick={() => {
              setActionsMenuAnchor(null);
              onDeleteContact();
            }}
          >
            <ListItemIcon>
              <DeleteIcon fontSize="small" color="error" />
            </ListItemIcon>
            <ListItemText sx={{ color: 'error.main' }}>
              {t('contactDetail.deleteContact')}
            </ListItemText>
          </MenuItem>,
          // Issue #2192: a user picks this once, so it sits at the very bottom
          // behind its own separator, and asks for confirmation (see the
          // dialog below) because it changes how the app treats the contact.
          onToggleMe && <Divider key="me-divider" />,
          onToggleMe && (
            <MenuItem
              key="toggle-me"
              onClick={() => {
                setActionsMenuAnchor(null);
                setMeDialogOpen(true);
              }}
            >
              <ListItemIcon>
                <PersonIcon fontSize="small" />
              </ListItemIcon>
              <ListItemText>
                {isMe ? t('contactDetail.unmarkAsMe') : t('contactDetail.markAsMe')}
              </ListItemText>
            </MenuItem>
          ),
        ];

  const isOn = (key: ContactFieldKey) => enabled.has(key);

  // Issue #383/ADR-0023: the relationship health score badge + its
  // facet-breakdown popover. One hook call / one Popover instance shared by
  // both the compact and wide layouts below (only one of the two layouts is
  // ever mounted at a time), following the same anchorEl pattern as the
  // export/actions menus above and ActivitiesPage.tsx's info popover.
  const {
    score,
    loading: scoreLoading,
    refreshScore,
  } = useContactScore(record.id, record.crm?.ambient);
  const [scoreAnchorEl, setScoreAnchorEl] = useState<HTMLElement | null>(null);
  // Issue #1797: non-null while the cadence-policy offer dialog is open.
  const [cadenceOffer, setCadenceOffer] = useState<CadencePolicyInput | null>(null);
  const scoreOpen = Boolean(scoreAnchorEl);
  const scorePopoverId = scoreOpen ? 'contact-score-popover' : undefined;
  const handleScoreBadgeClick = (e: MouseEvent<HTMLElement>) => setScoreAnchorEl(e.currentTarget);
  const handleScorePopoverClose = () => setScoreAnchorEl(null);
  // Issue #1797: persist the picker value, then refresh the score so the chip
  // and reason reflect the post-write server state. The server offers a
  // cadence policy when the contact had none.
  const handleTargetClosenessChange = async (value: string) => {
    if (!onSetTargetCloseness) return;
    const res = await onSetTargetCloseness(value === '' ? null : (value as TargetClosenessTier));
    if (!res) return;
    await refreshScore();
    if (res.cadence_policy_offer) setCadenceOffer(res.cadence_policy_offer);
  };
  const handleAcceptCadenceOffer = async (offer: CadencePolicyInput) => {
    if (!onAcceptCadenceOffer) return;
    await onAcceptCadenceOffer(offer);
    await refreshScore();
  };
  // Issue #383: the compact (narrow-layout) badge below is icon-only, not a
  // text Chip -- see that JSX's comment for why.
  const ScoreIcon = score ? healthBandIcon(score.band) : undefined;
  const scoreFacets: Array<{ key: string; i18nKey: string; facet: ContactScoreFacet }> = score
    ? [
        { key: 'recency', i18nKey: 'recency', facet: score.recency },
        { key: 'frequency', i18nKey: 'frequency', facet: score.frequency },
        { key: 'closeness', i18nKey: 'closeness', facet: score.closeness },
        { key: 'reach_out', i18nKey: 'reachOut', facet: score.reach_out },
        { key: 'last_updated', i18nKey: 'lastUpdated', facet: score.last_updated },
      ]
    : [];

  // #211: the avatar needs the name parts on their own; the rest of the
  // name-component assembly lives in the shared getContactDisplayName.
  const firstname = nameComponentValue(record.card?.name?.components, 'given') || '';
  const lastname = nameComponentValue(record.card?.name?.components, 'surname') || '';
  const kind = record.crm?.kind || '';
  const archived = record.archived;

  // Circle/tag editing state
  const [editingCircles, setEditingCircles] = useState(false);
  const [editingTags, setEditingTags] = useState(false);
  const [newCircleName, setNewCircleName] = useState('');
  const [newTagName, setNewTagName] = useState('');

  const displayName = getContactDisplayName(record);

  // Issue #1193: Card.Anniversaries[kind=death] IS the deceased state -- no
  // separate flag. formatBirthday reuses the same date-format preference the
  // birthday/anniversary fields below already render with.
  const { formatBirthday } = useDateFormat();
  const deathAnniversary = record.card?.anniversaries?.find((a) => a.kind === 'death');
  const dateOfDeathIso = deathAnniversary
    ? formatAnniversaryDate(deathAnniversary.date)
    : undefined;

  return (
    <Card sx={{ mb: 1.5 }}>
      <Dialog
        open={meDialogOpen}
        onClose={() => setMeDialogOpen(false)}
        aria-labelledby={meDialogTitleId}
        maxWidth="xs"
        fullWidth
      >
        <DialogTitle id={meDialogTitleId}>
          {isMe ? t('contactDetail.meDialog.unmarkTitle') : t('contactDetail.meDialog.markTitle')}
        </DialogTitle>
        <DialogContent>
          <DialogContentText>
            {isMe ? t('contactDetail.meDialog.unmarkBody') : t('contactDetail.meDialog.markBody')}
          </DialogContentText>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setMeDialogOpen(false)}>{t('common.cancel')}</Button>
          <Button
            variant="contained"
            onClick={() => {
              setMeDialogOpen(false);
              onToggleMe?.();
            }}
          >
            {isMe
              ? t('contactDetail.meDialog.unmarkConfirm')
              : t('contactDetail.meDialog.markConfirm')}
          </Button>
        </DialogActions>
      </Dialog>
      <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
        <Box
          sx={{
            display: 'flex',
            alignItems: { xs: 'flex-start' },
            // Issue #1782: below sm the avatar stacks above the name.
            flexDirection: { xs: 'column', sm: 'row' },
          }}
        >
          <Box
            sx={{
              position: 'relative',
              // #188: :focus-within reveals the badge once the button itself
              // is focused, not just on mouse hover -- opacity:0 alone stays
              // in the tab order, so without this a keyboard user tabbed onto
              // a control they could never see.
              '&:hover .camera-badge, &:focus-within .camera-badge': {
                opacity: 1,
              },
            }}
          >
            <ContactAvatar
              data-testid="contact-avatar"
              photo={profilePic}
              firstname={firstname}
              lastname={lastname}
              name={displayName}
              seed={String(record.id)}
              // MUI renders `src` as a plain <img> with no alt attribute at
              // all unless one is passed -- axe's image-alt rule (critical;
              // issue #259) flags that. The fallback-initial <Avatar>
              // children only render once the <img> itself fails to load, so
              // this alt text is what's actually announced while the photo
              // is showing.
              alt={
                firstname
                  ? t('profilePicture.altText', { name: firstname })
                  : t('profilePicture.altTextGeneric')
              }
              sx={{
                width: 90,
                height: 90,
                cursor: 'pointer',
                fontSize: '2rem',
                '&:hover': { opacity: 0.8 },
              }}
              onClick={onUploadProfilePicture}
            />
            <IconButton
              className="camera-badge"
              size="small"
              onClick={onUploadProfilePicture}
              aria-label={t('profilePicture.selectImage')}
              sx={{
                position: 'absolute',
                bottom: -4,
                right: -4,
                bgcolor: 'primary.main',
                color: 'white',
                // #188: was 22x22, under the 24x24 minimum (2.5.8).
                width: 24,
                height: 24,
                opacity: 0,
                transition: 'opacity 0.2s',
                '&:hover': { bgcolor: 'primary.dark' },
              }}
            >
              <CameraAltIcon sx={{ fontSize: 14 }} />
            </IconButton>
          </Box>
          <Box
            sx={{
              flex: 1,
              minWidth: 0,
              width: '100%',
              ml: { xs: 0, sm: 1.5 },
              mt: { xs: 1, sm: 0 },
            }}
          >
            {editingProfile ? (
              // Edit Mode
              <Box sx={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
                {isOn('prefix') && (
                  <TextField
                    label={t('contacts.prefix')}
                    value={profileValues.prefix}
                    onChange={(e) =>
                      onProfileValueChange({ ...profileValues, prefix: e.target.value })
                    }
                    size="small"
                  />
                )}
                <TextField
                  label={t('contactDetail.firstname')}
                  value={profileValues.firstname}
                  onChange={(e) =>
                    onProfileValueChange({ ...profileValues, firstname: e.target.value })
                  }
                  size="small"
                  required
                  autoFocus
                />
                {isOn('middle_name') && (
                  <TextField
                    label={t('contacts.middleName')}
                    value={profileValues.middle_name}
                    onChange={(e) =>
                      onProfileValueChange({ ...profileValues, middle_name: e.target.value })
                    }
                    size="small"
                  />
                )}
                <TextField
                  label={t('contactDetail.lastname')}
                  value={profileValues.lastname}
                  onChange={(e) =>
                    onProfileValueChange({ ...profileValues, lastname: e.target.value })
                  }
                  size="small"
                />
                {isOn('suffix') && (
                  <TextField
                    label={t('contacts.suffix')}
                    value={profileValues.suffix}
                    onChange={(e) =>
                      onProfileValueChange({ ...profileValues, suffix: e.target.value })
                    }
                    size="small"
                  />
                )}
                <TextField
                  label={t('contactDetail.nickname')}
                  value={profileValues.nickname}
                  onChange={(e) =>
                    onProfileValueChange({ ...profileValues, nickname: e.target.value })
                  }
                  size="small"
                />
                <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5, mt: 1 }}>
                  <Typography
                    variant="overline"
                    sx={{
                      color: 'text.secondary',
                      letterSpacing: 0.08,
                      fontSize: '0.72rem',
                    }}
                  >
                    {t('contactDetail.section.metadata')}
                  </Typography>
                </Box>
                <TextField
                  select
                  label={t('contactDetail.kind')}
                  value={profileValues.kind}
                  onChange={(e) => onProfileValueChange({ ...profileValues, kind: e.target.value })}
                  size="small"
                >
                  <MenuItem value="human">{t('contactDetail.human')}</MenuItem>
                  <MenuItem value="animal">{t('contactDetail.animal')}</MenuItem>
                </TextField>
                {isOn('cardKind') && (
                  <TextField
                    select
                    label={t('contacts.cardKindLabel')}
                    value={profileValues.cardKind}
                    onChange={(e) =>
                      onProfileValueChange({ ...profileValues, cardKind: e.target.value })
                    }
                    size="small"
                  >
                    <MenuItem value="">
                      <em>{t('common.none')}</em>
                    </MenuItem>
                    {(
                      ['individual', 'group', 'org', 'location', 'application', 'device'] as const
                    ).map((opt) => (
                      <MenuItem key={opt} value={opt}>
                        {t(`contacts.cardKind.${opt}`)}
                      </MenuItem>
                    ))}
                  </TextField>
                )}
                {isOn('language') && (
                  <LanguageField
                    value={profileValues.language}
                    onChange={(v) => onProfileValueChange({ ...profileValues, language: v })}
                    size="small"
                    fullWidth
                  />
                )}
                <Box sx={{ display: 'flex', gap: 1, justifyContent: 'flex-end' }}>
                  <Box sx={{ display: 'flex', gap: 1 }}>
                    <IconButton
                      size="small"
                      color="primary"
                      onClick={onSaveProfile}
                      aria-label={t('common.save')}
                    >
                      <SaveIcon />
                    </IconButton>
                    <IconButton
                      size="small"
                      onClick={onCancelEditProfile}
                      aria-label={t('common.cancel')}
                    >
                      <CloseIcon />
                    </IconButton>
                  </Box>
                </Box>
              </Box>
            ) : (
              // View Mode
              <>
                {(archived || deathAnniversary) && (
                  <Stack direction="row" spacing={1} sx={{ mb: 1, flexWrap: 'wrap' }}>
                    {archived && (
                      // T102/T62: neutral, matching the same badge on the
                      // contacts list. Archived is a state, not a warning
                      // condition.
                      <Chip label={t('contactDetail.archivedBadge')} color="default" size="small" />
                    )}
                    {deathAnniversary && (
                      // Issue #1193: neutral like Archived above -- deceased
                      // is a state, not a warning. The date of death is
                      // folded into the same chip label rather than a
                      // separate line, matching Archived's single-badge
                      // footprint.
                      <Chip
                        label={
                          dateOfDeathIso
                            ? `${t('contactDetail.deceasedBadge')} — ${formatBirthday(dateOfDeathIso)}`
                            : t('contactDetail.deceasedBadge')
                        }
                        color="default"
                        size="small"
                      />
                    )}
                  </Stack>
                )}
                {compactActions ? (
                  // T54: on narrow viewports the single MoreVertIcon menu button
                  // is absolutely positioned so it stays pinned to the upper-right
                  // corner regardless of how many lines the name wraps to.
                  <Box
                    sx={{
                      position: 'relative',
                      // #188: see the camera-badge focus-within comment above.
                      '&:hover .edit-icon, &:focus-within .edit-icon': {
                        opacity: 1,
                      },
                    }}
                  >
                    <Box
                      sx={{
                        display: 'flex',
                        alignItems: 'center',
                        // Issue #383: flexWrap so the isMe/health-score chips
                        // wrap onto their own line under the name on a narrow
                        // phone instead of squeezing the name (flexShrink:0
                        // below) into an unreadable, character-wrapped
                        // sliver -- reproduced at 390px with a long health
                        // band label ("Needs Attention"). name itself keeps
                        // no flexShrink override, so it takes the width it
                        // needs on its own line first.
                        flexWrap: 'wrap',
                        rowGap: 0.5,
                        pr: 5,
                      }}
                    >
                      {/* #2536: the contact's name is user content, never UI
                          copy — mark it so the pseudo-locale pass does not
                          report it as an untranslated string. */}
                      <Typography
                        id={nameHeadingId}
                        variant="h5"
                        component="h1"
                        data-user-content
                        sx={{
                          fontWeight: 500,
                          lineHeight: 1.2,
                          // Issue #1782: break between words, never mid-word;
                          // overflowWrap anywhere also shrank min-content.
                          overflowWrap: 'break-word',
                          wordBreak: 'normal',
                          // Issue #2684: a flex item will not shrink below its
                          // longest word, so a 120-character name (or one long
                          // unspaced word) ran under the edit pencil. min-width 0
                          // lets it shrink to the row; break-word then splits
                          // only the word that still does not fit.
                          minWidth: 0,
                          maxWidth: '100%',
                          hyphens: 'auto',
                        }}
                      >
                        {displayName}
                      </Typography>
                      {isMe && (
                        // T90: being yourself is not a status condition — neutral
                        // chip per T62.
                        <Chip
                          label={t('contactDetail.youBadge')}
                          color="default"
                          size="small"
                          sx={{ ml: 1, flexShrink: 0 }}
                        />
                      )}
                      {scoreLoading && (
                        // Issue #383: a same-sized circular placeholder for
                        // the icon-only badge below, not "render nothing" --
                        // an unsignaled pop-in once the badge arrives would
                        // shift this header's height after the page has
                        // already settled (e.g. mid an in-flight jump-nav
                        // scrollIntoView), which waitForLoading's own
                        // .MuiSkeleton-root check is built to wait out.
                        <Skeleton
                          variant="circular"
                          width={24}
                          height={24}
                          sx={{ ml: 0.5, flexShrink: 0 }}
                        />
                      )}
                      {score && ScoreIcon && (
                        // Issue #383/ADR-0023: relationship health badge --
                        // icon-only here (unlike the wide-layout Chip below),
                        // since a text Chip forced this row to wrap onto a
                        // second line (flexWrap above) for a longer band
                        // label like "Needs Attention", which grew this
                        // header tall enough to push an unrelated PanelCard
                        // button under the sticky jump-nav on narrow
                        // viewports (T45's a11y test, target-size). Shape,
                        // not just color, carries the status -- matches
                        // CadencePanel.tsx's own CheckCircleIcon/WarningIcon
                        // convention -- and fits inline without wrapping.
                        <IconButton
                          size="small"
                          onClick={handleScoreBadgeClick}
                          aria-label={t(`contactScore.badge.${score.band}`, score.band)}
                          aria-describedby={scorePopoverId}
                          sx={{ ml: 0.5, flexShrink: 0 }}
                        >
                          <ScoreIcon fontSize="small" color={healthBandChipColor(score.band)} />
                        </IconButton>
                      )}
                      {score?.target && (
                        // Issue #1797: target-closeness chip, immediately after
                        // the health badge. A sibling in this flex Box, never
                        // nested in a Typography (frontend trap #3). Clicking
                        // it opens the same score popover.
                        <Chip
                          label={t('targetCloseness.chip', {
                            tier: t(`targetCloseness.tier.${score.target.tier}`),
                            status: t(`targetCloseness.status.${score.target.status}`),
                          })}
                          color={healthBandChipColor(targetStatusBand(score.target.status))}
                          size="small"
                          variant="outlined"
                          onClick={handleScoreBadgeClick}
                          aria-describedby={scorePopoverId}
                          sx={{ ml: 1, flexShrink: 0 }}
                        />
                      )}
                      {onToggleFavorite && (
                        // Issue #173: always-visible star toggle.
                        <IconButton
                          size="small"
                          color="primary"
                          onClick={onToggleFavorite}
                          aria-label={
                            record.is_favorite
                              ? t('contactDetail.unfavoriteContact')
                              : t('contactDetail.favoriteContact')
                          }
                          sx={{ ml: 0.5, flexShrink: 0 }}
                        >
                          {record.is_favorite ? (
                            <StarIcon fontSize="small" />
                          ) : (
                            <StarBorderIcon fontSize="small" />
                          )}
                        </IconButton>
                      )}
                      {onAddActivity && (
                        // Issue #3809: add an activity without scrolling to the timeline.
                        <IconButton
                          size="small"
                          color="primary"
                          onClick={onAddActivity}
                          aria-label={t('contactDetail.addActivityQuick')}
                          sx={{ ml: 0.5, flexShrink: 0 }}
                        >
                          <SvgIcon fontSize="small">
                            <path d={mdiCalendarPlus} />
                          </SvgIcon>
                        </IconButton>
                      )}
                      <IconButton
                        className="edit-icon"
                        size="small"
                        color="primary"
                        onClick={onStartEditProfile}
                        aria-label={t('contactDetail.edit')}
                        aria-describedby={nameHeadingId}
                        sx={{
                          ml: 1,
                          opacity: 0,
                          transition: 'opacity 0.2s',
                          flexShrink: 0,
                          // #188: size="small" alone measured 22x22, under
                          // the 24x24 minimum (2.5.8).
                          minWidth: 24,
                          minHeight: 24,
                        }}
                      >
                        <EditIcon fontSize="small" />
                      </IconButton>
                    </Box>
                    <Box
                      sx={{
                        position: 'absolute',
                        top: 0,
                        right: 0,
                      }}
                    >
                      <IconButton
                        size="small"
                        aria-label={t('contactDetail.actions')}
                        aria-haspopup="menu"
                        aria-controls={actionsMenuOpen ? actionsMenuId : undefined}
                        aria-expanded={actionsMenuOpen ? 'true' : undefined}
                        onClick={(e) => setActionsMenuAnchor(e.currentTarget)}
                      >
                        <MoreVertIcon />
                      </IconButton>
                      <Menu
                        slotProps={{ list: { id: actionsMenuId } }}
                        anchorEl={actionsMenuAnchor}
                        open={actionsMenuOpen}
                        onClose={() => setActionsMenuAnchor(null)}
                      >
                        {renderOverflowItems(true)}
                      </Menu>
                    </Box>
                  </Box>
                ) : (
                  // On wide viewports, the buttons sit next to the name in normal
                  // flex flow. T54 keeps this layout unchanged — the flex-wrap here
                  // on wide screens rarely causes the wrap the ticket is about, and
                  // inline buttons cannot sensibly overlay the name the way a single
                  // icon can on narrow widths.
                  <Box
                    sx={{
                      display: 'flex',
                      alignItems: 'flex-start',
                      justifyContent: 'space-between',
                      flexWrap: 'wrap',
                      gap: 0.5,
                      // #188: see the camera-badge focus-within comment above.
                      '&:hover .edit-icon, &:focus-within .edit-icon': {
                        opacity: 1,
                      },
                    }}
                  >
                    <Box
                      sx={{
                        display: 'flex',
                        alignItems: 'center',
                        // Issue #383: see the compact-layout flexWrap
                        // comment above -- defensive here too, since the
                        // outer row's own flexWrap only wraps this whole
                        // name group as one unit against the actions box,
                        // not its own children against each other.
                        flexWrap: 'wrap',
                        rowGap: 0.5,
                      }}
                    >
                      {/* #2536: the contact's name is user content, never UI
                          copy — mark it so the pseudo-locale pass does not
                          report it as an untranslated string. */}
                      <Typography
                        id={nameHeadingId}
                        variant="h5"
                        component="h1"
                        data-user-content
                        sx={{
                          fontWeight: 500,
                          lineHeight: 1.2,
                          // Issue #1782: break between words, never mid-word;
                          // overflowWrap anywhere also shrank min-content.
                          overflowWrap: 'break-word',
                          wordBreak: 'normal',
                          // Issue #2684: a flex item will not shrink below its
                          // longest word, so a 120-character name (or one long
                          // unspaced word) ran under the edit pencil. min-width 0
                          // lets it shrink to the row; break-word then splits
                          // only the word that still does not fit.
                          minWidth: 0,
                          maxWidth: '100%',
                          hyphens: 'auto',
                        }}
                      >
                        {displayName}
                      </Typography>
                      {isMe && (
                        // T90: see the compact-layout badge above.
                        <Chip
                          label={t('contactDetail.youBadge')}
                          color="default"
                          size="small"
                          sx={{ ml: 1, flexShrink: 0 }}
                        />
                      )}
                      {scoreLoading && (
                        // Issue #383: see the compact-layout skeleton above.
                        <Skeleton
                          variant="rounded"
                          width={90}
                          height={24}
                          sx={{ ml: 1, flexShrink: 0, borderRadius: 2 }}
                        />
                      )}
                      {score && (
                        // Issue #383/ADR-0023: see the compact-layout badge above.
                        <Chip
                          label={t(`contactScore.badge.${score.band}`, score.band)}
                          color={healthBandChipColor(score.band)}
                          size="small"
                          onClick={handleScoreBadgeClick}
                          aria-describedby={scorePopoverId}
                          sx={{ ml: 1, flexShrink: 0 }}
                        />
                      )}
                      {score?.target && (
                        // Issue #1797: see the compact-layout target chip above.
                        <Chip
                          label={t('targetCloseness.chip', {
                            tier: t(`targetCloseness.tier.${score.target.tier}`),
                            status: t(`targetCloseness.status.${score.target.status}`),
                          })}
                          color={healthBandChipColor(targetStatusBand(score.target.status))}
                          size="small"
                          variant="outlined"
                          onClick={handleScoreBadgeClick}
                          aria-describedby={scorePopoverId}
                          sx={{ ml: 1, flexShrink: 0 }}
                        />
                      )}
                      {onToggleFavorite && (
                        // Issue #173: see the compact-layout star above.
                        <IconButton
                          size="small"
                          color="primary"
                          onClick={onToggleFavorite}
                          aria-label={
                            record.is_favorite
                              ? t('contactDetail.unfavoriteContact')
                              : t('contactDetail.favoriteContact')
                          }
                          sx={{ ml: 0.5, flexShrink: 0 }}
                        >
                          {record.is_favorite ? (
                            <StarIcon fontSize="small" />
                          ) : (
                            <StarBorderIcon fontSize="small" />
                          )}
                        </IconButton>
                      )}
                      {onAddActivity && (
                        // Issue #3809: add an activity without scrolling to the timeline.
                        <IconButton
                          size="small"
                          color="primary"
                          onClick={onAddActivity}
                          aria-label={t('contactDetail.addActivityQuick')}
                          sx={{ ml: 0.5, flexShrink: 0 }}
                        >
                          <SvgIcon fontSize="small">
                            <path d={mdiCalendarPlus} />
                          </SvgIcon>
                        </IconButton>
                      )}
                      <IconButton
                        className="edit-icon"
                        size="small"
                        color="primary"
                        onClick={onStartEditProfile}
                        aria-label={t('contactDetail.edit')}
                        aria-describedby={nameHeadingId}
                        sx={{
                          ml: 1,
                          opacity: 0,
                          transition: 'opacity 0.2s',
                          flexShrink: 0,
                          // #188: see the compact-layout pencil above.
                          minWidth: 24,
                          minHeight: 24,
                        }}
                      >
                        <EditIcon fontSize="small" />
                      </IconButton>
                    </Box>
                    <Box sx={{ display: 'flex', gap: 1, flexWrap: 'wrap' }}>
                      {archived ? (
                        onUnarchiveContact && (
                          // T102: no explicit color. Archive/unarchive are
                          // reversible state changes, so they take the neutral
                          // outlined treatment (matching BulkActionsBar);
                          // warning/error stay reserved for destructive or
                          // irreversible actions like delete.
                          <Button
                            variant="outlined"
                            size="small"
                            startIcon={<UnarchiveIcon />}
                            onClick={onUnarchiveContact}
                          >
                            {t('contactDetail.unarchive')}
                          </Button>
                        )
                      ) : (
                        <>
                          {/* Issue #1782: three primary actions stay inline;
                              everything else lives in the "More" menu below
                              (Delete last of the actions, behind a divider;
                              "This is me" follows it, #2192). */}
                          {onStayInTouch && (
                            <Button
                              variant="outlined"
                              size="small"
                              startIcon={<AutoModeIcon />}
                              onClick={onStayInTouch}
                              sx={{ whiteSpace: 'nowrap' }}
                            >
                              {t('contactDetail.stayInTouch')}
                            </Button>
                          )}
                          {onPrepView && (
                            <Tooltip title={t('prep.entryTooltip')} describeChild>
                              <Button
                                variant="outlined"
                                size="small"
                                startIcon={
                                  <SvgIcon>
                                    <path d={mdiNoteMultipleOutline} />
                                  </SvgIcon>
                                }
                                onClick={onPrepView}
                                sx={{ whiteSpace: 'nowrap' }}
                              >
                                {t('prep.title')}
                              </Button>
                            </Tooltip>
                          )}
                          {onShareContact && (
                            <Button
                              variant="outlined"
                              size="small"
                              startIcon={<ShareIcon />}
                              onClick={onShareContact}
                              sx={{ whiteSpace: 'nowrap' }}
                            >
                              {t('contactShares.shareDialog.title')}
                            </Button>
                          )}
                          <Button
                            variant="outlined"
                            size="small"
                            startIcon={<MoreVertIcon />}
                            aria-haspopup="menu"
                            aria-controls={actionsMenuOpen ? actionsMenuId : undefined}
                            aria-expanded={actionsMenuOpen ? 'true' : undefined}
                            onClick={(e) => setActionsMenuAnchor(e.currentTarget)}
                            sx={{ whiteSpace: 'nowrap' }}
                          >
                            {t('contactDetail.moreActions')}
                          </Button>
                          <Menu
                            slotProps={{ list: { id: actionsMenuId } }}
                            anchorEl={actionsMenuAnchor}
                            open={actionsMenuOpen}
                            onClose={() => setActionsMenuAnchor(null)}
                          >
                            {renderOverflowItems(false)}
                          </Menu>
                        </>
                      )}
                    </Box>
                  </Box>
                )}
                {kind === 'animal' && (
                  <Typography
                    variant="body2"
                    sx={{
                      color: 'text.secondary',
                      mt: 0.25,
                    }}
                  >
                    {t(`contactDetail.${kind}`)}
                  </Typography>
                )}
              </>
            )}

            {/* Issue #383/ADR-0023: relationship health score facet
                breakdown -- shared by both the compact and wide layouts'
                badges above, since only one layout is ever mounted at a
                time. Pattern copied from ActivitiesPage.tsx's info popover. */}
            <Popover
              id={scorePopoverId}
              open={scoreOpen}
              anchorEl={scoreAnchorEl}
              onClose={handleScorePopoverClose}
              anchorOrigin={{ vertical: 'bottom', horizontal: 'left' }}
            >
              <Box sx={{ p: 2, maxWidth: 320 }}>
                <Typography variant="subtitle2" gutterBottom>
                  {t('contactScore.popoverTitle')}
                </Typography>
                {score?.ambient && (
                  <Box sx={{ mb: 1.5 }}>
                    <AmbientExplanation reason={score.ambient_reason} variant="caption" />
                  </Box>
                )}
                <Stack spacing={1.5}>
                  {scoreFacets.map(({ key, i18nKey, facet }) => (
                    <Box key={key}>
                      <Typography variant="body2" sx={{ fontWeight: 500 }}>
                        {t(`contactScore.facets.${i18nKey}`)}
                      </Typography>
                      <Typography variant="caption" sx={{ color: 'text.secondary' }}>
                        {formatScoreReason(t, facet, i18n.language)}
                      </Typography>
                    </Box>
                  ))}
                </Stack>
                {onSetTargetCloseness && (
                  // Issue #1797: target-closeness picker at the bottom of the
                  // existing score breakdown popover.
                  <>
                    <Divider sx={{ my: 2 }} />
                    <TextField
                      select
                      fullWidth
                      size="small"
                      label={t('targetCloseness.label')}
                      value={record.crm?.target_closeness ?? ''}
                      onChange={(e) => void handleTargetClosenessChange(e.target.value)}
                    >
                      <MenuItem value="">{t('targetCloseness.none')}</MenuItem>
                      {TARGET_CLOSENESS_TIERS.map((tier) => (
                        <MenuItem key={tier} value={tier}>
                          {t(`targetCloseness.tier.${tier}`)}
                        </MenuItem>
                      ))}
                    </TextField>
                    {score?.target && (
                      <Typography
                        variant="caption"
                        sx={{ color: 'text.secondary', display: 'block', mt: 1 }}
                      >
                        {formatScoreReason(t, score.target, i18n.language)}
                      </Typography>
                    )}
                  </>
                )}
              </Box>
            </Popover>

            <CadenceOfferDialog
              open={cadenceOffer !== null}
              contactName={displayName}
              offer={cadenceOffer}
              onAccept={handleAcceptCadenceOffer}
              onClose={() => setCadenceOffer(null)}
            />

            {/* Circles Section */}
            {/* #188: see the camera-badge focus-within comment above. */}
            <Box sx={{ mt: 1, '&:hover .edit-icon, &:focus-within .edit-icon': { opacity: 1 } }}>
              <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5, mb: 0.5 }}>
                <GroupIcon fontSize="small" color="action" />
                <Typography
                  id={circlesLabelId}
                  variant="caption"
                  sx={{
                    color: 'text.secondary',
                  }}
                >
                  {t('contactDetail.circles')}
                </Typography>
                {/* T89: ml:1 + flexShrink:0, matching the Name field's pencil
                    below -- ml:'auto' pushed this to the far right edge of the
                    header card, hundreds of px from the label and chips it
                    edits on a wide viewport. */}
                <IconButton
                  className="edit-icon"
                  size="small"
                  color="primary"
                  onClick={() => setEditingCircles(!editingCircles)}
                  aria-label={t('contactDetail.edit')}
                  aria-describedby={circlesLabelId}
                  sx={{
                    ml: 1,
                    flexShrink: 0,
                    opacity: 0,
                    transition: 'opacity 0.2s',
                    minWidth: 24,
                    minHeight: 24,
                  }}
                >
                  <EditIcon fontSize="small" />
                </IconButton>
              </Box>

              {editingCircles ? (
                <Box>
                  <Stack
                    direction="row"
                    spacing={1}
                    sx={{
                      flexWrap: 'wrap',
                      gap: 1,
                      mb: 1,
                    }}
                  >
                    {contactCircles.length > 0 ? (
                      contactCircles.map((c) => (
                        <Chip
                          key={c.id}
                          label={c.name}
                          size="small"
                          icon={<GroupIcon />}
                          onDelete={() => onRemoveCircle(c)}
                        />
                      ))
                    ) : (
                      <Typography
                        variant="caption"
                        sx={{
                          color: 'text.secondary',
                        }}
                      >
                        {t('contactDetail.noCircles')}
                      </Typography>
                    )}
                  </Stack>
                  <Stack
                    direction="row"
                    spacing={1}
                    sx={{
                      flexWrap: 'wrap',
                      gap: 1,
                      mt: 1,
                    }}
                  >
                    <Autocomplete
                      size="small"
                      options={allCircles.filter(
                        (c) => !contactCircles.find((cc) => cc.id === c.id),
                      )}
                      getOptionLabel={(c) => c.name}
                      value={null}
                      onChange={(_, value) => {
                        if (value) onAddCircle(value);
                      }}
                      blurOnSelect
                      sx={{ minWidth: { xs: '100%', sm: 200 } }}
                      renderInput={(params) => (
                        <TextField {...params} label={t('contacts.selectCircle')} size="small" />
                      )}
                    />
                    <TextField
                      size="small"
                      placeholder={t('contactDetail.newCircle')}
                      value={newCircleName}
                      onChange={(e) => setNewCircleName(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' && newCircleName.trim()) {
                          onAddCircle({
                            id: '',
                            created_at: '',
                            updated_at: '',
                            name: newCircleName.trim(),
                          });
                          setNewCircleName('');
                        }
                      }}
                      sx={{ flexGrow: 1, minWidth: 0 }}
                    />
                    <Button
                      size="small"
                      variant="contained"
                      disabled={!newCircleName.trim()}
                      aria-describedby={circlesLabelId}
                      onClick={() => {
                        onAddCircle({
                          id: '',
                          created_at: '',
                          updated_at: '',
                          name: newCircleName.trim(),
                        });
                        setNewCircleName('');
                      }}
                    >
                      {t('contactDetail.add')}
                    </Button>
                  </Stack>
                </Box>
              ) : (
                <Stack
                  direction="row"
                  spacing={1}
                  sx={{
                    flexWrap: 'wrap',
                    gap: 1,
                  }}
                >
                  {contactCircles.length > 0 ? (
                    contactCircles.map((c) => (
                      <Chip key={c.id} label={c.name} size="small" icon={<GroupIcon />} />
                    ))
                  ) : (
                    <Typography
                      variant="caption"
                      sx={{
                        color: 'text.secondary',
                      }}
                    >
                      {t('contactDetail.noCircles')}
                    </Typography>
                  )}
                </Stack>
              )}
            </Box>

            {/* Tags Section */}
            {/* #188: see the circles section's focus-within comment above. */}
            <Box sx={{ mt: 1.5, '&:hover .edit-icon, &:focus-within .edit-icon': { opacity: 1 } }}>
              <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5, mb: 0.5 }}>
                <LocalOfferIcon fontSize="small" color="action" />
                <Typography
                  id={tagsLabelId}
                  variant="caption"
                  sx={{
                    color: 'text.secondary',
                  }}
                >
                  {t('contactDetail.tags')}
                </Typography>
                {/* T89: see the circles pencil above. */}
                <IconButton
                  className="edit-icon"
                  size="small"
                  color="primary"
                  onClick={() => setEditingTags(!editingTags)}
                  aria-label={t('contactDetail.edit')}
                  aria-describedby={tagsLabelId}
                  sx={{
                    ml: 1,
                    flexShrink: 0,
                    opacity: 0,
                    transition: 'opacity 0.2s',
                    minWidth: 24,
                    minHeight: 24,
                  }}
                >
                  <EditIcon fontSize="small" />
                </IconButton>
              </Box>

              {editingTags ? (
                <Box>
                  <Stack
                    direction="row"
                    spacing={1}
                    sx={{
                      flexWrap: 'wrap',
                      gap: 1,
                      mb: 1,
                    }}
                  >
                    {contactTags.length > 0 ? (
                      contactTags.map((t) => (
                        <Chip
                          key={t.id}
                          label={t.name}
                          size="small"
                          icon={<LocalOfferIcon />}
                          onDelete={() => onRemoveTag(t)}
                        />
                      ))
                    ) : (
                      <Typography
                        variant="caption"
                        sx={{
                          color: 'text.secondary',
                        }}
                      >
                        {t('contactDetail.noTags')}
                      </Typography>
                    )}
                  </Stack>
                  <Stack
                    direction="row"
                    spacing={1}
                    sx={{
                      flexWrap: 'wrap',
                      gap: 1,
                      mt: 1,
                    }}
                  >
                    <Autocomplete
                      size="small"
                      options={allTags.filter((t) => !contactTags.find((ct) => ct.id === t.id))}
                      getOptionLabel={(t) => t.name}
                      value={null}
                      onChange={(_, value) => {
                        if (value) onAddTag(value);
                      }}
                      blurOnSelect
                      sx={{ minWidth: { xs: '100%', sm: 200 } }}
                      renderInput={(params) => (
                        <TextField {...params} label={t('contactDetail.selectTag')} size="small" />
                      )}
                    />
                    <TextField
                      size="small"
                      placeholder={t('contactDetail.newTag')}
                      value={newTagName}
                      onChange={(e) => setNewTagName(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' && newTagName.trim()) {
                          onAddTag({
                            id: '',
                            created_at: '',
                            updated_at: '',
                            name: newTagName.trim(),
                          });
                          setNewTagName('');
                        }
                      }}
                      sx={{ flexGrow: 1, minWidth: 0 }}
                    />
                    <Button
                      size="small"
                      variant="contained"
                      disabled={!newTagName.trim()}
                      aria-describedby={tagsLabelId}
                      onClick={() => {
                        onAddTag({
                          id: '',
                          created_at: '',
                          updated_at: '',
                          name: newTagName.trim(),
                        });
                        setNewTagName('');
                      }}
                    >
                      {t('contactDetail.add')}
                    </Button>
                  </Stack>
                </Box>
              ) : (
                <Stack
                  direction="row"
                  spacing={1}
                  sx={{
                    flexWrap: 'wrap',
                    gap: 1,
                  }}
                >
                  {contactTags.length > 0 ? (
                    contactTags.map((t) => (
                      <Chip key={t.id} label={t.name} size="small" icon={<LocalOfferIcon />} />
                    ))
                  ) : (
                    <Typography
                      variant="caption"
                      sx={{
                        color: 'text.secondary',
                      }}
                    >
                      {t('contactDetail.noTags')}
                    </Typography>
                  )}
                </Stack>
              )}
            </Box>
          </Box>
        </Box>
      </CardContent>
    </Card>
  );
}
