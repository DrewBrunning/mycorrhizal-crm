import { Alert, type AlertColor, Snackbar } from '@mui/material';
import { createContext, type ReactNode, useCallback, useContext, useState } from 'react';
import { useTranslation } from 'react-i18next';

interface SnackbarMessage {
  message: string;
  severity: AlertColor;
  /** `null` keeps an error visible until the user dismisses it (#3238). */
  duration: number | null;
}

interface SnackbarContextType {
  showSnackbar: (message: string, severity?: AlertColor, duration?: number | null) => void;
  showError: (message: string) => void;
  showSuccess: (message: string) => void;
  showWarning: (message: string) => void;
  showInfo: (message: string) => void;
}

const SnackbarContext = createContext<SnackbarContextType | undefined>(undefined);

interface SnackbarProviderProps {
  children: ReactNode;
}

export function SnackbarProvider({ children }: SnackbarProviderProps) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const [snackbarMessage, setSnackbarMessage] = useState<SnackbarMessage>({
    message: '',
    severity: 'info',
    duration: 6000,
  });

  const showSnackbar = useCallback(
    (message: string, severity: AlertColor = 'info', duration: number | null = 6000) => {
      setSnackbarMessage({ message, severity, duration });
      setOpen(true);
    },
    [],
  );

  // #3238: an error can arrive faster than a screen-reader or low-vision user
  // can read it, so it stays until dismissed (close button or Escape) or
  // replaced by a newer snackbar. Success/warning/info keep their durations.
  const showError = useCallback(
    (message: string) => {
      showSnackbar(message, 'error', null);
    },
    [showSnackbar],
  );

  const showSuccess = useCallback(
    (message: string) => {
      showSnackbar(message, 'success', 4000);
    },
    [showSnackbar],
  );

  const showWarning = useCallback(
    (message: string) => {
      showSnackbar(message, 'warning', 6000);
    },
    [showSnackbar],
  );

  const showInfo = useCallback(
    (message: string) => {
      showSnackbar(message, 'info', 5000);
    },
    [showSnackbar],
  );

  const handleClose = (_event: React.SyntheticEvent | Event | null, reason?: string) => {
    if (reason === 'clickaway') {
      return;
    }
    setOpen(false);
  };

  return (
    <SnackbarContext.Provider
      value={{ showSnackbar, showError, showSuccess, showWarning, showInfo }}
    >
      {children}
      <Snackbar
        open={open}
        autoHideDuration={snackbarMessage.duration}
        onClose={handleClose}
        onKeyDown={(event) => {
          if (event.key === 'Escape') {
            event.stopPropagation();
            setOpen(false);
          }
        }}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'center' }}
      >
        <Alert
          onClose={handleClose}
          closeText={t('common.close')}
          severity={snackbarMessage.severity}
          variant="filled"
          // #211: MUI's Alert defaults to role="alert" (assertive) for every
          // severity -- a routine "saved" toast shouldn't interrupt like an
          // error does.
          role={snackbarMessage.severity === 'error' ? 'alert' : 'status'}
          sx={{ width: '100%' }}
        >
          {snackbarMessage.message}
        </Alert>
      </Snackbar>
    </SnackbarContext.Provider>
  );
}

export function useSnackbar() {
  const context = useContext(SnackbarContext);
  if (context === undefined) {
    throw new Error('useSnackbar must be used within a SnackbarProvider');
  }
  return context;
}
