import {
  Alert,
  Autocomplete,
  Box,
  Button,
  Chip,
  CircularProgress,
  DialogActions,
  DialogContent,
  DialogTitle,
  TextField,
  Typography,
} from '@mui/material';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { type Contact, getContacts } from '../api/contacts';
import { type Note, uploadNoteImage } from '../api/notes';
import { useDiscardGuard } from '../hooks/useDiscardGuard';
import { readSessionDraft, useSessionDraft } from '../hooks/useSessionDraft';
import { handleFetchError } from '../utils/errorHandler';
import { todayLocalISODate } from '../utils/localDate';
import AppDialog from './AppDialog';
import ConfirmDiscardDialog from './ConfirmDiscardDialog';
import DateField from './DateField';

interface ContactBrief {
  ID: number;
  firstname: string;
  lastname: string;
  nickname?: string;
}

function toContactBrief(c: Contact): ContactBrief {
  return { ID: c.ID, firstname: c.firstname, lastname: c.lastname, nickname: c.nickname };
}

function contactLabel(contact: ContactBrief): string {
  if (contact.nickname) {
    return `${contact.firstname} "${contact.nickname}" ${contact.lastname}`;
  }
  return `${contact.firstname} ${contact.lastname}`;
}

interface AddNoteDialogProps {
  open: boolean;
  onClose: () => void;
  // awaitingImages is true for an image-only note (empty content, photos queued):
  // the server accepts the empty note for a one-hour window while they upload.
  onSave: (
    content: string,
    date: string,
    contactId?: number,
    awaitingImages?: boolean,
  ) => Promise<Note | undefined>;
  noteContactId?: number;
  noteContactName?: string;
  // Prefills the content (the Web Share Target, issue #1294). The user still
  // has to save by hand.
  initialContent?: string;
}

interface NoteDraft {
  content: string;
  date: string;
  selectedContact: ContactBrief | null;
}

