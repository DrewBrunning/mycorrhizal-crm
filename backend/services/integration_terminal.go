package services

import (
	"errors"

	"mycorrhizal/integrations"
)

// TerminalReasonRedirected is the terminal reason for a DAV server that moved
// the collection with a method-changing redirect (issue #3451). Unlike the
// integrations.FailureMode slugs it is specific to the subscription clients:
// the matrix's seven failure conditions are about HTTP outcomes, and this one
// is "the URL the user gave us has moved", fixed by editing the URL. It carries
// the new URL as the "url" reason param.
const TerminalReasonRedirected = "redirected"

func isDAVRedirect(err error) bool {
	var redirect *ErrDAVRedirect
	return errors.As(err, &redirect)
}

// classifySyncFailureParams returns the message parameters for the reason
// classifySyncFailure picked, or nil when it takes none.
func classifySyncFailureParams(err error) map[string]string {
	var redirect *ErrDAVRedirect
	if errors.As(err, &redirect) && redirect.Location != "" {
		return map[string]string{"url": redirect.Location}
	}
	return nil
}

// classifySyncFailure decides whether a finished sync run's error is
// permanent-until-human (INT-04, issue #467) and, if so, returns the
// integrations.FailureMode slug behind it — the value stored in
// SyncHealthFields.TerminalReason and mapped by the frontend to an actionable
// message. "" means the failure is transient (or err is nil): the sync stays
// due and the next run retries.
//
// The judgment is not forked from integrations.Dispositions(): the two slugs
// returned here are exactly the two Persistence == PermanentUntilHuman modes a
// sync can actually hit (auth revoked, remote collection deleted), and
// TestSyncTerminalReasonsAreDispositionPermanent pins that.
func classifySyncFailure(err error) string {
	switch {
	case err == nil:
		return ""
	case errors.Is(err, ErrCalendarUnauthorized), errors.Is(err, ErrContactSyncUnauthorized):
		return string(integrations.FailureAuthExpiry)
	case errors.Is(err, ErrCalendarNotFound), errors.Is(err, ErrContactSyncNotFound):
		return string(integrations.FailureRemoteResourceDeleted)
	case isDAVRedirect(err):
		return TerminalReasonRedirected
	default:
		// Unreachable host, timeout, malformed response, too-large, invalid
		// URL, private-address block — all transient or caller-fixable without
		// a "sync has stopped" banner. Retrying on the next run is correct.
		return ""
	}
}
