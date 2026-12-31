import {
  Alert,
  Box,
  Button,
  Checkbox,
  CircularProgress,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControl,
  FormControlLabel,
  FormLabel,
  Radio,
  RadioGroup,
  Stack,
  Typography,
} from '@mui/material';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiError } from '../api/client';
import type { Contact } from '../api/contacts';
import {
  type ApplyHouseholdAddressMember,
  type ApplyHouseholdAddressResponse,
  applyHouseholdAddress,
  formatHouseholdAddress,
  HOUSEHOLD_APPLY_MODES,
  type Household,
  type HouseholdApplyMode,
  type HouseholdApplyOutcome,
} from '../api/households';
import { localizeReason } from '../i18n/reason';
import { getErrorMessage } from '../utils/errorHandler';
import AppDialog from './AppDialog';

// Off screen but still in the accessibility tree.
const visuallyHidden = {
  position: 'absolute',
  width: '1px',
  height: '1px',
  overflow: 'hidden',
  clipPath: 'inset(50%)',
  whiteSpace: 'nowrap',
} as const;

interface HouseholdApplyAddressDialogProps {
  open: boolean;
  household: Household | null;
  contactsByUid: Map<string, Contact>;
  onClose: () => void;
  // Fired after a successful Apply (dry_run:false) response, so the host page
  // can revalidate contact-derived data.
  onApplied: () => void;
}