export default function AddNoteDialog({
  open,
  onClose,
  onSave,
  noteContactId,
  noteContactName,
  initialContent,
}: AddNoteDialogProps) {
  const { t } = useTranslation();
  const [content, setContent] = useState('');
  const [date, setDate] = useState(todayLocalISODate());
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const [selectedImages, setSelectedImages] = useState<File[]>([]);
  // Set only after the note exists, so a failed image upload and retry never
  // creates a second note.
  const [createdId, setCreatedId] = useState<number | null>(null);
  const imageInputRef = useRef<HTMLInputElement>(null);

  const lockedContact = noteContactId != null;
  // Issue #557: scoped per target contact (or "unassigned" for the global
  // notes page) so drafts for different contacts never bleed into each
  // other.
  const draftKey = `note-dialog:${noteContactId ?? 'unassigned'}`;

  const [contacts, setContacts] = useState<ContactBrief[]>([]);
  const [contactsLoading, setContactsLoading] = useState(false);
  const [searchInput, setSearchInput] = useState('');
  const [selectedContact, setSelectedContact] = useState<ContactBrief | null>(null);

  // Restore a draft left behind by a session expiry, a crash, or an
  // accidental tab close -- once per dialog open, before anything else can
  // overwrite it.
  useEffect(() => {
    if (!open) return;
    const draft = readSessionDraft<NoteDraft>(draftKey);
    if (!draft) return;
    setContent(draft.content);
    setDate(draft.date);
    if (!lockedContact) setSelectedContact(draft.selectedContact);
  }, [open, draftKey, lockedContact]);

  // Declared after the draft restore above so shared text wins over a stale draft.
  useEffect(() => {
    if (open && initialContent) setContent(initialContent);
  }, [open, initialContent]);

  const isDirty =
    createdId != null
      ? selectedImages.length > 0
      : content.trim().length > 0 ||
        (!lockedContact && selectedContact !== null) ||
        selectedImages.length > 0;
  const { clearDraft } = useSessionDraft(
    draftKey,
    { content, date, selectedContact },
    open && isDirty,
  );
  // Clears the draft too -- reached after a successful save and after a
  // confirmed discard (a Cancel/Escape close or a blocked in-app navigation),
  // and in every case the draft is no longer wanted.
  const handleClose = useCallback(() => {
    clearDraft();
    setContent('');
    setDate(todayLocalISODate());
    setError('');
    setSelectedContact(null);
    setSearchInput('');
    setContacts([]);
    setSelectedImages([]);
    setCreatedId(null);
    if (imageInputRef.current) imageInputRef.current.value = '';
    onClose();
  }, [clearDraft, onClose]);
  // Issue #557 + #805: one discard guard covers every way of leaving a dirty
  // note -- Cancel/Escape (guardedClose), tab close/reload/external nav
  // (beforeunload), and in-app route navigation (the data-router blocker,
  // which discards through handleClose before letting the navigation go).
  const { guardedClose, confirmDialogProps, navigationGuardElement, allowNavigation } =
    useDiscardGuard(isDirty, {
      onNavigationDiscard: handleClose,
    });

  const loadContacts = useCallback(async (search: string = '') => {
    setContactsLoading(true);
    try {
      const response = await getContacts({ limit: 40, search });
      setContacts((response.contacts || []).map(toContactBrief));
    } catch (err) {
      handleFetchError(err, 'loading contacts');
    } finally {
      setContactsLoading(false);
    }
  }, []);

  useEffect(() => {
    if (!open) return;
    const timeoutId = setTimeout(() => {
      void loadContacts(searchInput);
    }, 300);
    return () => clearTimeout(timeoutId);
  }, [searchInput, open, loadContacts]);

  useEffect(() => {
    if (open) {
      void loadContacts();
    }
  }, [open, loadContacts]);

  const handleSave = async () => {
    const imageOnly = !content.trim() && selectedImages.length > 0 && createdId == null;
    if (!content.trim() && selectedImages.length === 0 && createdId == null) {
      setError(t('noteDialog.required'));
      return;
    }

    setSaving(true);
    let noteId = createdId;
    try {
      if (noteId == null) {
        const created = await onSave(
          content,
          date,
          lockedContact ? noteContactId : selectedContact?.ID,
          imageOnly ? true : undefined,
        );
        noteId = created?.ID ?? null;
        if (noteId != null) setCreatedId(noteId);
      }
      if (noteId != null) {
        for (const file of selectedImages) {
          await uploadNoteImage(noteId, file);
          setSelectedImages((prev) => prev.filter((f) => f !== file));
        }
      }
      // The caller may navigate on close (the share target lands on /notes).
      // That is an in-app navigation and the form is still dirty here, so
      // release the blocker first -- mirrors AddContactDialog (issue #3582).
      allowNavigation();
      handleClose();
    } catch {
      setError(noteId != null ? t('noteDialog.photosSaveFailed') : t('noteDialog.saveError'));
    } finally {
      setSaving(false);
    }
  };

  // Issue #557: Cancel and Escape (AppDialog already blocks a backdrop
  // click for every dialog) go through the discard guard -- a dirty note
  // gets a confirmation instead of vanishing.
  const handleRequestClose = () => guardedClose(handleClose);

  return (
    <AppDialog open={open} onClose={handleRequestClose} maxWidth="sm" fullWidth>
      <DialogTitle>{t('noteDialog.title')}</DialogTitle>
      <DialogContent>
        <Box sx={{ pt: 1, display: 'flex', flexDirection: 'column', gap: 2 }}>
          {lockedContact ? (
            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
              <Chip label={noteContactName} size="small" color="primary" />
            </Box>
          ) : (
            <Autocomplete
              options={contacts}
              getOptionLabel={contactLabel}
              value={selectedContact}
              disabled={createdId != null}
              onChange={(_, value) => setSelectedContact(value)}
              onInputChange={(_, value, reason) => {
                if (reason === 'input') setSearchInput(value);
              }}
              loading={contactsLoading}
              filterOptions={(x) => x}
              renderInput={(params) => (
                <TextField
                  {...params}
                  label={t('notes.assignContact')}
                  placeholder={t('notes.searchContacts')}
                  slotProps={{
                    ...params.slotProps,

                    input: {
                      ...params.slotProps.input,
                      endAdornment: (
                        <>
                          {contactsLoading ? <CircularProgress color="inherit" size={20} /> : null}
                          {params.slotProps.input.endAdornment}
                        </>
                      ),
                    },
                  }}
                />
              )}
              isOptionEqualToValue={(option, value) => option.ID === value.ID}
              noOptionsText={searchInput ? t('notes.noContactsFound') : t('notes.typeToSearch')}
            />
          )}
          {createdId != null && error && (
            <Alert severity="warning" role="alert">
              {error}
            </Alert>
          )}
          <TextField
            label={t('noteDialog.content')}
            placeholder={t('noteDialog.contentPlaceholder')}
            multiline
            rows={4}
            value={content}
            disabled={createdId != null}
            onChange={(e) => {
              setContent(e.target.value);
              setError('');
            }}
            error={createdId == null && !!error}
            helperText={createdId == null ? error : undefined}
            fullWidth
            required
            autoFocus
          />
          <DateField
            label={t('noteDialog.date')}
            value={date}
            onChange={setDate}
            disabled={createdId != null}
          />
        </Box>
      </DialogContent>
      <Box sx={{ mt: 1 }}>
        <input
          ref={imageInputRef}
          type="file"
          aria-label={t('noteImages.add')}
          accept="image/jpeg,image/png,image/gif"
          multiple
          hidden
          onChange={(event) =>
            setSelectedImages((prev) => [...prev, ...Array.from(event.target.files ?? [])])
          }
        />
        <Button size="small" onClick={() => imageInputRef.current?.click()}>
          {t('noteImages.add')}
        </Button>
        {selectedImages.length > 0 && (
          <Typography variant="caption" sx={{ ml: 1, color: 'text.secondary' }}>
            {t('noteImages.queued', { count: selectedImages.length })}
          </Typography>
        )}
      </Box>
      <DialogActions>
        <Button onClick={handleRequestClose} disabled={saving}>
          {t('noteDialog.cancel')}
        </Button>
        <Button onClick={() => void handleSave()} variant="contained" disabled={saving}>
          {t('noteDialog.save')}
        </Button>
      </DialogActions>
      {navigationGuardElement}
      <ConfirmDiscardDialog {...confirmDialogProps} />
    </AppDialog>
  );
}
