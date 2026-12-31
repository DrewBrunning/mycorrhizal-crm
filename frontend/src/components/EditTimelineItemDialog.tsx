import DeleteIcon from '@mui/icons-material/Delete';
import {
  Autocomplete,
  Box,
  Button,
  Chip,
  CircularProgress,
  DialogActions,
  DialogContent,
  DialogTitle,
  IconButton,
  TextField,
} from '@mui/material';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { type Contact, getContactRecord, getContacts, nameComponentValue } from '../api/contacts';
import { useDirtyDialog } from '../hooks/useDirtyDialog';
import { handleFetchError } from '../utils/errorHandler';
import AppDialog from './AppDialog';
import DateField from './DateField';

export interface TimelineItemValues {
  noteContent?: string;
  noteDate?: string;
  noteContactId?: number;
  noteContactName?: string;
  activityTitle?: string;
  activityDescription?: string;
  activityLocation?: string;
  activityDate?: string;
  // Issue #2006: the picked last day (YYYY-MM-DD), '' / absent for a single day.
  activityEndDate?: string;
  activityContacts?: { ID: number; firstname: string; lastname: string; nickname?: string }[];
}

interface EditTimelineItemDialogProps {
  open: boolean;
  onClose: () => void;
  onSave: () => void;
  onDelete: () => void;
  type: 'note' | 'activity';
  values: TimelineItemValues;
  onChange: (values: TimelineItemValues) => void;
  allContacts: { ID: number; firstname: string; lastname: string; nickname?: string }[];
  // A server refusal on the end_date field, shown on the end-date input.
  activityEndDateError?: string;
}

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

