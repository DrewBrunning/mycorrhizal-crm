import { mdiNoteOutline, mdiNotePlusOutline } from '@mdi/js';
import EditIcon from '@mui/icons-material/Edit';
import InfoOutlinedIcon from '@mui/icons-material/InfoOutlined';
import ShareIcon from '@mui/icons-material/Share';
import {
  Timeline,
  TimelineConnector,
  TimelineContent,
  TimelineDot,
  TimelineItem,
  TimelineOppositeContent,
  TimelineSeparator,
} from '@mui/lab';
import {
  Box,
  Button,
  Chip,
  IconButton,
  Paper,
  Popover,
  SvgIcon,
  TextField,
  ToggleButton,
  ToggleButtonGroup,
  Typography,
} from '@mui/material';
import { type MouseEvent, useEffect, useId, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link as RouterLink, useSearchParams } from 'react-router';
import { createUnassignedNote, deleteNote, type Note, updateNote } from './api/notes';
import AddNoteDialog from './components/AddNoteDialog';
import DateField from './components/DateField';
import EditTimelineItemDialog from './components/EditTimelineItemDialog';
import FormattedDate from './components/FormattedDate';
import ImageGallery, { noteImageGalleryApi } from './components/ImageGallery';
import LoadError from './components/LoadError';
import { ListSkeleton } from './components/LoadingSkeletons';
import MarkdownText from './components/MarkdownText';
import PageHeader from './components/PageHeader';
import StandingShareDialog from './components/StandingShareDialog';
import { useAnnouncer } from './context/AnnouncerContext';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { useNotes } from './hooks/useNotes';
import { useRecordConflict } from './hooks/useRecordConflict';
import { handleError } from './utils/errorHandler';
import { itemLabel } from './utils/itemLabel';
import { calendarDateOnly } from './utils/localDate';

