import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import DeleteIcon from '@mui/icons-material/Delete';
import EditIcon from '@mui/icons-material/Edit';
import EmailIcon from '@mui/icons-material/Email';
import NotificationsIcon from '@mui/icons-material/Notifications';
import RepeatIcon from '@mui/icons-material/Repeat';
import {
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
  IconButton,
  Tooltip,
  Typography,
} from '@mui/material';
import { alpha } from '@mui/material/styles';
import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { Reminder } from '../api/reminders';
import { useFocusAfterRemoval } from '../hooks/useFocusAfterRemoval';
import { useRefocusAfterFailure } from '../hooks/useRefocusAfterFailure';
import { itemLabel } from '../utils/itemLabel';
import { isBeforeLocalToday } from '../utils/localDate';
import { reminderTitle } from '../utils/reminderTitle';
import { ReminderDueChip, ReminderGroups } from './ReminderGroups';

interface ReminderListProps {
  reminders: Reminder[];
  onComplete: (reminderId: number) => Promise<void>;
  onEdit: (reminder: Reminder) => void;
  onDelete: (reminderId: number) => Promise<void>;
}

export default function ReminderList({
  reminders,
  onComplete,
  onEdit,
  onDelete,
}: ReminderListProps) {
  const { t } = useTranslation();
  const [deleteDialogOpen, setDeleteDialogOpen] = useState(false);
  const [reminderToDelete, setReminderToDelete] = useState<number | null>(null);
  const [loading, setLoading] = useState<number | null>(null);
  // Deleting unmounts the row that held focus: move it to a neighbouring row's
  // delete button, else the empty state (#2918, #2920).
  const emptyRef = useRef<HTMLDivElement>(null);
  const deleteFocus = useFocusAfterRemoval(emptyRef, reminders);

  const refocus = useRefocusAfterFailure(loading);

  const handleCompleteClick = async (reminderId: number) => {
    try {
      setLoading(reminderId);
      await onComplete(reminderId);
    } catch {
      // The caller reports the failure; the reminder stays listed.
    } finally {
      setLoading(null);
    }
  };

  const handleDeleteClick = (reminderId: number) => {
    setReminderToDelete(reminderId);
    setDeleteDialogOpen(true);
  };

  const handleDeleteConfirm = async () => {
    if (reminderToDelete) {
      try {
        setLoading(reminderToDelete);
        deleteFocus.request(
          reminders.map((r) => r.ID),
          reminderToDelete,
        );
        await onDelete(reminderToDelete);
        setDeleteDialogOpen(false);
        setReminderToDelete(null);
      } catch {
        // The caller reports the failure; the dialog stays open to retry.
        deleteFocus.cancel();
      } finally {
        setLoading(null);
      }
    }
  };

  const getRecurrenceLabel = (recurrence: Reminder['recurrence']) => {
    return t(`reminders.recurrence.${recurrence}`);
  };

  // remind_at is a calendar day stored at 00:00Z: compare days, not instants (#1778).
  const isOverdue = (dateString: string) => isBeforeLocalToday(dateString);

  if (reminders.length === 0) {
    return (
      <Box sx={{ p: 3, textAlign: 'center' }} ref={emptyRef} tabIndex={-1}>
        <NotificationsIcon sx={{ fontSize: 48, color: 'text.secondary', mb: 1 }} />
        <Typography
          variant="body2"
          sx={{
            color: 'text.secondary',
          }}
        >
          {t('reminders.noReminders')}
        </Typography>
      </Box>
    );
  }

  return (
    <>
      <ReminderGroups
        reminders={reminders}
        spacing={2}
        renderItem={(reminder) => {
          const title = reminderTitle(t, reminder);
          return (
            <Card
              key={reminder.ID}
              sx={{
                border: isOverdue(reminder.remind_at) ? '2px solid' : '1px solid',
                borderColor: isOverdue(reminder.remind_at) ? 'warning.main' : 'divider',
                // #196: :focus-within reveals the actions once a button inside
                // is keyboard-focused, not just on mouse hover.
                '&:hover .action-buttons, &:focus-within .action-buttons': {
                  opacity: 1,
                },
              }}
            >
              <CardContent>
                <Box
                  sx={{
                    display: 'flex',
                    justifyContent: 'space-between',
                    alignItems: 'flex-start',
                  }}
                >
                  <Box sx={{ flexGrow: 1 }}>
                    <Typography variant="body1" gutterBottom sx={{ overflowWrap: 'anywhere' }}>
                      {title}
                    </Typography>

                    <Box sx={{ display: 'flex', gap: 1, flexWrap: 'wrap', mt: 1 }}>
                      <ReminderDueChip remindAt={reminder.remind_at} />

                      {reminder.recurrence !== 'once' && (
                        <Chip
                          icon={<RepeatIcon />}
                          label={getRecurrenceLabel(reminder.recurrence)}
                          size="small"
                          variant="outlined"
                        />
                      )}

                      {reminder.by_mail && (
                        <Chip
                          icon={<EmailIcon />}
                          label={t('reminders.email')}
                          size="small"
                          variant="outlined"
                        />
                      )}

                      {reminder.reoccur_from_completion && reminder.recurrence !== 'once' && (
                        <Tooltip title={t('reminders.reoccurFromCompletionTooltip')}>
                          <Chip label={t('reminders.flexible')} size="small" />
                        </Tooltip>
                      )}
                    </Box>
                  </Box>

                  <Box sx={{ display: 'flex', gap: 0.5, ml: 1 }}>
                    <Tooltip title={t('reminders.complete')}>
                      <IconButton
                        size="small"
                        onClick={(e) => {
                          refocus(e.currentTarget);
                          void handleCompleteClick(reminder.ID);
                        }}
                        disabled={loading === reminder.ID}
                        color="success"
                        aria-label={t('reminders.completeNamed', {
                          title: itemLabel(title),
                        })}
                        sx={{
                          transition: 'transform 0.15s ease-in-out, box-shadow 0.15s ease-in-out',
                          '&:hover': {
                            transform: 'scale(1.15)',
                            boxShadow: (theme) =>
                              `0 0 8px ${alpha(theme.palette.success.main, 0.5)}`,
                          },
                        }}
                      >
                        <CheckCircleIcon />
                      </IconButton>
                    </Tooltip>

                    <Box
                      className="action-buttons"
                      sx={{
                        display: 'flex',
                        gap: 0.5,
                        opacity: 0,
                        transition: 'opacity 0.2s ease-in-out',
                      }}
                    >
                      <Tooltip title={t('common.editNamed', { name: itemLabel(title) })}>
                        <IconButton
                          size="small"
                          onClick={() => onEdit(reminder)}
                          disabled={loading === reminder.ID}
                          aria-label={t('common.editNamed', { name: itemLabel(title) })}
                        >
                          <EditIcon />
                        </IconButton>
                      </Tooltip>

                      <Tooltip title={t('common.delete')}>
                        <IconButton
                          size="small"
                          onClick={() => handleDeleteClick(reminder.ID)}
                          disabled={loading === reminder.ID}
                          color="error"
                          aria-label={t('common.deleteNamed', { name: itemLabel(title) })}
                          ref={deleteFocus.register(reminder.ID)}
                        >
                          <DeleteIcon />
                        </IconButton>
                      </Tooltip>
                    </Box>
                  </Box>
                </Box>
              </CardContent>
            </Card>
          );
        }}
      />

      {/* Delete Confirmation Dialog */}
      <Dialog open={deleteDialogOpen} onClose={() => setDeleteDialogOpen(false)}>
        <DialogTitle>{t('reminders.deleteConfirm')}</DialogTitle>
        <DialogContent>
          <DialogContentText>{t('reminders.deleteMessage')}</DialogContentText>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setDeleteDialogOpen(false)} disabled={loading !== null}>
            {t('common.cancel')}
          </Button>
          <Button
            onClick={(e) => {
              refocus(e.currentTarget);
              void handleDeleteConfirm();
            }}
            color="error"
            variant="contained"
            disabled={loading !== null}
          >
            {t('common.delete')}
          </Button>
        </DialogActions>
      </Dialog>
    </>
  );
}