export default function HouseholdApplyAddressDialog({
  open,
  household,
  contactsByUid,
  onClose,
  onApplied,
}: HouseholdApplyAddressDialogProps) {
  const { t } = useTranslation();
  const householdId = household?.id ?? '';

  const [mode, setMode] = useState<HouseholdApplyMode>('fill_empty');
  const [result, setResult] = useState<ApplyHouseholdAddressResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [applying, setApplying] = useState(false);
  const [acknowledged, setAcknowledged] = useState(false);
  const [error, setError] = useState('');
  const requestSeq = useRef(0);
  const openerRef = useRef<HTMLElement | null>(null);
  const closeRef = useRef<HTMLButtonElement>(null);

  // Remember the trigger when opening and hand focus back on close. The
  // household action focuses its own button on click so this also works when
  // the dialog was opened from a keyboard-inactive click in a test.
  useEffect(() => {
    if (open) {
      openerRef.current =
        document.activeElement instanceof HTMLElement ? document.activeElement : null;
    } else {
      const opener = openerRef.current;
      openerRef.current = null;
      if (opener?.isConnected) opener.focus();
    }
  }, [open]);

  const loadPreview = useCallback(
    // `keepError` leaves an already-shown apply failure above the new preview.
    async (nextMode: HouseholdApplyMode, keepError = '') => {
      if (!householdId) return;
      const seq = ++requestSeq.current;
      setMode(nextMode);
      setAcknowledged(false);
      setResult(null);
      setError(keepError);
      setLoading(true);
      try {
        const response = await applyHouseholdAddress(householdId, {
          mode: nextMode,
          dry_run: true,
        });
        if (seq !== requestSeq.current) return;
        setResult(response);
      } catch (err) {
        if (seq !== requestSeq.current) return;
        setError(getErrorMessage(err));
      } finally {
        if (seq === requestSeq.current) setLoading(false);
      }
    },
    [householdId],
  );

  useEffect(() => {
    if (!open || !householdId) return;
    void loadPreview('fill_empty');
    return () => {
      // Ignore an in-flight preview after close / household switch.
      requestSeq.current += 1;
    };
  }, [open, householdId, loadPreview]);

  const memberName = (vcardUid: string) => {
    const contact = contactsByUid.get(vcardUid);
    if (!contact) return vcardUid;
    return `${contact.firstname} ${contact.lastname}`.trim() || vcardUid;
  };

  const outcomeLabel = (outcome: HouseholdApplyOutcome, dryRun: boolean): string => {
    if (dryRun) {
      if (outcome === 'added') return t('household.applyAddress.preview.added');
      if (outcome === 'replaced') return t('household.applyAddress.preview.replaced');
    }
    switch (outcome) {
      case 'added':
        return t('household.applyAddress.outcomes.added');
      case 'replaced':
        return t('household.applyAddress.outcomes.replaced');
      case 'unchanged':
        return t('household.applyAddress.outcomes.unchanged');
      case 'skipped_has_home':
        return t('household.applyAddress.outcomes.skipped_has_home');
      case 'skipped_stale':
        return t('household.applyAddress.outcomes.skipped_stale');
      case 'skipped_not_current':
        return t('household.applyAddress.outcomes.skipped_not_current');
      case 'skipped_pet':
        return t('household.applyAddress.outcomes.skipped_pet');
      case 'failed':
        return t('household.applyAddress.outcomes.failed');
      default:
        return outcome;
    }
  };

  const isFinal = !!result && !result.dry_run;
  // Close replaces the focused Apply button after a successful apply (#4453).
  useEffect(() => {
    if (isFinal) closeRef.current?.focus();
  }, [isFinal]);
  const busy = loading || applying;
  const members = result?.members ?? [];
  const sensitiveTriggered = result?.sensitive_source?.triggered ?? false;
  const sensitiveMembers = (result?.sensitive_source?.member_vcard_uids ?? [])
    .map(memberName)
    .join(', ');
  const hasActionable = members.some((m) => m.outcome === 'added' || m.outcome === 'replaced');
  const canApply =
    !!result && !isFinal && !busy && hasActionable && (!sensitiveTriggered || acknowledged);

  const handleModeChange = (nextMode: HouseholdApplyMode) => {
    // A pending preview does not block: requestSeq discards the stale reply.
    if (applying || isFinal) return;
    void loadPreview(nextMode);
  };

  const apply = async () => {
    if (!householdId || !result || isFinal || !canApply) return;
    const seq = ++requestSeq.current;
    setApplying(true);
    setError('');
    try {
      const memberRevisions = Object.fromEntries(
        result.members.map((member) => [member.member_vcard_uid, member.revision]),
      );
      const response = await applyHouseholdAddress(householdId, {
        mode,
        dry_run: false,
        ...(sensitiveTriggered && acknowledged ? { acknowledge_sensitive: true } : {}),
        member_revisions: memberRevisions,
      });
      if (seq !== requestSeq.current) return;
      setResult(response);
      onApplied();
    } catch (err) {
      if (seq !== requestSeq.current) return;
      const message = getErrorMessage(err);
      // A member's address turned private/secret after the preview: preview
      // again so the warning and its acknowledgement checkbox appear.
      if (err instanceof ApiError && err.reasonCode === 'household_address_sensitive_source') {
        setApplying(false);
        void loadPreview(mode, message);
        return;
      }
      setError(message);
    } finally {
      if (seq === requestSeq.current) setApplying(false);
    }
  };

  const announcement = () => {
    if (applying) return t('household.applyAddress.applying');
    if (loading) return t('common.loading');
    if (!result) return '';
    if (members.length === 0) return t('household.noMembers');
    return result.dry_run
      ? t('household.applyAddress.previewReady')
      : t('household.applyAddress.finished');
  };

  return (
    <AppDialog
      open={open}
      onClose={applying ? undefined : onClose}
      maxWidth="sm"
      fullWidth
      aria-labelledby="household-apply-address-title"
    >
      <DialogTitle id="household-apply-address-title">
        {t('household.applyAddress.title')}
      </DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ pt: 1, minWidth: 0 }}>
          {/* Stays mounted so screen readers pick up each change. */}
          <Box role="status" sx={visuallyHidden}>
            {announcement()}
          </Box>

          {error && (
            <Alert severity="error" role="alert" sx={{ overflowWrap: 'anywhere' }}>
              {error}
            </Alert>
          )}

          {!isFinal && (
            <FormControl component="fieldset" disabled={applying}>
              <FormLabel component="legend">{t('household.applyAddress.modeLabel')}</FormLabel>
              <RadioGroup
                value={mode}
                onChange={(e) => handleModeChange(e.target.value as HouseholdApplyMode)}
              >
                {HOUSEHOLD_APPLY_MODES.map((token) => (
                  <FormControlLabel
                    key={token}
                    value={token}
                    control={<Radio sx={{ p: 1.5 }} />}
                    label={
                      <Box component="span" sx={{ overflowWrap: 'anywhere' }}>
                        {token === 'fill_empty'
                          ? t('household.applyAddress.modes.fill_empty')
                          : t('household.applyAddress.modes.replace_home')}
                      </Box>
                    }
                    sx={{
                      alignItems: 'flex-start',
                      minHeight: 44,
                      mr: 0,
                      ml: 0,
                    }}
                  />
                ))}
              </RadioGroup>
            </FormControl>
          )}

          {loading && (
            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
              <CircularProgress size={20} aria-label={t('common.loading')} />
              <Typography variant="body2" sx={{ color: 'text.secondary' }}>
                {t('common.loading')}
              </Typography>
            </Box>
          )}

          {!loading && result && (
            <>
              {sensitiveTriggered && !isFinal && (
                <>
                  <Alert severity="warning" sx={{ overflowWrap: 'anywhere' }}>
                    {t('household.applyAddress.sensitiveWarning', {
                      members: sensitiveMembers,
                    })}
                  </Alert>
                  <FormControlLabel
                    control={
                      <Checkbox
                        checked={acknowledged}
                        onChange={(e) => setAcknowledged(e.target.checked)}
                        required
                        sx={{ p: 1.5 }}
                      />
                    }
                    label={
                      <Box component="span" sx={{ overflowWrap: 'anywhere' }}>
                        {t('household.applyAddress.sensitiveCheckbox')}
                      </Box>
                    }
                    sx={{
                      alignItems: 'flex-start',
                      minHeight: 44,
                      mr: 0,
                      ml: 0,
                    }}
                  />
                </>
              )}

              {members.length === 0 && (
                <Typography variant="body2" sx={{ color: 'text.secondary' }}>
                  {t('household.noMembers')}
                </Typography>
              )}

              {members.length > 0 && (
                <Box
                  component="ul"
                  sx={{
                    listStyle: 'none',
                    p: 0,
                    m: 0,
                    display: 'flex',
                    flexDirection: 'column',
                    gap: 1,
                    minWidth: 0,
                  }}
                >
                  {members.map((member: ApplyHouseholdAddressMember) => (
                    <Box
                      component="li"
                      key={member.member_vcard_uid}
                      sx={{
                        display: 'flex',
                        flexDirection: 'column',
                        gap: 0.25,
                        minWidth: 0,
                      }}
                    >
                      <Box
                        sx={{
                          display: 'flex',
                          flexWrap: 'wrap',
                          justifyContent: 'space-between',
                          columnGap: 1,
                          rowGap: 0.25,
                          minWidth: 0,
                        }}
                      >
                        <Typography
                          variant="body2"
                          sx={{ fontWeight: 500, overflowWrap: 'anywhere' }}
                        >
                          {memberName(member.member_vcard_uid)}
                        </Typography>
                        <Typography variant="body2" sx={{ overflowWrap: 'anywhere' }}>
                          {outcomeLabel(member.outcome, result.dry_run)}
                        </Typography>
                      </Box>
                      {member.outcome === 'replaced' && member.previous_address && (
                        <Typography
                          variant="caption"
                          sx={{
                            color: 'text.secondary',
                            overflowWrap: 'anywhere',
                          }}
                        >
                          {t('household.applyAddress.previousAddress', {
                            address: formatHouseholdAddress(member.previous_address),
                          })}
                        </Typography>
                      )}
                      {member.reason_code && (
                        <Typography
                          variant="caption"
                          sx={{
                            color: 'text.secondary',
                            overflowWrap: 'anywhere',
                          }}
                        >
                          {localizeReason(member.reason_code, undefined) ?? member.reason_code}
                        </Typography>
                      )}
                    </Box>
                  ))}
                </Box>
              )}
            </>
          )}
        </Stack>
      </DialogContent>
      <DialogActions>
        {isFinal ? (
          <Button ref={closeRef} onClick={onClose} sx={{ minHeight: 44 }}>
            {t('common.close')}
          </Button>
        ) : (
          <>
            <Button onClick={onClose} disabled={applying} sx={{ minHeight: 44 }}>
              {t('common.cancel')}
            </Button>
            <Button
              variant="contained"
              onClick={() => void apply()}
              disabled={!canApply}
              sx={{ minHeight: 44 }}
            >
              {applying ? t('household.applyAddress.applying') : t('household.applyAddress.apply')}
            </Button>
          </>
        )}
      </DialogActions>
    </AppDialog>
  );
}