const NotesPage: React.FC = () => {
  const { t } = useTranslation();
  // #2920: row ids for aria-describedby, unique per page instance.
  const rowIdPrefix = useId();
  useDocumentTitle(t('nav.notes'));
  const { announce } = useAnnouncer();
  // #2174: the global search deep-links here with ?search=<query>.
  const [searchParams] = useSearchParams();
  const urlSearch = searchParams.get('search') ?? '';
  const [searchInput, setSearchInput] = useState(urlSearch);
  const [debouncedSearch, setDebouncedSearch] = useState(urlSearch);

  // #4144: the URL drives the field whenever its search value changes (for
  // example clicking the Notes nav link or moving between deep-links). Apply
  // the new term immediately so the list never sends the previous URL's term
  // while the typing debounce is pending.
  useEffect(() => {
    setSearchInput(urlSearch);
    setDebouncedSearch(urlSearch);
  }, [urlSearch]);

  // Typing still debounces before the term reaches the list query; typing does
  // not write the URL (#2174).
  useEffect(() => {
    const timeoutId = window.setTimeout(() => {
      setDebouncedSearch(searchInput);
    }, 400);
    return () => {
      window.clearTimeout(timeoutId);
    };
  }, [searchInput]);
  const [fromDate, setFromDate] = useState('');
  const [toDate, setToDate] = useState('');
  // #2180: every note by default, like Activities; 'unfiled' is the inbox view.
  const [scope, setScope] = useState<'all' | 'unfiled'>('all');
  // Standing share (ADR 0042, #2292): the note whose Share dialog is open.
  const [sharingNote, setSharingNote] = useState<Note | null>(null);
  const NOTES_PER_PAGE = 25;

  // T17: cursor pagination — a "load more" button appends the next_cursor page.
  // There is no page number or exact total anymore. Each note shows its own date,
  // so the list pages by (date, id) (#2744; the default pages by last edit, which
  // put an old note someone just edited at the top). The sort never changes for
  // this list, so a cursor is always used with the sort that issued it.
  const notesParams = useMemo(
    () => ({
      limit: NOTES_PER_PAGE,
      search: debouncedSearch.trim() || undefined,
      fromDate: fromDate || undefined,
      toDate: toDate || undefined,
      scope,
      includeContacts: true,
      sort: 'date' as const,
    }),
    [debouncedSearch, fromDate, toDate, scope],
  );

  const {
    notes,
    nextCursor,
    total: noteTotal,
    loading,
    error,
    refetch,
    loadMore,
  } = useNotes(undefined, notesParams);

  // #211: result-count announcement, once per settled fetch.
  useEffect(() => {
    // A failed load is announced by LoadError's role="alert"; "0 results" would be a lie.
    if (!loading && !error) announce(t('common.resultsCount', { count: notes.length }));
  }, [loading, error, notes.length, announce, t]);
  const [addDialogOpen, setAddDialogOpen] = useState(false);
  const [editingNote, setEditingNote] = useState<Note | null>(null);
  const [editValues, setEditValues] = useState<{
    noteContent?: string;
    noteDate?: string;
    noteContactId?: number;
    noteContactName?: string;
  }>({});
  const [infoAnchorEl, setInfoAnchorEl] = useState<HTMLElement | null>(null);
  const infoOpen = Boolean(infoAnchorEl);
  const infoPopoverId = infoOpen ? 'notes-info-popover' : undefined;

  const handleSearchChange = (value: string) => {
    setSearchInput(value);
  };

  const handleFromDateChange = (value: string) => {
    setFromDate(value);
  };

  const handleToDateChange = (value: string) => {
    setToDate(value);
  };

  const handleAddNote = () => {
    setAddDialogOpen(true);
  };

  const handleNoteSave = async (
    content: string,
    date: string,
    contactId?: number,
    awaitingImages?: boolean,
  ) => {
    try {
      const created = await createUnassignedNote({
        content,
        date: new Date(date).toISOString(),
        contact_id: contactId,
        awaiting_images: awaitingImages,
      });
      setAddDialogOpen(false);
      void refetch();
      return created;
    } catch (err) {
      handleError(err, { operation: 'creating note' });
      throw err;
    }
  };

  const handleEditClick = (note: Note) => {
    setEditingNote(note);
    setEditValues({
      noteContent: note.content || '',
      // Stored value (saved at 00:00Z), so UTC date is right here; unlike the "today" defaults, see utils/localDate.ts (#1727).
      noteDate: note.date ? new Date(note.date).toISOString().split('T')[0] : '',
      noteContactId: note.contact_id ?? undefined,
      noteContactName: note.contact?.firstname
        ? `${note.contact.firstname} ${note.contact.lastname ?? ''}`.trim()
        : undefined,
    });
  };

  // ADR 0008: a 412 means the note changed elsewhere since the edit began.
  const { handleConflict, conflictDialog } = useRecordConflict(() => {
    setEditingNote(null);
    setEditValues({});
    void refetch();
  });

  const handleSaveEdit = async (note: Note) => {
    try {
      await updateNote(
        note.ID,
        {
          // handleEditClick always seeds noteContent; empty is valid for an image-only note.
          content: editValues.noteContent as string,
          date: editValues.noteDate
            ? new Date(editValues.noteDate).toISOString()
            : new Date().toISOString(),
          contact_id: editValues.noteContactId ?? null,
        },
        note.revision,
      );
      setEditingNote(null);
      setEditValues({});
      void refetch();
    } catch (err) {
      if (handleConflict(err)) return;
      handleError(err, { operation: 'updating note' });
    }
  };

  const handleCancelEdit = () => {
    setEditingNote(null);
    setEditValues({});
  };

  const handleDeleteNote = async () => {
    if (!editingNote) return;

    try {
      await deleteNote(editingNote.ID, editingNote.revision);
      setEditingNote(null);
      setEditValues({});
      void refetch();
    } catch (err) {
      if (handleConflict(err)) return;
      handleError(err, { operation: 'deleting note' });
    }
  };

  const handleInfoClick = (event: MouseEvent<HTMLElement>) => {
    setInfoAnchorEl(event.currentTarget);
  };

  const handleInfoClose = () => {
    setInfoAnchorEl(null);
  };

  const isInitialLoading = loading && notes.length === 0;
  const hasFilters = searchInput.trim().length > 0 || fromDate || toDate;

  return (
    <Box sx={{ maxWidth: 1200, mx: 'auto', mt: 2, p: 2 }}>
      {conflictDialog}
      <PageHeader
        sx={{ mb: 2 }}
        leading={
          <>
            <Typography variant="h5" component="h1">
              {t('notes.title')}
            </Typography>
            {/* Count of the active filter from the server's `total`, not
                notes.length -- the latter is the loaded page, so this
                under-counted anyone with more than one page and then grew as
                they clicked "Load more". */}
            {!error && (
              <Chip
                label={noteTotal}
                size="small"
                color={noteTotal > 0 ? 'primary' : 'default'}
                variant={noteTotal > 0 ? 'filled' : 'outlined'}
              />
            )}
            <IconButton
              size="small"
              aria-describedby={infoPopoverId}
              aria-label={t('common.infoAbout', { name: t('notes.title') })}
              onClick={handleInfoClick}
            >
              <InfoOutlinedIcon fontSize="small" />
            </IconButton>
          </>
        }
        actions={
          <Button
            variant="contained"
            color="primary"
            startIcon={
              <SvgIcon>
                <path d={mdiNotePlusOutline} />
              </SvgIcon>
            }
            onClick={handleAddNote}
          >
            {t('notes.addNote')}
          </Button>
        }
      />
      <Popover
        id={infoPopoverId}
        open={infoOpen}
        anchorEl={infoAnchorEl}
        onClose={handleInfoClose}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'left' }}
      >
        <Box sx={{ p: 2, maxWidth: 320 }}>
          <Typography variant="body2">{t('notes.info')}</Typography>
        </Box>
      </Popover>

      <Paper sx={{ p: 1.5, mb: 2 }}>
        <Box
          sx={{
            display: 'flex',
            gap: 2,
            flexWrap: 'wrap',
          }}
        >
          <TextField
            size="small"
            label={t('notes.search')}
            value={searchInput}
            onChange={(e) => handleSearchChange(e.target.value)}
            variant="outlined"
            sx={{ flex: 1, minWidth: 200 }}
          />
          <ToggleButtonGroup
            exclusive
            color="primary"
            size="small"
            value={scope}
            aria-label={t('notes.filterLabel')}
            onChange={(_e, next: 'all' | 'unfiled' | null) => {
              if (next) setScope(next);
            }}
          >
            {/* The unselected label is text.secondary (MUI's default action.active
                fails AA on the surface); the selected state is the theme's opaque
                action.selected plus a primary bottom border (#3100). */}
            <ToggleButton value="all" sx={{ color: 'text.secondary' }}>
              {t('notes.filterAll')}
            </ToggleButton>
            <ToggleButton value="unfiled" sx={{ color: 'text.secondary' }}>
              {t('notes.filterUnfiled')}
            </ToggleButton>
          </ToggleButtonGroup>
          <DateField
            label={t('notes.fromDate')}
            value={fromDate}
            onChange={handleFromDateChange}
            sx={{ width: 160 }}
          />
          <DateField
            label={t('notes.toDate')}
            value={toDate}
            onChange={handleToDateChange}
            sx={{ width: 160 }}
          />
        </Box>
      </Paper>

      {error && <LoadError message={error} onRetry={() => void refetch()} sx={{ mb: 2 }} />}

      {isInitialLoading ? (
        <ListSkeleton count={8} />
      ) : notes.length === 0 && error ? null : notes.length === 0 ? (
        <Paper data-testid="notes-empty" sx={{ p: 3, textAlign: 'center' }}>
          <Typography
            variant="body1"
            sx={{
              color: 'text.secondary',
            }}
          >
            {hasFilters
              ? t('notes.noResults')
              : scope === 'all'
                ? t('notes.noNotesAll')
                : t('notes.noNotes')}
          </Typography>
          {/* #3164: an empty notebook repeats the header's create action; an
              empty Unfiled inbox or filtered result does not. */}
          {!hasFilters && scope === 'all' && (
            <Button
              variant="contained"
              startIcon={
                <SvgIcon>
                  <path d={mdiNotePlusOutline} />
                </SvgIcon>
              }
              onClick={handleAddNote}
              sx={{ mt: 2, minHeight: 44 }}
            >
              {t('notes.addFirstNote')}
            </Button>
          )}
        </Paper>
      ) : (
        <Timeline
          position="right"
          sx={{
            // #2704: side by side, the date column left the note card only
            // ~84px at 320px, so its text had nowhere to go. On phones stack
            // the date above the card and drop the marker rail instead.
            '@media (max-width:599.95px)': {
              '& .MuiTimelineItem-root': { flexDirection: 'column', minHeight: 0 },
              '& .MuiTimelineOppositeContent-root': {
                flex: 'none',
                marginRight: 0,
                paddingBottom: 0,
                textAlign: 'left',
              },
              '& .MuiTimelineSeparator-root': { display: 'none' },
              '& .MuiTimelineContent-root': { flex: 'none', width: '100%' },
            },
          }}
        >
          {notes.map((note, index) => (
            <TimelineItem key={note.ID}>
              <TimelineOppositeContent
                sx={{
                  color: 'text.secondary',
                  flex: 0.2,
                }}
              >
                <Typography variant="body2" id={`${rowIdPrefix}-${note.ID}-date`}>
                  <FormattedDate value={calendarDateOnly(note.date)} />
                </Typography>
              </TimelineOppositeContent>
              <TimelineSeparator>
                <TimelineDot color="primary">
                  <SvgIcon>
                    <path d={mdiNoteOutline} />
                  </SvgIcon>
                </TimelineDot>
                {index < notes.length - 1 && <TimelineConnector />}
              </TimelineSeparator>
              <TimelineContent sx={{ flex: 0.8, minWidth: 0 }}>
                <Paper
                  sx={{
                    p: 2,
                    // #196: :focus-within reveals the actions once a button
                    // inside is keyboard-focused, not just on mouse hover.
                    '&:hover .edit-actions, &:focus-within .edit-actions': {
                      opacity: 1,
                    },
                  }}
                >
                  <Box>
                    <Box
                      sx={{
                        display: 'flex',
                        justifyContent: 'space-between',
                        alignItems: 'flex-start',
                      }}
                    >
                      <Box sx={{ flex: 1, minWidth: 0 }}>
                        <MarkdownText text={note.content} />
                        <ImageGallery
                          ownerId={note.ID}
                          api={noteImageGalleryApi}
                          i18nPrefix="noteImages"
                          editable
                          onChanged={() => void refetch()}
                          describedBy={`${rowIdPrefix}-${note.ID}-date`}
                        />
                      </Box>
                      <Box
                        className="edit-actions"
                        sx={{ opacity: 0, transition: 'opacity 0.2s', display: 'flex', gap: 1 }}
                      >
                        {note.uuid && (
                          <IconButton
                            size="small"
                            onClick={() => setSharingNote(note)}
                            aria-describedby={`${rowIdPrefix}-${note.ID}-date`}
                            aria-label={t('standingShares.shareNoteNamed', {
                              name: itemLabel(note.content),
                            })}
                          >
                            <ShareIcon fontSize="small" />
                          </IconButton>
                        )}
                        <IconButton
                          size="small"
                          onClick={() => handleEditClick(note)}
                          aria-describedby={`${rowIdPrefix}-${note.ID}-date`}
                          aria-label={t('contactDetail.editNoteNamed', {
                            name: itemLabel(note.content),
                          })}
                        >
                          <EditIcon fontSize="small" />
                        </IconButton>
                      </Box>
                    </Box>
                    {note.contact_id != null && note.contact?.firstname && (
                      <Box sx={{ mt: 1, display: 'flex', flexWrap: 'wrap', gap: 0.5 }}>
                        <Chip
                          label={`${note.contact.firstname} ${note.contact.lastname ?? ''}`.trim()}
                          size="small"
                          variant="outlined"
                          component={RouterLink}
                          to={`/contacts/${note.contact_id}`}
                          clickable
                          // Issue #2704: a Chip never wraps, so a long name made the
                          // card (and the page) wider than a phone. Let it wrap.
                          sx={{
                            maxWidth: '100%',
                            height: 'auto',
                            '& .MuiChip-label': {
                              whiteSpace: 'normal',
                              overflowWrap: 'anywhere',
                            },
                          }}
                        />
                      </Box>
                    )}
                  </Box>
                </Paper>
              </TimelineContent>
            </TimelineItem>
          ))}
        </Timeline>
      )}

      {nextCursor && (
        <Box
          sx={{
            display: 'flex',
            justifyContent: 'center',
            mt: 3,
          }}
        >
          <Button variant="outlined" onClick={() => void loadMore()} disabled={loading}>
            {t('common.loadMore')}
          </Button>
        </Box>
      )}

      {sharingNote?.uuid && (
        <StandingShareDialog
          open
          onClose={() => setSharingNote(null)}
          entityType="note"
          entityId={sharingNote.uuid}
          onShared={(grant) =>
            announce(t('standingShares.form.created', { username: grant.to_username }))
          }
        />
      )}

      <AddNoteDialog
        open={addDialogOpen}
        onClose={() => setAddDialogOpen(false)}
        onSave={handleNoteSave}
      />

      {editingNote && (
        <EditTimelineItemDialog
          open={!!editingNote}
          onClose={handleCancelEdit}
          onSave={() => void handleSaveEdit(editingNote)}
          onDelete={() => void handleDeleteNote()}
          type="note"
          values={editValues}
          onChange={setEditValues}
          allContacts={[]}
        />
      )}
    </Box>
  );
};

export default NotesPage;