export default function EditTimelineItemDialog({
  open,
  onClose,
  onSave,
  onDelete,
  type,
  values,
  onChange,
  allContacts,
  activityEndDateError,
}: EditTimelineItemDialogProps) {
  const { t } = useTranslation();

  const [noteContacts, setNoteContacts] = useState<ContactBrief[]>([]);
  const [noteContactsLoading, setNoteContactsLoading] = useState(false);
  const [noteSearchInput, setNoteSearchInput] = useState('');
  const [noteSelectedContact, setNoteSelectedContact] = useState<ContactBrief | null>(null);
  const { markDirty, requestClose, guardElement } = useDirtyDialog(open, onClose);
  const updateValues = useCallback(
    (next: TimelineItemValues) => {
      markDirty();
      onChange(next);
    },
    [markDirty, onChange],
  );

  const loadNoteContacts = useCallback(async (search: string = '') => {
    setNoteContactsLoading(true);
    try {
      const response = await getContacts({ limit: 40, search });
      setNoteContacts((response.contacts || []).map(toContactBrief));
    } catch (err) {
      handleFetchError(err, 'loading contacts');
    } finally {
      setNoteContactsLoading(false);
    }
  }, []);

  // The values of the last render, for a reply that arrives after further edits.
  const valuesRef = useRef(values);
  useEffect(() => {
    valuesRef.current = values;
  }, [values]);

  // Load initial contacts when dialog opens in note mode.
  useEffect(() => {
    if (open && type === 'note') {
      void loadNoteContacts();
    }
  }, [open, type, loadNoteContacts]);

  // Debounced contact search (note mode only).
  useEffect(() => {
    if (!open || type !== 'note') return;
    const timeoutId = setTimeout(() => {
      void loadNoteContacts(noteSearchInput);
    }, 300);
    return () => clearTimeout(timeoutId);
  }, [noteSearchInput, open, type, loadNoteContacts]);

  // When the contact name is resolved, sync it into the Autocomplete value
  // so the picker shows the currently assigned contact.
  useEffect(() => {
    if (
      type === 'note' &&
      values.noteContactId != null &&
      values.noteContactName &&
      !noteSelectedContact
    ) {
      setNoteSelectedContact({
        ID: values.noteContactId,
        firstname: values.noteContactName,
        lastname: '',
      });
    }
  }, [type, values.noteContactId, values.noteContactName, noteSelectedContact]);

  // When a noteContactId is set but no resolved name yet, try to resolve it
  // from the loaded contact list.
  useEffect(() => {
    if (
      type === 'note' &&
      values.noteContactId != null &&
      !values.noteContactName &&
      noteContacts.length > 0
    ) {
      const found = noteContacts.find((c) => c.ID === values.noteContactId);
      if (found) {
        onChange({ ...values, noteContactName: contactLabel(found) });
      }
    }
    // `values` itself, not just the two fields read: the update spreads it, and
    // a stale closure would write back an older copy of every other field.
    // Re-running on any edit is a no-op once the name is resolved.
  }, [type, values, noteContacts, onChange]);

  // Resolve contact name on first open if not already resolved, so the user
  // immediately sees who the note is assigned to. By ID: the assignee need not
  // be in any page of the contact list.
  useEffect(() => {
    const contactId = values.noteContactId;
    let cancelled = false;
    if (open && type === 'note' && contactId != null && !values.noteContactName) {
      getContactRecord(contactId)
        .then((record) => {
          // Add the name to the current values, and only if they still wait
          // for this assignee's name.
          const latest = valuesRef.current;
          if (cancelled || latest.noteContactId !== contactId || latest.noteContactName) return;
          const components = record.card?.name?.components;
          const name = contactLabel({
            ID: contactId,
            firstname: nameComponentValue(components, 'given') || '',
            lastname: nameComponentValue(components, 'surname') || '',
            nickname: record.card?.nicknames?.[0]?.name,
          }).trim();
          // FN-only imports carry name.full without components.
          onChange({ ...latest, noteContactName: name || record.card?.name?.full });
        })
        .catch(() => {});
    }
    return () => {
      cancelled = true;
    };
    // Only run on open — values.noteContactId / noteContactName are deliberately
    // excluded so the fetch only fires once per open.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, type]);

  const handleSave = () => {
    onSave();
  };

  const handleDelete = () => {
    if (window.confirm(t('contactDetail.confirmDelete'))) {
      onDelete();
    }
  };

  return (
    <AppDialog open={open} onClose={requestClose} maxWidth="md" fullWidth>
      <DialogTitle>
        {type === 'note' ? t('contactDetail.editNote') : t('contactDetail.editActivity')}
      </DialogTitle>
      <DialogContent>
        {type === 'note' ? (
          // Edit Note
          <Box sx={{ display: 'flex', flexDirection: 'column', gap: 2, mt: 1 }}>
            {values.noteContactName ? (
              <Box
                sx={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: 1,
                }}
              >
                <Chip
                  label={`${t('notes.assignedTo')} ${values.noteContactName}`}
                  onDelete={() => {
                    setNoteSelectedContact(null);
                    updateValues({
                      ...values,
                      noteContactId: undefined,
                      noteContactName: undefined,
                    });
                  }}
                  size="small"
                />
              </Box>
            ) : null}
            <Autocomplete
              options={noteContacts}
              getOptionLabel={contactLabel}
              value={noteSelectedContact}
              onChange={(_, value) => {
                setNoteSelectedContact(value);
                if (value) {
                  updateValues({
                    ...values,
                    noteContactId: value.ID,
                    noteContactName: contactLabel(value),
                  });
                }
              }}
              onInputChange={(_, value, reason) => {
                if (reason === 'input') setNoteSearchInput(value);
              }}
              loading={noteContactsLoading}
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
                          {noteContactsLoading ? (
                            <CircularProgress color="inherit" size={20} />
                          ) : null}
                          {params.slotProps.input.endAdornment}
                        </>
                      ),
                    },
                  }}
                />
              )}
              isOptionEqualToValue={(option, value) => option.ID === value.ID}
              noOptionsText={noteSearchInput ? t('notes.noContactsFound') : t('notes.typeToSearch')}
            />
            <TextField
              fullWidth
              multiline
              rows={6}
              value={values.noteContent || ''}
              onChange={(e) => updateValues({ ...values, noteContent: e.target.value })}
              label={t('noteDialog.content')}
              placeholder={t('noteDialog.contentPlaceholder')}
              autoFocus
            />
            <DateField
              value={values.noteDate || ''}
              onChange={(value) => updateValues({ ...values, noteDate: value })}
              label={t('noteDialog.date')}
            />
          </Box>
        ) : (
          // Edit Activity
          <Box sx={{ display: 'flex', flexDirection: 'column', gap: 2, mt: 1 }}>
            <TextField
              fullWidth
              value={values.activityTitle || ''}
              onChange={(e) => updateValues({ ...values, activityTitle: e.target.value })}
              label={t('activityDialog.activityTitle')}
              autoFocus
            />
            <TextField
              fullWidth
              multiline
              rows={3}
              value={values.activityDescription || ''}
              onChange={(e) => updateValues({ ...values, activityDescription: e.target.value })}
              label={t('activityDialog.description')}
            />
            <TextField
              fullWidth
              value={values.activityLocation || ''}
              onChange={(e) => updateValues({ ...values, activityLocation: e.target.value })}
              label={t('activityDialog.location')}
            />
            <DateField
              value={values.activityDate || ''}
              onChange={(value) => updateValues({ ...values, activityDate: value })}
              label={t('activityDialog.date')}
            />
            <DateField
              value={values.activityEndDate || ''}
              onChange={(value) => updateValues({ ...values, activityEndDate: value })}
              label={t('activityDialog.endDate')}
              min={values.activityDate || undefined}
              errorText={
                activityEndDateError ||
                (values.activityEndDate &&
                values.activityDate &&
                values.activityEndDate < values.activityDate
                  ? t('activityDialog.endBeforeStart')
                  : undefined)
              }
            />
            <Autocomplete
              multiple
              options={allContacts}
              getOptionLabel={(contact) =>
                `${contact.firstname}${contact.nickname ? ` "${contact.nickname}"` : ''} ${contact.lastname}`
              }
              value={values.activityContacts || []}
              onChange={(_, newValue) => updateValues({ ...values, activityContacts: newValue })}
              renderInput={(params) => (
                <TextField
                  {...params}
                  label={t('activityDialog.contacts')}
                  placeholder={t('activityDialog.selectContacts')}
                />
              )}
              renderValue={(value, getItemProps) =>
                value.map((contact, index) => (
                  <Chip
                    label={`${contact.firstname}${contact.nickname ? ` "${contact.nickname}"` : ''} ${contact.lastname}`}
                    {...getItemProps({ index })}
                    size="small"
                    key={contact.ID}
                  />
                ))
              }
            />
          </Box>
        )}
      </DialogContent>
      <DialogActions sx={{ justifyContent: 'space-between', px: 3, pb: 2 }}>
        <IconButton
          color="error"
          onClick={handleDelete}
          title={t('contactDetail.delete')}
          aria-label={t('contactDetail.delete')}
        >
          <DeleteIcon />
        </IconButton>
        <Box>
          <Button onClick={requestClose} sx={{ mr: 1 }}>
            {t('contactDetail.cancel')}
          </Button>
          <Button onClick={handleSave} variant="contained">
            {t('contactDetail.save')}
          </Button>
        </Box>
      </DialogActions>
      {guardElement}
    </AppDialog>
  );
}
