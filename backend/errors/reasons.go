package errors

import (
	"fmt"
	"regexp"
	"sort"
	"strings"

	"mycorrhizal/logger"
)

// ReasonCode is a stable, machine-readable error reason (ADR 0038, issue
// #2095). Clients localize from it; `message` stays English.
type ReasonCode string

type reasonSpec struct {
	// Template is the English rendering; placeholders are {name}.
	Template string
	// Params is the declared param order. Android positional args (%N$s) are
	// numbered in this order.
	Params []string
}

// reasonAreas is the closed set of first segments a reason code may use. A
// new area is added here in the same PR as its first code.
var reasonAreas = []string{
	"common", "auth", "account", "admin", "import", "meerkat", "monica",
	"bundle", "csv", "vcard", "integration", "immich", "seafile", "paperless",
	"geopulse", "webdav", "calendar", "feed", "notification", "contact",
	"household", "relationship", "occasion", "photo", "attachment", "validation",
	"circle", "activity", "nextcloud", "trash",
	"audit",
	"export",
	"search",
	"timeline",
	"graph",
	"geocoder",
	"image",
	"note",
	"entity",
	"share", // share_grant_* codes (ADR 0042): the area is the first segment
}

// Reason constants. Each must be a key of reasonRegistry (and vice versa);
// TestEveryReasonConstantRegistered enforces both directions.
const (
	// ReasonCommonTestOnly exists for tests only and is removed in #2100.
	ReasonCommonTestOnly ReasonCode = "common_test_only"

	ReasonCircleColorInvalid         ReasonCode = "circle_color_invalid"
	ReasonCircleSyncScopeOutOfScope  ReasonCode = "circle_sync_scope_out_of_scope"
	ReasonCircleSyncScopeNoDefault   ReasonCode = "circle_sync_scope_no_default"
	ReasonImportCirclesNotFound      ReasonCode = "import_circles_not_found"
	ReasonImportTagsNotFound         ReasonCode = "import_tags_not_found"
	ReasonValidationCursorMalformed  ReasonCode = "validation_cursor_malformed"
	ReasonValidationActivityIDsRange ReasonCode = "validation_activity_ids_range"
	ReasonValidationTimezoneInvalid  ReasonCode = "validation_timezone_invalid"

	// Struct-tag validation (issue #2105): one code per middleware validator
	// tag, plus validation_invalid for the default branch.
	ReasonValidationRequired             ReasonCode = "validation_required"
	ReasonValidationEmail                ReasonCode = "validation_email"
	ReasonValidationMin                  ReasonCode = "validation_min"
	ReasonValidationMax                  ReasonCode = "validation_max"
	ReasonValidationPhone                ReasonCode = "validation_phone"
	ReasonValidationBirthday             ReasonCode = "validation_birthday"
	ReasonValidationStrongPassword       ReasonCode = "validation_strong_password"
	ReasonValidationUniqueCircles        ReasonCode = "validation_unique_circles"
	ReasonValidationNoAtSign             ReasonCode = "validation_no_at_sign"
	ReasonValidationURL                  ReasonCode = "validation_url"
	ReasonValidationSafeURL              ReasonCode = "validation_safeurl"
	ReasonValidationHTTPURL              ReasonCode = "validation_httpurl"
	ReasonValidationRelationType         ReasonCode = "validation_relation_type"
	ReasonValidationGeoURI               ReasonCode = "validation_geouri"
	ReasonValidationInvalid              ReasonCode = "validation_invalid"
	ReasonRelationshipContactAmbiguous   ReasonCode = "relationship_contact_ambiguous"
	ReasonRelationshipContactMissing     ReasonCode = "relationship_contact_missing"
	ReasonRelationshipSelfEdge           ReasonCode = "relationship_self_edge"
	ReasonRelationshipPartialDateMissing ReasonCode = "relationship_partial_date_missing"
	ReasonRelationshipMonthOutOfRange    ReasonCode = "relationship_month_out_of_range"
	ReasonRelationshipDayOutOfRange      ReasonCode = "relationship_day_out_of_range"
	ReasonRelationshipEndBeforeStart     ReasonCode = "relationship_end_before_start"
	ReasonRelationshipNotSuggestion      ReasonCode = "relationship_not_suggestion"
	ReasonTrashUIDInUse                  ReasonCode = "trash_uid_in_use"
	ReasonTrashSnapshotUnsupported       ReasonCode = "trash_snapshot_unsupported"
	ReasonContactBulkNoOperations        ReasonCode = "contact_bulk_no_operations"
	ReasonContactBulkFieldNotEditable    ReasonCode = "contact_bulk_field_not_editable"
	ReasonContactBulkValueEmpty          ReasonCode = "contact_bulk_value_empty"
	ReasonContactBulkValueTooLong        ReasonCode = "contact_bulk_value_too_long"

	// Per-contact field visibility overrides (issue #1997).
	ReasonContactFieldOverrideUnknownKey   ReasonCode = "contact_field_override_unknown_key"
	ReasonContactFieldOverrideStateInvalid ReasonCode = "contact_field_override_state_invalid"
	ReasonContactBulkFieldInSetAndClear    ReasonCode = "contact_bulk_field_in_set_and_clear"
	ReasonContactBulkCustomFieldNotFound   ReasonCode = "contact_bulk_custom_field_not_found"
	ReasonContactBulkCustomFieldDupe       ReasonCode = "contact_bulk_custom_field_duplicate"
	ReasonContactBulkCustomFieldInBoth     ReasonCode = "contact_bulk_custom_field_in_both"
	ReasonContactBulkCustomFieldInvalid    ReasonCode = "contact_bulk_custom_field_invalid"

	// Meerkat live import (issue #2100, services/meerkat_import_*.go).
	ReasonMeerkatUploadMissing         ReasonCode = "meerkat_upload_missing"
	ReasonMeerkatSessionNotFound       ReasonCode = "meerkat_session_not_found"
	ReasonMeerkatSessionNotOwned       ReasonCode = "meerkat_session_not_owned"
	ReasonMeerkatSessionExpired        ReasonCode = "meerkat_session_expired"
	ReasonMeerkatDBSize                ReasonCode = "meerkat_db_size"
	ReasonMeerkatUploadNotSQLite       ReasonCode = "meerkat_upload_not_sqlite"
	ReasonMeerkatUploadUnreadable      ReasonCode = "meerkat_upload_unreadable"
	ReasonMeerkatFileNotMeerkat        ReasonCode = "meerkat_file_not_meerkat"
	ReasonMeerkatDBUnreadable          ReasonCode = "meerkat_db_unreadable"
	ReasonMeerkatDBTooManyContacts     ReasonCode = "meerkat_db_too_many_contacts"
	ReasonMeerkatDBTooManyRecords      ReasonCode = "meerkat_db_too_many_records"
	ReasonMeerkatImportInProgress      ReasonCode = "meerkat_import_in_progress"
	ReasonMeerkatNotPrepared           ReasonCode = "meerkat_not_prepared"
	ReasonMeerkatAPIError              ReasonCode = "meerkat_api_error"
	ReasonMeerkatUpstreamError         ReasonCode = "meerkat_upstream_error"
	ReasonMeerkatSignInInputMissing    ReasonCode = "meerkat_sign_in_input_missing"
	ReasonMeerkatRemoteTooManyContacts ReasonCode = "meerkat_remote_too_many_contacts"
	ReasonMeerkatVersionUntested       ReasonCode = "meerkat_version_untested"
	ReasonMeerkatFetchUnreachable      ReasonCode = "meerkat_fetch_unreachable"
	ReasonMeerkatFetchUnreadable       ReasonCode = "meerkat_fetch_unreadable"
	// Constructor defaults (issue #2099).
	ReasonCommonDatabaseError            ReasonCode = "common_database_error"
	ReasonCommonDatabaseBusy             ReasonCode = "common_database_busy"
	ReasonAuthInvalidCredentials         ReasonCode = "auth_invalid_credentials" // #nosec G101 -- reason code, not a credential
	ReasonAuthTokenExpired               ReasonCode = "auth_token_expired"       // #nosec G101 -- reason code, not a credential
	ReasonAuthTokenInvalid               ReasonCode = "auth_token_invalid"       // #nosec G101 -- reason code, not a credential
	ReasonCommonClientNotSupported       ReasonCode = "common_client_not_supported"
	ReasonCommonRateLimited              ReasonCode = "common_rate_limited"
	ReasonCommonPayloadTooLarge          ReasonCode = "common_payload_too_large"
	ReasonCommonIdempotencyKeyReused     ReasonCode = "common_idempotency_key_reused"
	ReasonCommonRequestInProgress        ReasonCode = "common_request_in_progress"
	ReasonCommonRequestResultUnavailable ReasonCode = "common_request_result_unavailable"
	ReasonValidationMissingField         ReasonCode = "validation_missing_field"
	ReasonCommonUnexpectedError          ReasonCode = "common_unexpected_error"
	ReasonActivityNotFound               ReasonCode = "activity_not_found"
	ReasonActivityEndBeforeStart         ReasonCode = "activity_end_before_start"
	ReasonContactAddressNotFound         ReasonCode = "contact_address_not_found"
	ReasonAccountApiTokenNotFound        ReasonCode = "account_api_token_not_found"

	// Gallery images (ADR 0040 slice a, issue #1994).
	ReasonImageTooLarge          ReasonCode = "image_too_large"
	ReasonImagePixelsExceeded    ReasonCode = "image_pixels_exceeded"
	ReasonImageUnsupportedFormat ReasonCode = "image_unsupported_format"
	ReasonImageHEICUnsupported   ReasonCode = "image_heic_unsupported"
	ReasonImageCorrupt           ReasonCode = "image_corrupt"
	ReasonImageLimitReached      ReasonCode = "image_limit_reached"
	ReasonImageProcessingBusy    ReasonCode = "image_processing_busy"
	ReasonImageNotFound          ReasonCode = "image_not_found"

	// Reusable entities (issue #2296, ADR 0043).
	ReasonEntityNotFound            ReasonCode = "entity_not_found"
	ReasonEntityKindRequired        ReasonCode = "entity_kind_required"
	ReasonEntityKindImmutable       ReasonCode = "entity_kind_immutable"
	ReasonEntityCoreInvalid         ReasonCode = "entity_core_invalid"
	ReasonEntitySnapshotUnsupported ReasonCode = "entity_snapshot_unsupported"
	// Contact-entity links (issue #2297, ADR 0043 decision 2/3).
	// Entity merge and suggestions (issue #2299, ADR 0043 decision 8).
	ReasonEntityMergeSameEntity                         ReasonCode = "entity_merge_same_entity"
	ReasonEntityMergeKindMismatch                       ReasonCode = "entity_merge_kind_mismatch"
	ReasonEntityMergeResolutionInvalid                  ReasonCode = "entity_merge_resolution_invalid"
	ReasonEntityLinkNotFound                            ReasonCode = "entity_link_not_found"
	ReasonEntityLinkRoleInvalid                         ReasonCode = "entity_link_role_invalid"
	ReasonEntityLinkKindNotAdoptable                    ReasonCode = "entity_link_kind_not_adoptable"
	ReasonEntityLinkSourceNotFound                      ReasonCode = "entity_link_source_not_found"
	ReasonEntityLinkPrimaryConflict                     ReasonCode = "entity_link_primary_conflict"
	ReasonContactFieldDefinitionTargetImmutable         ReasonCode = "contact_field_definition_target_immutable"
	ReasonContactFieldDefinitionProjectionTargetInvalid ReasonCode = "contact_field_definition_projection_target_invalid"
	ReasonContactFieldDefinitionTargetMismatch          ReasonCode = "contact_field_definition_target_mismatch"
	// ADR 0046 lifecycle guards.
	ReasonContactFieldDefinitionShapeImmutable          ReasonCode = "contact_field_definition_shape_immutable"
	ReasonContactFieldDefinitionConstraintsIncompatible ReasonCode = "contact_field_definition_constraints_incompatible"
	ReasonContactFieldDefinitionRetired                 ReasonCode = "contact_field_definition_retired"
	ReasonContactFieldDefinitionNotRetired              ReasonCode = "contact_field_definition_not_retired"
	ReasonContactFieldDefinitionConfirmMismatch         ReasonCode = "contact_field_definition_confirm_mismatch"
	ReasonImageInsufficientStorage                      ReasonCode = "image_insufficient_storage"
	// ReasonNoteRequiresContentOrImage: a note must keep non-empty content or
	// at least one live image (ADR 0040 decision 11).
	ReasonNoteRequiresContentOrImage ReasonCode = "note_requires_content_or_image"

	ReasonAttachmentNotFound                ReasonCode = "attachment_not_found"
	ReasonAttachmentFileNotFound            ReasonCode = "attachment_file_not_found"
	ReasonAdminAuditEventNotFound           ReasonCode = "admin_audit_event_not_found"
	ReasonContactCadencePolicyNotFound      ReasonCode = "contact_cadence_policy_not_found"
	ReasonContactCadencePolicyAlreadyExists ReasonCode = "contact_cadence_policy_already_exists"
	ReasonCalendarSubscriptionNotFound      ReasonCode = "calendar_subscription_not_found"
	ReasonCircleNotFound                    ReasonCode = "circle_not_found"
	ReasonCircleAlreadyExists               ReasonCode = "circle_already_exists"

	// Standing shares (ADR 0042, issue #2290). One not-found code covers every
	// non-party / wrong-role / wrong-state / expired / blocked / entity-gone
	// case so the response is identical.
	ReasonShareGrantNotFound                        ReasonCode = "share_grant_not_found"
	ReasonShareGrantStateConflict                   ReasonCode = "share_grant_state_conflict"
	ReasonShareGrantNotEnded                        ReasonCode = "share_grant_not_ended"
	ReasonShareGrantWideningRefused                 ReasonCode = "share_grant_widening_refused"
	ReasonShareGrantAlreadyExists                   ReasonCode = "share_grant_already_exists"
	ReasonShareGrantPendingLimit                    ReasonCode = "share_grant_pending_limit"
	ReasonCircleMembershipNotFound                  ReasonCode = "circle_membership_not_found"
	ReasonCircleMembershipAlreadyExists             ReasonCode = "circle_membership_already_exists"
	ReasonContactNotFound                           ReasonCode = "contact_not_found"
	ReasonContactShareNotFound                      ReasonCode = "contact_share_not_found"
	ReasonContactSubscriptionNotFound               ReasonCode = "contact_subscription_not_found"
	ReasonContactConversationAgendaItemNotFound     ReasonCode = "contact_conversation_agenda_item_not_found"
	ReasonContactDataDecayPolicyNotFound            ReasonCode = "contact_data_decay_policy_not_found"
	ReasonContactDataDecayPolicyAlreadyExists       ReasonCode = "contact_data_decay_policy_already_exists"
	ReasonAuthDeviceGrantNotFound                   ReasonCode = "auth_device_grant_not_found" // #nosec G101 -- reason code, not a credential
	ReasonNotificationDeviceRegistrationNotFound    ReasonCode = "notification_device_registration_not_found"
	ReasonOccasionEventAttendeeNotFound             ReasonCode = "occasion_event_attendee_not_found"
	ReasonOccasionEventAttendeeAlreadyExists        ReasonCode = "occasion_event_attendee_already_exists"
	ReasonContactExternalActivityNotFound           ReasonCode = "contact_external_activity_not_found"
	ReasonContactExternalActivityAlreadyExists      ReasonCode = "contact_external_activity_already_exists"
	ReasonIntegrationExternalIdentityNotFound       ReasonCode = "integration_external_identity_not_found"
	ReasonIntegrationExternalIdentityAlreadyExists  ReasonCode = "integration_external_identity_already_exists"
	ReasonFeedNotFound                              ReasonCode = "feed_not_found"
	ReasonContactFieldDefinitionNotFound            ReasonCode = "contact_field_definition_not_found"
	ReasonContactFieldDefinitionAlreadyExists       ReasonCode = "contact_field_definition_already_exists"
	ReasonGeopulseResourceNotFound                  ReasonCode = "geopulse_resource_not_found"
	ReasonContactGiftNotFound                       ReasonCode = "contact_gift_not_found"
	ReasonHouseholdNotFound                         ReasonCode = "household_not_found"
	ReasonHouseholdMembershipNotFound               ReasonCode = "household_membership_not_found"
	ReasonHouseholdMembershipAlreadyExists          ReasonCode = "household_membership_already_exists"
	ReasonHouseholdSuggestionDismissalAlreadyExists ReasonCode = "household_suggestion_dismissal_already_exists"
	ReasonPhotoImageNotFound                        ReasonCode = "photo_image_not_found"
	ReasonImmichLinkNotFound                        ReasonCode = "immich_link_not_found"
	ReasonImmichLinkAlreadyExists                   ReasonCode = "immich_link_already_exists"
	ReasonImmichPersonNotFound                      ReasonCode = "immich_person_not_found"
	ReasonContactLifeEventNotFound                  ReasonCode = "contact_life_event_not_found"
	ReasonContactLinkFieldTypeNotFound              ReasonCode = "contact_link_field_type_not_found"
	ReasonContactLinkFieldTypeAlreadyExists         ReasonCode = "contact_link_field_type_already_exists"
	ReasonCommonMemberNotFound                      ReasonCode = "common_member_not_found"
	ReasonNextcloudFileOrFolderNotFound             ReasonCode = "nextcloud_file_or_folder_not_found"
	ReasonNextcloudLinkNotFound                     ReasonCode = "nextcloud_link_not_found"
	ReasonNextcloudLinkAlreadyExists                ReasonCode = "nextcloud_link_already_exists"
	ReasonContactNoteNotFound                       ReasonCode = "contact_note_not_found"
	ReasonOccasionEventNotFound                     ReasonCode = "occasion_event_not_found"
	ReasonOccasionObligationNotFound                ReasonCode = "occasion_obligation_not_found"
	ReasonPaperlessDocumentNotFound                 ReasonCode = "paperless_document_not_found"
	ReasonPaperlessLinkNotFound                     ReasonCode = "paperless_link_not_found"
	ReasonPaperlessLinkAlreadyExists                ReasonCode = "paperless_link_already_exists"
	ReasonAuthPasskeyNotFound                       ReasonCode = "auth_passkey_not_found"      // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyAlreadyExists                  ReasonCode = "auth_passkey_already_exists" // #nosec G101 -- reason code, not a credential
	ReasonPhotoNotFound                             ReasonCode = "photo_not_found"
	ReasonAccountPreferenceNotFound                 ReasonCode = "account_preference_not_found"
	ReasonNotificationPushSubscriptionNotFound      ReasonCode = "notification_push_subscription_not_found"
	ReasonContactReachOutSuggestionNotFound         ReasonCode = "contact_reach_out_suggestion_not_found"
	ReasonAccountRecipientUserNotFound              ReasonCode = "account_recipient_user_not_found"
	ReasonRelationshipEdgeNotFound                  ReasonCode = "relationship_edge_not_found"
	ReasonRelationshipEdgeAlreadyExists             ReasonCode = "relationship_edge_already_exists"
	ReasonContactReminderNotFound                   ReasonCode = "contact_reminder_not_found"
	ReasonContactReminderCompletionNotFound         ReasonCode = "contact_reminder_completion_not_found"
	ReasonSeafileLibraryOrFileNotFound              ReasonCode = "seafile_library_or_file_not_found"
	ReasonSeafileLinkNotFound                       ReasonCode = "seafile_link_not_found"
	ReasonSeafileLinkAlreadyExists                  ReasonCode = "seafile_link_already_exists"
	ReasonAuthSessionNotFound                       ReasonCode = "auth_session_not_found" // #nosec G101 -- reason code, not a credential
	ReasonCommonSyncConflictNotFound                ReasonCode = "common_sync_conflict_not_found"
	ReasonContactTagNotFound                        ReasonCode = "contact_tag_not_found"
	ReasonContactTaggingNotFound                    ReasonCode = "contact_tagging_not_found"
	ReasonContactTaggingAlreadyExists               ReasonCode = "contact_tagging_already_exists"
	ReasonPhotoThumbnailNotFound                    ReasonCode = "photo_thumbnail_not_found"
	ReasonAccountUserNotFound                       ReasonCode = "account_user_not_found"
	ReasonAccountUserAlreadyExists                  ReasonCode = "account_user_already_exists"
	ReasonIntegrationWebhookNotFound                ReasonCode = "integration_webhook_not_found"
	ReasonContactSomeNotFound                       ReasonCode = "contact_some_not_found"

	// Sign-in errors (issue #2101: login, 2FA, passkeys, password reset, lockout).
	ReasonAuthAccountLocked                    ReasonCode = "auth_account_locked"                        // #nosec G101 -- reason code, not a credential
	ReasonAuthPasswordBreached                 ReasonCode = "auth_password_breached"                     // #nosec G101 -- reason code, not a credential
	ReasonAuthPasswordTooLong                  ReasonCode = "auth_password_too_long"                     // #nosec G101 -- reason code, not a credential
	ReasonAuthPasswordChangeDisabledDemo       ReasonCode = "auth_password_change_disabled_demo"         // #nosec G101 -- reason code, not a credential
	ReasonAuthResetTokenInvalid                ReasonCode = "auth_reset_token_invalid"                   // #nosec G101 -- reason code, not a credential
	ReasonAuthTwoFactorAlreadyEnabled          ReasonCode = "auth_two_factor_already_enabled"            // #nosec G101 -- reason code, not a credential
	ReasonAuthTwoFactorUnavailableOIDC         ReasonCode = "auth_two_factor_unavailable_oidc"           // #nosec G101 -- reason code, not a credential
	ReasonAuthTwoFactorSetupRequired           ReasonCode = "auth_two_factor_setup_required"             // #nosec G101 -- reason code, not a credential
	ReasonAuthTwoFactorCodeInvalid             ReasonCode = "auth_two_factor_code_invalid"               // #nosec G101 -- reason code, not a credential
	ReasonAuthTwoFactorNotEnabled              ReasonCode = "auth_two_factor_not_enabled"                // #nosec G101 -- reason code, not a credential
	ReasonAuthTwoFactorLoginNotPending         ReasonCode = "auth_two_factor_login_not_pending"          // #nosec G101 -- reason code, not a credential
	ReasonAuthTwoFactorSessionInvalid          ReasonCode = "auth_two_factor_session_invalid"            // #nosec G101 -- reason code, not a credential
	ReasonAuthTwoFactorNoLongerEnabled         ReasonCode = "auth_two_factor_no_longer_enabled"          // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyNameTooLong               ReasonCode = "auth_passkey_name_too_long"                 // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyNameLengthInvalid         ReasonCode = "auth_passkey_name_length_invalid"           // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyRegistrationNotStarted    ReasonCode = "auth_passkey_registration_not_started"      // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyRegistrationFailed        ReasonCode = "auth_passkey_registration_failed"           // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyNoneRegistered            ReasonCode = "auth_passkey_none_registered"               // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyNoneRegisteredSignInAgain ReasonCode = "auth_passkey_none_registered_sign_in_again" // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyLoginNotStarted           ReasonCode = "auth_passkey_login_not_started"             // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyVerificationFailed        ReasonCode = "auth_passkey_verification_failed"           // #nosec G101 -- reason code, not a credential
	ReasonAuthPasskeyNoOtherRegistered         ReasonCode = "auth_passkey_no_other_registered"           // #nosec G101 -- reason code, not a credential
	ReasonValidationInvalidJSON                ReasonCode = "validation_invalid_json"                    // #nosec G101 -- reason code, not a credential
	ReasonValidationInvalidRequestBody         ReasonCode = "validation_invalid_request_body"            // #nosec G101 -- reason code, not a credential

	// Import assistants (issue #2103): CSV/vCard/JSContact, Monica, account bundle.
	ReasonImportSessionNotFound        ReasonCode = "import_session_not_found"
	ReasonImportSessionExpired         ReasonCode = "import_session_expired"
	ReasonImportEndpointCSVVCFOnly     ReasonCode = "import_endpoint_csv_vcf_only"
	ReasonImportEndpointVCFRecordsOnly ReasonCode = "import_endpoint_vcf_records_only"
	ReasonImportPreviewRequired        ReasonCode = "import_preview_required"
	ReasonImportFileMissing            ReasonCode = "import_file_missing"
	ReasonImportJSContactFileTooLarge  ReasonCode = "import_jscontact_file_too_large"
	ReasonImportFileNotJSContact       ReasonCode = "import_file_not_jscontact"
	ReasonCSVFileTooLarge              ReasonCode = "csv_file_too_large"
	ReasonCSVFileNotCSV                ReasonCode = "csv_file_not_csv"
	ReasonVCardFileTooLarge            ReasonCode = "vcard_file_too_large"
	ReasonVCardFileNotVCF              ReasonCode = "vcard_file_not_vcf"
	ReasonMonicaSessionNotFound        ReasonCode = "monica_session_not_found"
	ReasonMonicaSessionExpired         ReasonCode = "monica_session_expired"
	ReasonMonicaTokenRejected          ReasonCode = "monica_token_rejected"
	ReasonMonicaUrlInvalid             ReasonCode = "monica_url_invalid"
	ReasonMonicaUrlPrivate             ReasonCode = "monica_url_private"
	ReasonMonicaNotMonicaAPI           ReasonCode = "monica_not_monica_api"
	ReasonMonicaUnreachable            ReasonCode = "monica_unreachable"
	ReasonMonicaTooManyContacts        ReasonCode = "monica_too_many_contacts"
	ReasonMonicaTooManyRecords         ReasonCode = "monica_too_many_records"
	ReasonMonicaFetchInProgress        ReasonCode = "monica_fetch_in_progress"
	ReasonMonicaNotFetched             ReasonCode = "monica_not_fetched"
	ReasonBundleSessionNotFound        ReasonCode = "bundle_session_not_found"
	ReasonBundleSessionExpired         ReasonCode = "bundle_session_expired"
	ReasonBundleUploadMissing          ReasonCode = "bundle_upload_missing"
	ReasonBundleSize                   ReasonCode = "bundle_size"
	ReasonBundleUploadUnreadable       ReasonCode = "bundle_upload_unreadable"
	ReasonBundleNotBundle              ReasonCode = "bundle_not_bundle"
	ReasonBundleVersionUnsupported     ReasonCode = "bundle_version_unsupported"
	ReasonBundleTooManyContacts        ReasonCode = "bundle_too_many_contacts"
	ReasonBundleTooManyRecords         ReasonCode = "bundle_too_many_records"
	ReasonBundleImportInProgress       ReasonCode = "bundle_import_in_progress"
	ReasonBundleNotPrepared            ReasonCode = "bundle_not_prepared"

	// Per-user concurrent-session cap (issue #2916) and the custom-field
	// "map" decision naming no usable definition (issue #2909).
	ReasonImportSessionLimit             ReasonCode = "import_session_limit"
	ReasonImportFieldMappingUnknownField ReasonCode = "import_field_mapping_unknown_field"
	// Account, admin, API-token and contact-share errors (issue #2102).
	ReasonAuthRequired                          ReasonCode = "auth_required"
	ReasonAuthRegistrationDisabled              ReasonCode = "auth_registration_disabled"
	ReasonAuthUserIDInvalid                     ReasonCode = "auth_user_id_invalid"
	ReasonAuthUserNotFound                      ReasonCode = "auth_user_not_found"
	ReasonAuthAuthorizationTokenRequired        ReasonCode = "auth_authorization_token_required"    // #nosec G101 -- reason code, not a credential
	ReasonAuthAuthorizationHeaderNotBearer      ReasonCode = "auth_authorization_header_not_bearer" // #nosec G101 -- reason code, not a credential
	ReasonAuthBearerTokenInvalid                ReasonCode = "auth_bearer_token_invalid"            // #nosec G101 -- reason code, not a credential
	ReasonAuthBearerTokenExpired                ReasonCode = "auth_bearer_token_expired"            // #nosec G101 -- reason code, not a credential
	ReasonAuthBearerTokenMalformed              ReasonCode = "auth_bearer_token_malformed"          // #nosec G101 -- reason code, not a credential
	ReasonAuthBearerTokenSignatureInvalid       ReasonCode = "auth_bearer_token_signature_invalid"  // #nosec G101 -- reason code, not a credential
	ReasonAuthSessionExpired                    ReasonCode = "auth_session_expired"
	ReasonAuthTokenScopedCardDAV                ReasonCode = "auth_token_scoped_carddav" // #nosec G101 -- reason code, not a credential
	ReasonAuthTokenScopedCalDAV                 ReasonCode = "auth_token_scoped_caldav"  // #nosec G101 -- reason code, not a credential
	ReasonAdminAPITokenForbidden                ReasonCode = "admin_api_token_forbidden" // #nosec G101 -- reason code, not a credential
	ReasonAdminAccessRequired                   ReasonCode = "admin_access_required"
	ReasonAdminUserIDInvalid                    ReasonCode = "admin_user_id_invalid"
	ReasonAdminRoleChangeOtherAdminForbidden    ReasonCode = "admin_role_change_other_admin_forbidden"
	ReasonAdminLastAdminRemovalForbidden        ReasonCode = "admin_last_admin_removal_forbidden"
	ReasonAdminDeleteSelfForbidden              ReasonCode = "admin_delete_self_forbidden"
	ReasonAdminDeleteOtherAdminForbidden        ReasonCode = "admin_delete_other_admin_forbidden"
	ReasonAccountLanguageInvalid                ReasonCode = "account_language_invalid"
	ReasonAccountLanguageUnsupported            ReasonCode = "account_language_unsupported"
	ReasonAccountDateFormatInvalid              ReasonCode = "account_date_format_invalid"
	ReasonAccountDateFormatUnsupported          ReasonCode = "account_date_format_unsupported"
	ReasonAccountTimeFormatInvalid              ReasonCode = "account_time_format_invalid"
	ReasonAccountTimeFormatUnsupported          ReasonCode = "account_time_format_unsupported"
	ReasonAccountDAVPasswordRequiresNoTwoFactor ReasonCode = "account_dav_password_requires_no_two_factor" // #nosec G101 -- reason code, not a credential
	ReasonAccountCurrentPasswordIncorrect       ReasonCode = "account_current_password_incorrect"          // #nosec G101 -- reason code, not a credential
	ReasonAccountNewPasswordSameAsCurrent       ReasonCode = "account_new_password_same_as_current"        // #nosec G101 -- reason code, not a credential
	ReasonAccountDeletionDisabledDemo           ReasonCode = "account_deletion_disabled_demo"
	ReasonAccountSoleAdminPromotionRequired     ReasonCode = "account_sole_admin_promotion_required"
	ReasonAccountAPITokenScopesRequired         ReasonCode = "account_api_token_scopes_required"           // #nosec G101 -- reason code, not a credential
	ReasonAccountAPITokenScopeUnknown           ReasonCode = "account_api_token_scope_unknown"             // #nosec G101 -- reason code, not a credential
	ReasonAccountAPITokenExpiryConflict         ReasonCode = "account_api_token_expiry_conflict"           // #nosec G101 -- reason code, not a credential
	ReasonAccountAPITokenNeverExpiresNotAllowed ReasonCode = "account_api_token_never_expires_not_allowed" // #nosec G101 -- reason code, not a credential
	ReasonAccountAPITokenAlreadyRevoked         ReasonCode = "account_api_token_already_revoked"           // #nosec G101 -- reason code, not a credential
	ReasonValidationIDNotPositiveInteger        ReasonCode = "validation_id_not_positive_integer"
	ReasonContactShareWithSelf                  ReasonCode = "contact_share_with_self"
	ReasonContactShareSectionUnknown            ReasonCode = "contact_share_section_unknown"
	ReasonContactShareAlreadyResponded          ReasonCode = "contact_share_already_responded"
	ReasonContactShareSessionMismatch           ReasonCode = "contact_share_session_mismatch"

	// Integration errors (issue #2104).
	ReasonImmichApiKeyInvalid                 ReasonCode = "immich_api_key_invalid" // #nosec G101 -- reason code, not a credential
	ReasonImmichBaseUrlInvalid                ReasonCode = "immich_base_url_invalid"
	ReasonImmichRedirect                      ReasonCode = "immich_redirect"
	ReasonImmichUpstreamError                 ReasonCode = "immich_upstream_error"
	ReasonImmichResponseUnparseable           ReasonCode = "immich_response_unparseable"
	ReasonImmichUnreachable                   ReasonCode = "immich_unreachable"
	ReasonImmichApiKeyRequired                ReasonCode = "immich_api_key_required"   // #nosec G101 -- reason code, not a credential
	ReasonSeafileApiTokenInvalid              ReasonCode = "seafile_api_token_invalid" // #nosec G101 -- reason code, not a credential
	ReasonSeafileBaseUrlInvalid               ReasonCode = "seafile_base_url_invalid"
	ReasonSeafileRedirect                     ReasonCode = "seafile_redirect"
	ReasonSeafileUpstreamError                ReasonCode = "seafile_upstream_error"
	ReasonSeafileResponseUnparseable          ReasonCode = "seafile_response_unparseable"
	ReasonSeafileUnreachable                  ReasonCode = "seafile_unreachable"
	ReasonSeafileApiTokenRequired             ReasonCode = "seafile_api_token_required" // #nosec G101 -- reason code, not a credential
	ReasonPaperlessApiTokenInvalid            ReasonCode = "paperless_api_token_invalid"
	ReasonPaperlessBaseUrlInvalid             ReasonCode = "paperless_base_url_invalid"
	ReasonPaperlessRedirect                   ReasonCode = "paperless_redirect"
	ReasonPaperlessUpstreamError              ReasonCode = "paperless_upstream_error"
	ReasonPaperlessResponseUnparseable        ReasonCode = "paperless_response_unparseable"
	ReasonPaperlessUnreachable                ReasonCode = "paperless_unreachable"
	ReasonPaperlessApiTokenRequired           ReasonCode = "paperless_api_token_required"
	ReasonGeopulseApiTokenInvalid             ReasonCode = "geopulse_api_token_invalid" // #nosec G101 -- reason code, not a credential
	ReasonGeopulseBaseUrlInvalid              ReasonCode = "geopulse_base_url_invalid"
	ReasonGeopulseRedirect                    ReasonCode = "geopulse_redirect"
	ReasonGeopulseUpstreamError               ReasonCode = "geopulse_upstream_error"
	ReasonGeopulseResponseUnparseable         ReasonCode = "geopulse_response_unparseable"
	ReasonGeopulseUnreachable                 ReasonCode = "geopulse_unreachable"
	ReasonGeopulseApiTokenRequired            ReasonCode = "geopulse_api_token_required" // #nosec G101 -- reason code, not a credential
	ReasonWebdavAppPasswordInvalid            ReasonCode = "webdav_app_password_invalid" // #nosec G101 -- reason code, not a credential
	ReasonWebdavBaseUrlInvalid                ReasonCode = "webdav_base_url_invalid"
	ReasonWebdavRedirect                      ReasonCode = "webdav_redirect"
	ReasonWebdavUpstreamError                 ReasonCode = "webdav_upstream_error"
	ReasonWebdavResponseUnparseable           ReasonCode = "webdav_response_unparseable"
	ReasonWebdavUnreachable                   ReasonCode = "webdav_unreachable"
	ReasonWebdavAppPasswordRequired           ReasonCode = "webdav_app_password_required" // #nosec G101 -- reason code, not a credential
	ReasonImmichPersonIdRequired              ReasonCode = "immich_person_id_required"
	ReasonPaperlessDocumentIdRequired         ReasonCode = "paperless_document_id_required"
	ReasonWebdavPathRequired                  ReasonCode = "webdav_path_required"
	ReasonSeafileRepoAndPathRequired          ReasonCode = "seafile_repo_and_path_required"
	ReasonGeopulseDateRequired                ReasonCode = "geopulse_date_required"
	ReasonGeopulseDateInvalid                 ReasonCode = "geopulse_date_invalid"
	ReasonGeopulseTokenUndecryptable          ReasonCode = "geopulse_token_undecryptable" // #nosec G101 -- reason code, not a credential
	ReasonImmichSvgUnsupported                ReasonCode = "immich_svg_unsupported"
	ReasonIntegrationRequestInvalid           ReasonCode = "integration_request_invalid"
	ReasonIntegrationIdInvalid                ReasonCode = "integration_id_invalid"
	ReasonIntegrationPasswordReentryRequired  ReasonCode = "integration_password_reentry_required"
	ReasonIntegrationWebhookLimit             ReasonCode = "integration_webhook_limit"
	ReasonCalendarSubscriptionLimit           ReasonCode = "calendar_subscription_limit"
	ReasonCalendarUrlSchemeInvalid            ReasonCode = "calendar_url_scheme_invalid"
	ReasonCalendarUrlInvalid                  ReasonCode = "calendar_url_invalid"
	ReasonCalendarAuthFailed                  ReasonCode = "calendar_auth_failed"
	ReasonCalendarNotFoundAtUrl               ReasonCode = "calendar_not_found_at_url"
	ReasonCalendarPrivateAddress              ReasonCode = "calendar_private_address"
	ReasonCalendarResponseTooLarge            ReasonCode = "calendar_response_too_large"
	ReasonCalendarDataUnparseable             ReasonCode = "calendar_data_unparseable"
	ReasonCalendarUnreachable                 ReasonCode = "calendar_unreachable"
	ReasonContactSubscriptionLimit            ReasonCode = "contact_subscription_limit"
	ReasonContactSubscriptionUrlSchemeInvalid ReasonCode = "contact_subscription_url_scheme_invalid"
	ReasonContactSubscriptionUrlInvalid       ReasonCode = "contact_subscription_url_invalid"
	ReasonContactSubscriptionAuthFailed       ReasonCode = "contact_subscription_auth_failed"
	ReasonContactSubscriptionNotFoundAtUrl    ReasonCode = "contact_subscription_not_found_at_url"
	ReasonContactSubscriptionPrivateAddress   ReasonCode = "contact_subscription_private_address"
	ReasonContactSubscriptionResponseTooLarge ReasonCode = "contact_subscription_response_too_large"
	ReasonContactSubscriptionDataUnparseable  ReasonCode = "contact_subscription_data_unparseable"
	ReasonContactSubscriptionUnreachable      ReasonCode = "contact_subscription_unreachable"
	ReasonNotificationUrlInvalid              ReasonCode = "notification_url_invalid"
	ReasonNotificationPushSubscriptionLimit   ReasonCode = "notification_push_subscription_limit"
	ReasonNotificationDeviceRegistrationLimit ReasonCode = "notification_device_registration_limit"
	ReasonFeedLimitReached                    ReasonCode = "feed_limit_reached"
	ReasonFeedEntityIdNotAllowed              ReasonCode = "feed_entity_id_not_allowed"

	// Remaining contact/core-entity and request-validation errors (issue #2105).
	ReasonAccountAttachmentQuotaReached ReasonCode = "account_attachment_quota_reached"
	ReasonAccountResourceQuotaReached   ReasonCode = "account_resource_quota_reached"
	ReasonAdminErrorWindowInvalid       ReasonCode = "admin_error_window_invalid"
	ReasonAttachmentFileMissing         ReasonCode = "attachment_file_missing"
	ReasonAttachmentFileTooLarge        ReasonCode = "attachment_file_too_large"
	ReasonAttachmentInvalidID           ReasonCode = "attachment_invalid_id"
	ReasonAttachmentMetadataStripFailed ReasonCode = "attachment_metadata_strip_failed"
	ReasonAttachmentUnsupportedType     ReasonCode = "attachment_unsupported_type"
	ReasonAuditEventPastRetention       ReasonCode = "audit_event_past_retention"
	ReasonAuditUndoEntityUnsupported    ReasonCode = "audit_undo_entity_unsupported"
	ReasonAuditUndoUpdateOnly           ReasonCode = "audit_undo_update_only"
	// RFC 8628 device authorization (issue #3440). The poll errors carry the
	// RFC error token in details.error as well.
	ReasonAuthDeviceAuthPending                 ReasonCode = "auth_device_auth_pending"
	ReasonAuthDeviceAuthSlowDown                ReasonCode = "auth_device_auth_slow_down"
	ReasonAuthDeviceAuthDenied                  ReasonCode = "auth_device_auth_denied"
	ReasonAuthDeviceAuthExpired                 ReasonCode = "auth_device_auth_expired"
	ReasonAuthDeviceAuthInvalidGrant            ReasonCode = "auth_device_auth_invalid_grant"
	ReasonAuthDeviceAuthUserCodeInvalid         ReasonCode = "auth_device_auth_user_code_invalid"
	ReasonAuthDeviceAuthInvalidRequest          ReasonCode = "auth_device_auth_invalid_request"
	ReasonAuthDeviceAuthInvalidClient           ReasonCode = "auth_device_auth_invalid_client"
	ReasonAuthDeviceAuthInvalidScope            ReasonCode = "auth_device_auth_invalid_scope"
	ReasonAuthDeviceAuthUnsupportedGrantType    ReasonCode = "auth_device_auth_unsupported_grant_type"
	ReasonAuthInteractiveSessionRequired        ReasonCode = "auth_interactive_session_required"
	ReasonAuthLoginRequestInvalid               ReasonCode = "auth_login_request_invalid"
	ReasonAuthPasskeyRemovalVerifyOther         ReasonCode = "auth_passkey_removal_verify_other" // #nosec G101 -- reason code, not a credential
	ReasonAuthTokenScopeRequired                ReasonCode = "auth_token_scope_required"         // #nosec G101 -- reason code, not a credential
	ReasonAuthWebAuthnConfigInvalid             ReasonCode = "auth_webauthn_config_invalid"
	ReasonBundleExportTooLarge                  ReasonCode = "bundle_export_too_large"
	ReasonCalendarSyncFailed                    ReasonCode = "calendar_sync_failed"
	ReasonCommonIdempotencyKeyTooLong           ReasonCode = "common_idempotency_key_too_long"
	ReasonCommonPreconditionFailed              ReasonCode = "common_precondition_failed"
	ReasonCommonRequestBodyTooLarge             ReasonCode = "common_request_body_too_large"
	ReasonCommonRequestBodyUnreadable           ReasonCode = "common_request_body_unreadable"
	ReasonContactAddressAlreadyExists           ReasonCode = "contact_address_already_exists"
	ReasonContactAddressKeyRequired             ReasonCode = "contact_address_key_required"
	ReasonContactAddressSensitive               ReasonCode = "contact_address_sensitive"
	ReasonContactAddressSourceKindInvalid       ReasonCode = "contact_address_source_kind_invalid"
	ReasonContactAddressSuggestionStale         ReasonCode = "contact_address_suggestion_stale"
	ReasonContactBulkCircleRequired             ReasonCode = "contact_bulk_circle_required"
	ReasonContactBulkTagRequired                ReasonCode = "contact_bulk_tag_required"
	ReasonContactDerivedRebuildInProgress       ReasonCode = "contact_derived_rebuild_in_progress"
	ReasonContactFieldDefinitionUnknown         ReasonCode = "contact_field_definition_unknown"
	ReasonContactFieldOrderIncomplete           ReasonCode = "contact_field_order_incomplete"
	ReasonContactFieldValueInvalid              ReasonCode = "contact_field_value_invalid"
	ReasonContactGiftCurrencyRequired           ReasonCode = "contact_gift_currency_required"
	ReasonContactHasContactInfoInvalid          ReasonCode = "contact_has_contact_info_invalid"
	ReasonContactSavedViewNotFound              ReasonCode = "contact_saved_view_not_found"
	ReasonContactSavedViewAlreadyExists         ReasonCode = "contact_saved_view_already_exists"
	ReasonContactInvalidID                      ReasonCode = "contact_invalid_id"
	ReasonContactLifeEventEndBeforeStart        ReasonCode = "contact_life_event_end_before_start"
	ReasonContactLinkFieldOrderIncomplete       ReasonCode = "contact_link_field_order_incomplete"
	ReasonContactMergeSameID                    ReasonCode = "contact_merge_same_id"
	ReasonContactMergeUnresolvedConflicts       ReasonCode = "contact_merge_unresolved_conflicts"
	ReasonContactPreferenceLevelInvalid         ReasonCode = "contact_preference_level_invalid"
	ReasonContactSearchTooLong                  ReasonCode = "contact_search_too_long"
	ReasonContactSharePayloadInvalid            ReasonCode = "contact_share_payload_invalid"
	ReasonContactSortSinceConflict              ReasonCode = "contact_sort_since_conflict"
	ReasonContactSubscriptionSyncFailed         ReasonCode = "contact_subscription_sync_failed"
	ReasonContactSyncConflictAlreadyResolved    ReasonCode = "contact_sync_conflict_already_resolved"
	ReasonContactSyncConflictRestoreFailed      ReasonCode = "contact_sync_conflict_restore_failed"
	ReasonContactUIDImmutable                   ReasonCode = "contact_uid_immutable"
	ReasonExportAuditLimit                      ReasonCode = "export_audit_limit"
	ReasonExportContactsLimit                   ReasonCode = "export_contacts_limit"
	ReasonExportFormatInvalid                   ReasonCode = "export_format_invalid"
	ReasonExportSelectionInvalid                ReasonCode = "export_selection_invalid"
	ReasonGeocoderCredentialsRejected           ReasonCode = "geocoder_credentials_rejected" // #nosec G101 -- reason code, not a credential
	ReasonGeocoderDisabled                      ReasonCode = "geocoder_disabled"
	ReasonGeocoderNoResult                      ReasonCode = "geocoder_no_result"
	ReasonGeocoderPrivateAddress                ReasonCode = "geocoder_private_address"
	ReasonGeocoderRateLimited                   ReasonCode = "geocoder_rate_limited"
	ReasonGeocoderResponseUnusable              ReasonCode = "geocoder_response_unusable"
	ReasonGeocoderUnreachable                   ReasonCode = "geocoder_unreachable"
	ReasonGraphDepthInvalid                     ReasonCode = "graph_depth_invalid"
	ReasonGraphDepthNotPositive                 ReasonCode = "graph_depth_not_positive"
	ReasonGraphDepthTooLarge                    ReasonCode = "graph_depth_too_large"
	ReasonGraphFromRequired                     ReasonCode = "graph_from_required"
	ReasonGraphFullInvalid                      ReasonCode = "graph_full_invalid"
	ReasonHouseholdAddressStale                 ReasonCode = "household_address_stale"
	ReasonHouseholdAddressMissing               ReasonCode = "household_address_missing"
	ReasonHouseholdAddressSensitiveSource       ReasonCode = "household_address_sensitive_source"
	ReasonHouseholdMembersAddressMismatch       ReasonCode = "household_members_address_mismatch"
	ReasonHouseholdMembersAlreadyTogether       ReasonCode = "household_members_already_together"
	ReasonHouseholdMembersDistinctRequired      ReasonCode = "household_members_distinct_required"
	ReasonHouseholdMembersDistinctRequiredShort ReasonCode = "household_members_distinct_required_short"
	ReasonHouseholdMembersRequired              ReasonCode = "household_members_required"
	ReasonHouseholdSuggestionDismissed          ReasonCode = "household_suggestion_dismissed"
	ReasonHouseholdSuggestionMemberStale        ReasonCode = "household_suggestion_member_stale"
	ReasonHouseholdSuggestionStale              ReasonCode = "household_suggestion_stale"
	ReasonHouseholdTypeInvalid                  ReasonCode = "household_type_invalid"
	ReasonImportCSVNotText                      ReasonCode = "import_csv_not_text"
	ReasonImportDiskSpaceLow                    ReasonCode = "import_disk_space_low"
	ReasonImportFieldMappingTargetInvalid       ReasonCode = "import_field_mapping_target_invalid"
	ReasonImportFieldMappingsInvalid            ReasonCode = "import_field_mappings_invalid"
	ReasonImportRowDateInvalid                  ReasonCode = "import_row_date_invalid"
	ReasonImportFileUnreadable                  ReasonCode = "import_file_unreadable"
	ReasonIntegrationRequestBodyInvalid         ReasonCode = "integration_request_body_invalid"
	ReasonIntegrationSaveFailed                 ReasonCode = "integration_save_failed"
	ReasonOccasionAnchorDateIncomplete          ReasonCode = "occasion_anchor_date_incomplete"
	ReasonOccasionAnchorDateInvalid             ReasonCode = "occasion_anchor_date_invalid"
	ReasonOccasionAnchorDateRequired            ReasonCode = "occasion_anchor_date_required"
	ReasonOccasionDaysInvalid                   ReasonCode = "occasion_days_invalid"
	ReasonOccasionEventCirclesRequired          ReasonCode = "occasion_event_circles_required"
	ReasonOccasionEventEndBeforeStart           ReasonCode = "occasion_event_end_before_start"
	ReasonOccasionEventTimeInvalid              ReasonCode = "occasion_event_time_invalid"
	ReasonOccasionKindInvalid                   ReasonCode = "occasion_kind_invalid"
	ReasonPhotoFetchFailed                      ReasonCode = "photo_fetch_failed"
	ReasonPhotoFileTooLarge                     ReasonCode = "photo_file_too_large"
	ReasonPhotoInvalidPath                      ReasonCode = "photo_invalid_path"
	ReasonPhotoProcessFailed                    ReasonCode = "photo_process_failed"
	ReasonPhotoSvgUnsupported                   ReasonCode = "photo_svg_unsupported"
	ReasonPhotoUploadsDisabledDemo              ReasonCode = "photo_uploads_disabled_demo"
	ReasonRelationshipSuggestionStale           ReasonCode = "relationship_suggestion_stale"
	ReasonSearchLimitInvalid                    ReasonCode = "search_limit_invalid"
	ReasonSearchQueryRequired                   ReasonCode = "search_query_required"
	ReasonSearchQueryTooLong                    ReasonCode = "search_query_too_long"
	ReasonSearchRebuildInProgress               ReasonCode = "search_rebuild_in_progress"
	ReasonTimelineBucketInvalid                 ReasonCode = "timeline_bucket_invalid"
	ReasonTimelineTypeInvalid                   ReasonCode = "timeline_type_invalid"
	ReasonValidationCursorExpired               ReasonCode = "validation_cursor_expired"
	ReasonValidationCursorInvalid               ReasonCode = "validation_cursor_invalid"
	ReasonValidationDataNotFound                ReasonCode = "validation_data_not_found"
	ReasonValidationDataTypeInvalid             ReasonCode = "validation_data_type_invalid"
	ReasonValidationRequestBodyInvalid          ReasonCode = "validation_request_body_invalid"
	ReasonValidationRequestFailed               ReasonCode = "validation_request_failed"
	ReasonValidationSinceInvalid                ReasonCode = "validation_since_invalid"
	ReasonValidationSortInvalid                 ReasonCode = "validation_sort_invalid"
	ReasonValidationTimestampInvalid            ReasonCode = "validation_timestamp_invalid"
)

var reasonRegistry = map[ReasonCode]reasonSpec{
	ReasonCommonTestOnly: {Template: "Test {n}", Params: []string{"n"}},

	ReasonCircleColorInvalid:         {Template: "The colour must be one of the palette colours"},
	ReasonCircleSyncScopeOutOfScope:  {Template: "The contact is outside this device's CardDAV sync scope"},
	ReasonCircleSyncScopeNoDefault:   {Template: "No default circle is configured for the CardDAV sync scope"},
	ReasonImportCirclesNotFound:      {Template: "One or more circles were not found"},
	ReasonImportTagsNotFound:         {Template: "One or more tags were not found"},
	ReasonValidationCursorMalformed:  {Template: "The cursor id is malformed"},
	ReasonValidationActivityIDsRange: {Template: "Must contain between 1 and 100 ids"},
	ReasonValidationTimezoneInvalid:  {Template: "tz must be an IANA time zone name such as Europe/Berlin"},

	// Struct-tag validation (issue #2105). The template is the English that
	// middleware.formatValidationError produced, with the field name (and
	// min/max bound) as params.
	ReasonValidationRequired:             {Template: "{field} is required", Params: []string{"field"}},
	ReasonValidationEmail:                {Template: "{field} must be a valid email address", Params: []string{"field"}},
	ReasonValidationMin:                  {Template: "{field} must be at least {min} characters", Params: []string{"field", "min"}},
	ReasonValidationMax:                  {Template: "{field} must be at most {max} characters", Params: []string{"field", "max"}},
	ReasonValidationPhone:                {Template: "{field} must be a valid phone number", Params: []string{"field"}},
	ReasonValidationBirthday:             {Template: "{field} must be in YYYY-MM-DD format (use --MM-DD if year unknown)", Params: []string{"field"}},
	ReasonValidationStrongPassword:       {Template: "{field} is too weak. Use a longer password (15+ characters) or a passphrase (20+ characters). Avoid common passwords.", Params: []string{"field"}},
	ReasonValidationUniqueCircles:        {Template: "{field} cannot contain duplicate circles", Params: []string{"field"}},
	ReasonValidationNoAtSign:             {Template: "{field} cannot contain the @ character", Params: []string{"field"}},
	ReasonValidationURL:                  {Template: "{field} must be a valid URL", Params: []string{"field"}},
	ReasonValidationSafeURL:              {Template: "{field} uses an unsafe URL scheme", Params: []string{"field"}},
	ReasonValidationHTTPURL:              {Template: "{field} must be an http:// or https:// URL", Params: []string{"field"}},
	ReasonValidationRelationType:         {Template: "{field} must be a known relationship type", Params: []string{"field"}},
	ReasonValidationGeoURI:               {Template: "{field} must be a geo: URI with latitude -90..90 and longitude -180..180", Params: []string{"field"}},
	ReasonValidationInvalid:              {Template: "{field} is invalid", Params: []string{"field"}},
	ReasonRelationshipContactAmbiguous:   {Template: "Specify either an existing contact or a new contact, not both"},
	ReasonRelationshipContactMissing:     {Template: "Specify an existing contact or a new contact"},
	ReasonRelationshipSelfEdge:           {Template: "The source and target must be different contacts"},
	ReasonRelationshipPartialDateMissing: {Template: "A date must include at least a year, month or day"},
	ReasonRelationshipMonthOutOfRange:    {Template: "The month must be between 1 and 12"},
	ReasonRelationshipDayOutOfRange:      {Template: "The day must be between 1 and 31"},
	ReasonRelationshipEndBeforeStart:     {Template: "The end date cannot be before the start date"},
	ReasonRelationshipNotSuggestion:      {Template: "This relationship is not a pending suggestion"},
	ReasonTrashUIDInUse:                  {Template: "A live contact already uses this contact's UID; merge or delete it first"},
	ReasonTrashSnapshotUnsupported:       {Template: "This contact's deletion snapshot is not supported by this version; it can still be deleted permanently"},
	ReasonContactBulkNoOperations:        {Template: "Provide at least one of set, clear, custom_set or custom_clear"},
	ReasonContactBulkFieldNotEditable:    {Template: "{field} is not bulk-editable", Params: []string{"field"}},
	ReasonContactBulkValueEmpty:          {Template: "{field} must not be empty; list it in clear to empty it", Params: []string{"field"}},
	ReasonContactBulkValueTooLong:        {Template: "{field} must be at most {limit} characters", Params: []string{"field", "limit"}},

	ReasonContactFieldOverrideUnknownKey:   {Template: "{field} is not a field that can be shown or hidden", Params: []string{"field"}},
	ReasonContactFieldOverrideStateInvalid: {Template: "{field} must be inherit, show or hide", Params: []string{"field"}},
	ReasonContactBulkFieldInSetAndClear:    {Template: "{field} cannot be in both set and clear", Params: []string{"field"}},
	ReasonContactBulkCustomFieldNotFound:   {Template: "A custom field definition was not found or is not yours"},
	ReasonContactBulkCustomFieldDupe:       {Template: "A custom field definition appears more than once"},
	ReasonContactBulkCustomFieldInBoth:     {Template: "A custom field cannot be in both custom_set and custom_clear"},
	ReasonContactBulkCustomFieldInvalid:    {Template: "{field} has an invalid value", Params: []string{"field"}},

	ReasonMeerkatUploadMissing:         {Template: "No file uploaded"},
	ReasonMeerkatSessionNotFound:       {Template: "Import session expired or not found"},
	ReasonMeerkatSessionNotOwned:       {Template: "Session does not belong to current user"},
	ReasonMeerkatSessionExpired:        {Template: "Import session expired"},
	ReasonMeerkatDBSize:                {Template: "The database file is empty or larger than the 100 MB limit"},
	ReasonMeerkatUploadNotSQLite:       {Template: "Upload a Meerkat SQLite database (.db, .sqlite or .sqlite3)"},
	ReasonMeerkatUploadUnreadable:      {Template: "The upload could not be read"},
	ReasonMeerkatFileNotMeerkat:        {Template: "That file is not a Meerkat database"},
	ReasonMeerkatDBUnreadable:          {Template: "The database could not be read as a Meerkat database"},
	ReasonMeerkatDBTooManyContacts:     {Template: "This database has more contacts than the import supports"},
	ReasonMeerkatDBTooManyRecords:      {Template: "This database has more records than the import supports"},
	ReasonMeerkatImportInProgress:      {Template: "This import is already being prepared"},
	ReasonMeerkatNotPrepared:           {Template: "The Meerkat database is not prepared yet"},
	ReasonMeerkatAPIError:              {Template: "{reason}", Params: []string{"reason"}},
	ReasonMeerkatUpstreamError:         {Template: "{reason}", Params: []string{"reason"}},
	ReasonMeerkatSignInInputMissing:    {Template: "Enter a Meerkat API token, or a username and password"},
	ReasonMeerkatRemoteTooManyContacts: {Template: "Contacts on this Meerkat account: {total}. The import supports at most {max}", Params: []string{"total", "max"}},
	ReasonMeerkatVersionUntested:       {Template: "This Meerkat version is not tested with the importer. Confirm to try anyway; nothing is written until you review the preview."},
	ReasonMeerkatFetchUnreachable:      {Template: "The Meerkat instance could not be reached"},
	ReasonMeerkatFetchUnreadable:       {Template: "The Meerkat server sent a response the importer could not read. Check the URL"},
	// Constructor defaults (issue #2099).
	ReasonCommonDatabaseError:                           {Template: "Something went wrong while saving or loading your data"},
	ReasonCommonDatabaseBusy:                            {Template: "The server is busy. Try again in a moment"},
	ReasonAuthInvalidCredentials:                        {Template: "Invalid username, email or password"},
	ReasonAuthTokenExpired:                              {Template: "Your session has expired. Sign in again"},
	ReasonAuthTokenInvalid:                              {Template: "Your session is no longer valid. Sign in again"},
	ReasonCommonClientNotSupported:                      {Template: "This app version is no longer supported. Update to {required_version} or later", Params: []string{"required_version"}},
	ReasonCommonRateLimited:                             {Template: "Too many requests. Try again later"},
	ReasonCommonPayloadTooLarge:                         {Template: "The upload is too large"},
	ReasonCommonIdempotencyKeyReused:                    {Template: "Idempotency-Key was already used for a different request; use a fresh key"},
	ReasonCommonRequestInProgress:                       {Template: "a request with this Idempotency-Key is still being processed; retry shortly"},
	ReasonCommonRequestResultUnavailable:                {Template: "a previous request with this Idempotency-Key completed but its response is not available for replay; do not resubmit it with this key"},
	ReasonValidationMissingField:                        {Template: "Required field '{field}' is missing", Params: []string{"field"}},
	ReasonCommonUnexpectedError:                         {Template: "An unexpected error occurred"},
	ReasonActivityNotFound:                              {Template: "Activity not found"},
	ReasonActivityEndBeforeStart:                        {Template: "The end date cannot be before the start date"},
	ReasonContactAddressNotFound:                        {Template: "Address not found"},
	ReasonAccountApiTokenNotFound:                       {Template: "API token not found"},
	ReasonImageTooLarge:                                 {Template: "File too large. Maximum size is {max_mb}MB", Params: []string{"max_mb"}},
	ReasonImagePixelsExceeded:                           {Template: "Image dimensions exceed the {max_pixels} pixel limit", Params: []string{"max_pixels"}},
	ReasonImageUnsupportedFormat:                        {Template: "Unsupported image format; use JPEG, PNG or GIF"},
	ReasonImageHEICUnsupported:                          {Template: "HEIC images are not supported; convert to JPEG first"},
	ReasonImageCorrupt:                                  {Template: "The image is corrupt or truncated"},
	ReasonImageLimitReached:                             {Template: "This item already has the maximum of {limit} images", Params: []string{"limit"}},
	ReasonImageProcessingBusy:                           {Template: "Image processing is busy; try again shortly"},
	ReasonImageNotFound:                                 {Template: "Image not found"},
	ReasonEntityNotFound:                                {Template: "Organisation, place or pet not found"},
	ReasonEntityKindRequired:                            {Template: "kind is required and must be organisation, place or pet"},
	ReasonEntityKindImmutable:                           {Template: "The kind cannot be changed; delete it and create a new one"},
	ReasonEntityCoreInvalid:                             {Template: "{reason}", Params: []string{"reason"}},
	ReasonEntitySnapshotUnsupported:                     {Template: "This item's deletion snapshot is not supported by this version"},
	ReasonEntityMergeSameEntity:                         {Template: "An organisation, place or pet cannot be merged into itself"},
	ReasonEntityMergeKindMismatch:                       {Template: "Only items of the same kind can be merged"},
	ReasonEntityMergeResolutionInvalid:                  {Template: "{reason}", Params: []string{"reason"}},
	ReasonEntityLinkNotFound:                            {Template: "Link to organisation, place or pet not found"},
	ReasonEntityLinkRoleInvalid:                         {Template: "That role is not valid for this kind"},
	ReasonEntityLinkKindNotAdoptable:                    {Template: "This item has no organisation or address value to adopt into the contact"},
	ReasonEntityLinkSourceNotFound:                      {Template: "The contact has no such organisation or address"},
	ReasonEntityLinkPrimaryConflict:                     {Template: "Another change to this contact's primary link happened at the same time; try again"},
	ReasonContactFieldDefinitionTargetImmutable:         {Template: "A field definition's target cannot be changed"},
	ReasonContactFieldDefinitionProjectionTargetInvalid: {Template: "Only contact field definitions can use a vcard projection; use internal-only"},
	ReasonContactFieldDefinitionTargetMismatch:          {Template: "The field definition does not target this kind of record"},
	ReasonContactFieldDefinitionShapeImmutable:          {Template: "A field definition's type and multi setting cannot be changed once values exist"},
	ReasonContactFieldDefinitionConstraintsIncompatible: {Template: "{count} existing value(s) would no longer be valid under the new constraints", Params: []string{"count"}},
	ReasonContactFieldDefinitionRetired:                 {Template: "This field definition is retired; restore it before editing"},
	ReasonContactFieldDefinitionNotRetired:              {Template: "Only a retired field definition can be purged; retire it first"},
	ReasonContactFieldDefinitionConfirmMismatch:         {Template: "Purge confirmation must match the field definition's key"},
	ReasonNoteRequiresContentOrImage:                    {Template: "A note needs text or at least one image"},
	ReasonImageInsufficientStorage:                      {Template: "Not enough disk space to store the image"},

	ReasonAttachmentNotFound:                        {Template: "Attachment not found"},
	ReasonAttachmentFileNotFound:                    {Template: "Attachment file not found"},
	ReasonAdminAuditEventNotFound:                   {Template: "Audit event not found"},
	ReasonContactCadencePolicyNotFound:              {Template: "Cadence policy not found"},
	ReasonContactCadencePolicyAlreadyExists:         {Template: "Cadence policy already exists"},
	ReasonCalendarSubscriptionNotFound:              {Template: "Calendar subscription not found"},
	ReasonCircleNotFound:                            {Template: "Circle not found"},
	ReasonCircleAlreadyExists:                       {Template: "A circle with this name already exists"},
	ReasonShareGrantNotFound:                        {Template: "Share grant not found"},
	ReasonShareGrantStateConflict:                   {Template: "This share can no longer be changed that way"},
	ReasonShareGrantNotEnded:                        {Template: "Only a share that has ended (declined, expired or revoked) can be removed; revoke it first"},
	ReasonShareGrantWideningRefused:                 {Template: "A share can only be narrowed; create a new share to grant more"},
	ReasonShareGrantAlreadyExists:                   {Template: "That is already shared with this person"},
	ReasonShareGrantPendingLimit:                    {Template: "Too many shares are waiting for a response"},
	ReasonCircleMembershipNotFound:                  {Template: "Circle membership not found"},
	ReasonCircleMembershipAlreadyExists:             {Template: "Circle membership already exists"},
	ReasonContactNotFound:                           {Template: "Contact not found"},
	ReasonContactSavedViewNotFound:                  {Template: "Saved view not found"},
	ReasonContactSavedViewAlreadyExists:             {Template: "Saved view already exists"},
	ReasonContactShareNotFound:                      {Template: "Contact share not found"},
	ReasonContactSubscriptionNotFound:               {Template: "Contact subscription not found"},
	ReasonContactConversationAgendaItemNotFound:     {Template: "Conversation agenda item not found"},
	ReasonContactDataDecayPolicyNotFound:            {Template: "Data decay policy not found"},
	ReasonContactDataDecayPolicyAlreadyExists:       {Template: "Data decay policy already exists"},
	ReasonAuthDeviceGrantNotFound:                   {Template: "Device grant not found"},
	ReasonNotificationDeviceRegistrationNotFound:    {Template: "Device registration not found"},
	ReasonOccasionEventAttendeeNotFound:             {Template: "Event attendee not found"},
	ReasonOccasionEventAttendeeAlreadyExists:        {Template: "Event attendee already exists"},
	ReasonContactExternalActivityNotFound:           {Template: "External activity not found"},
	ReasonContactExternalActivityAlreadyExists:      {Template: "External activity already exists"},
	ReasonIntegrationExternalIdentityNotFound:       {Template: "External identity not found"},
	ReasonIntegrationExternalIdentityAlreadyExists:  {Template: "External identity already exists"},
	ReasonFeedNotFound:                              {Template: "Feed not found"},
	ReasonContactFieldDefinitionNotFound:            {Template: "Field definition not found"},
	ReasonContactFieldDefinitionAlreadyExists:       {Template: "Field definition already exists"},
	ReasonGeopulseResourceNotFound:                  {Template: "GeoPulse resource not found"},
	ReasonContactGiftNotFound:                       {Template: "Gift not found"},
	ReasonHouseholdNotFound:                         {Template: "Household not found"},
	ReasonHouseholdMembershipNotFound:               {Template: "Household membership not found"},
	ReasonHouseholdMembershipAlreadyExists:          {Template: "Household membership already exists"},
	ReasonHouseholdSuggestionDismissalAlreadyExists: {Template: "Household suggestion dismissal already exists"},
	ReasonPhotoImageNotFound:                        {Template: "Image not found"},
	ReasonImmichLinkNotFound:                        {Template: "Immich link not found"},
	ReasonImmichLinkAlreadyExists:                   {Template: "Immich link already exists"},
	ReasonImmichPersonNotFound:                      {Template: "Immich person not found"},
	ReasonContactLifeEventNotFound:                  {Template: "Life event not found"},
	ReasonContactLinkFieldTypeNotFound:              {Template: "Link field type not found"},
	ReasonContactLinkFieldTypeAlreadyExists:         {Template: "Link field type already exists"},
	ReasonCommonMemberNotFound:                      {Template: "Member not found"},
	ReasonNextcloudFileOrFolderNotFound:             {Template: "Nextcloud file or folder not found"},
	ReasonNextcloudLinkNotFound:                     {Template: "Nextcloud link not found"},
	ReasonNextcloudLinkAlreadyExists:                {Template: "Nextcloud link already exists"},
	ReasonContactNoteNotFound:                       {Template: "Note not found"},
	ReasonOccasionEventNotFound:                     {Template: "Occasion event not found"},
	ReasonOccasionObligationNotFound:                {Template: "Occasion obligation not found"},
	ReasonPaperlessDocumentNotFound:                 {Template: "Paperless document not found"},
	ReasonPaperlessLinkNotFound:                     {Template: "Paperless link not found"},
	ReasonPaperlessLinkAlreadyExists:                {Template: "Paperless link already exists"},
	ReasonAuthPasskeyNotFound:                       {Template: "Passkey not found"},
	ReasonAuthPasskeyAlreadyExists:                  {Template: "Passkey already exists"},
	ReasonPhotoNotFound:                             {Template: "Photo not found"},
	ReasonAccountPreferenceNotFound:                 {Template: "Preference not found"},
	ReasonNotificationPushSubscriptionNotFound:      {Template: "Push subscription not found"},
	ReasonContactReachOutSuggestionNotFound:         {Template: "Reach-out suggestion not found"},
	ReasonAccountRecipientUserNotFound:              {Template: "Recipient user not found"},
	ReasonRelationshipEdgeNotFound:                  {Template: "Relationship edge not found"},
	ReasonRelationshipEdgeAlreadyExists:             {Template: "Relationship edge already exists"},
	ReasonContactReminderNotFound:                   {Template: "Reminder not found"},
	ReasonContactReminderCompletionNotFound:         {Template: "Reminder completion not found"},
	ReasonSeafileLibraryOrFileNotFound:              {Template: "Seafile library or file not found"},
	ReasonSeafileLinkNotFound:                       {Template: "Seafile link not found"},
	ReasonSeafileLinkAlreadyExists:                  {Template: "Seafile link already exists"},
	ReasonAuthSessionNotFound:                       {Template: "session not found"},
	ReasonCommonSyncConflictNotFound:                {Template: "Sync conflict not found"},
	ReasonContactTagNotFound:                        {Template: "Tag not found"},
	ReasonContactTaggingNotFound:                    {Template: "Tagging not found"},
	ReasonContactTaggingAlreadyExists:               {Template: "Tagging already exists"},
	ReasonPhotoThumbnailNotFound:                    {Template: "Thumbnail not found"},
	ReasonAccountUserNotFound:                       {Template: "User not found"},
	ReasonAccountUserAlreadyExists:                  {Template: "User already exists"},
	ReasonIntegrationWebhookNotFound:                {Template: "Webhook not found"},
	ReasonContactSomeNotFound:                       {Template: "One or more contacts not found"},

	// Sign-in errors (issue #2101).
	ReasonAuthAccountLocked:                    {Template: "Too many failed attempts. Try again in {retry_after} s", Params: []string{"retry_after"}},
	ReasonAuthPasswordBreached:                 {Template: "This password has appeared in a known data breach; please choose a different one."},
	ReasonAuthPasswordTooLong:                  {Template: "password must not exceed 72 characters"},
	ReasonAuthPasswordChangeDisabledDemo:       {Template: "Password changes are disabled in demo mode"},
	ReasonAuthResetTokenInvalid:                {Template: "Password reset token is invalid or expired"},
	ReasonAuthTwoFactorAlreadyEnabled:          {Template: "Two-factor authentication is already enabled"},
	ReasonAuthTwoFactorUnavailableOIDC:         {Template: "Two-factor authentication is not available for accounts that sign in through an identity provider"},
	ReasonAuthTwoFactorSetupRequired:           {Template: "Run 2FA setup first to generate a secret"},
	ReasonAuthTwoFactorCodeInvalid:             {Template: "Invalid code. Please try again."},
	ReasonAuthTwoFactorNotEnabled:              {Template: "Two-factor authentication is not enabled"},
	ReasonAuthTwoFactorLoginNotPending:         {Template: "No pending two-factor login found. Please sign in again."},
	ReasonAuthTwoFactorSessionInvalid:          {Template: "Invalid or expired two-factor session. Please sign in again."},
	ReasonAuthTwoFactorNoLongerEnabled:         {Template: "Two-factor authentication is no longer enabled. Please sign in again."},
	ReasonAuthPasskeyNameTooLong:               {Template: "Name must be 100 characters or fewer"},
	ReasonAuthPasskeyNameLengthInvalid:         {Template: "Name must be between 1 and 100 characters"},
	ReasonAuthPasskeyRegistrationNotStarted:    {Template: "No passkey registration in progress. Start again."},
	ReasonAuthPasskeyRegistrationFailed:        {Template: "Passkey registration could not be verified"},
	ReasonAuthPasskeyNoneRegistered:            {Template: "No passkey is registered for this account"},
	ReasonAuthPasskeyNoneRegisteredSignInAgain: {Template: "No passkey is registered for this account. Please sign in again."},
	ReasonAuthPasskeyLoginNotStarted:           {Template: "No passkey login in progress. Start again."},
	ReasonAuthPasskeyVerificationFailed:        {Template: "Passkey could not be verified"},
	ReasonAuthPasskeyNoOtherRegistered:         {Template: "No other passkey is registered to verify with"},
	ReasonValidationInvalidJSON:                {Template: "Invalid JSON"},
	ReasonValidationInvalidRequestBody:         {Template: "Invalid request body"},

	// Import assistants (issue #2103).
	ReasonImportSessionNotFound:        {Template: "Import session expired or not found"},
	ReasonImportSessionExpired:         {Template: "Import session expired"},
	ReasonImportEndpointCSVVCFOnly:     {Template: "This endpoint is only for CSV or VCF imports"},
	ReasonImportEndpointVCFRecordsOnly: {Template: "This endpoint is only for VCF or records imports"},
	ReasonImportPreviewRequired:        {Template: "Please generate a preview first"},
	ReasonImportFileMissing:            {Template: "No file uploaded"},
	ReasonImportJSContactFileTooLarge:  {Template: "File too large. Maximum size is {max_mb} MB", Params: []string{"max_mb"}},
	ReasonImportFileNotJSContact:       {Template: "File must be a JSON (JSContact) file"},
	ReasonCSVFileTooLarge:              {Template: "File too large. Maximum size is {max_mb} MB", Params: []string{"max_mb"}},
	ReasonCSVFileNotCSV:                {Template: "File must be a CSV file"},
	ReasonVCardFileTooLarge:            {Template: "File too large. Maximum size is {max_mb} MB", Params: []string{"max_mb"}},
	ReasonVCardFileNotVCF:              {Template: "File must be a VCF file"},
	ReasonMonicaSessionNotFound:        {Template: "Import session expired or not found"},
	ReasonMonicaSessionExpired:         {Template: "Import session expired"},
	ReasonMonicaTokenRejected:          {Template: "Monica rejected the API token"},
	ReasonMonicaUrlInvalid:             {Template: "The Monica URL is invalid"},
	ReasonMonicaUrlPrivate:             {Template: "The Monica URL resolves to a private address, which this server blocks"},
	ReasonMonicaNotMonicaAPI:           {Template: "The server did not respond like a Monica API — check the URL"},
	ReasonMonicaUnreachable:            {Template: "monica service error: The Monica instance could not be reached"},
	ReasonMonicaTooManyContacts:        {Template: "This Monica account has {total} contacts; the import supports at most {max}", Params: []string{"total", "max"}},
	ReasonMonicaTooManyRecords:         {Template: "This Monica account has {total} records; the import supports at most {max}", Params: []string{"total", "max"}},
	ReasonMonicaFetchInProgress:        {Template: "A fetch is already running for this session"},
	ReasonMonicaNotFetched:             {Template: "The Monica data is not fetched yet"},
	ReasonBundleSessionNotFound:        {Template: "Import session expired or not found"},
	ReasonBundleSessionExpired:         {Template: "Import session expired"},
	ReasonBundleUploadMissing:          {Template: "No file uploaded"},
	ReasonBundleSize:                   {Template: "The bundle is empty or larger than the 64 MiB limit"},
	ReasonBundleUploadUnreadable:       {Template: "The upload could not be read"},
	ReasonBundleNotBundle:              {Template: "That file is not a Mycorrhizal account bundle"},
	ReasonBundleVersionUnsupported:     {Template: "This account bundle was made by an unsupported version"},
	ReasonBundleTooManyContacts:        {Template: "This bundle has more contacts than the import supports"},
	ReasonBundleTooManyRecords:         {Template: "This bundle has more records than the import supports"},
	ReasonBundleImportInProgress:       {Template: "This import is already being prepared"},
	ReasonBundleNotPrepared:            {Template: "The account bundle is not prepared yet"},

	// Per-user concurrent-session cap (issue #2916) and the custom-field
	// "map" decision naming no usable definition (issue #2909).
	ReasonImportSessionLimit: {Template: "Too many imports are in progress. Finish or cancel one first."},
	ReasonImportFieldMappingUnknownField: {
		Template: "Choose an existing field for “{property}”, or pick another action.",
		Params:   []string{"property"},
	},
	// Account, admin, API-token and contact-share errors (issue #2102).
	ReasonAuthRequired:                          {Template: "Authentication required"},
	ReasonAuthRegistrationDisabled:              {Template: "Registration is disabled."},
	ReasonAuthUserIDInvalid:                     {Template: "Invalid user ID"},
	ReasonAuthUserNotFound:                      {Template: "User not found"},
	ReasonAuthAuthorizationTokenRequired:        {Template: "Authorization token required"},
	ReasonAuthAuthorizationHeaderNotBearer:      {Template: "Authorization header must start with Bearer"},
	ReasonAuthBearerTokenInvalid:                {Template: "Invalid token"},
	ReasonAuthBearerTokenExpired:                {Template: "Token expired"},
	ReasonAuthBearerTokenMalformed:              {Template: "Malformed token"},
	ReasonAuthBearerTokenSignatureInvalid:       {Template: "Invalid token signature"},
	ReasonAuthSessionExpired:                    {Template: "Session expired, please sign in again"},
	ReasonAuthTokenScopedCardDAV:                {Template: "This token is scoped to CardDAV and cannot be used for the API"},
	ReasonAuthTokenScopedCalDAV:                 {Template: "This token is scoped to CalDAV and cannot be used for the API"},
	ReasonAdminAPITokenForbidden:                {Template: "API tokens cannot access admin endpoints"},
	ReasonAdminAccessRequired:                   {Template: "Admin access required"},
	ReasonAdminUserIDInvalid:                    {Template: "Invalid user ID"},
	ReasonAdminRoleChangeOtherAdminForbidden:    {Template: "Cannot change another admin's role; an admin can only remove their own admin status"},
	ReasonAdminLastAdminRemovalForbidden:        {Template: "Cannot remove the last admin"},
	ReasonAdminDeleteSelfForbidden:              {Template: "Cannot delete your own account"},
	ReasonAdminDeleteOtherAdminForbidden:        {Template: "Cannot delete another admin; the account must remove its own admin status first"},
	ReasonAccountLanguageInvalid:                {Template: "Invalid language value"},
	ReasonAccountLanguageUnsupported:            {Template: "Unsupported language. Supported: {supported}", Params: []string{"supported"}},
	ReasonAccountDateFormatInvalid:              {Template: "Invalid date format value"},
	ReasonAccountDateFormatUnsupported:          {Template: "Unsupported date format. Supported: eu, us, iso, ca, eu-hyphen, us-mmm, us-mmmm, eu-mmm, eu-mmmm"},
	ReasonAccountTimeFormatInvalid:              {Template: "Invalid time format value"},
	ReasonAccountTimeFormatUnsupported:          {Template: "Unsupported time format. Supported: auto, 12h, 24h"},
	ReasonAccountDAVPasswordRequiresNoTwoFactor: {Template: "Account-password authentication cannot be enabled while two-factor authentication is enrolled; use an app password instead"},
	ReasonAccountCurrentPasswordIncorrect:       {Template: "Current password is incorrect"},
	ReasonAccountNewPasswordSameAsCurrent:       {Template: "New password must differ from current password"},
	ReasonAccountDeletionDisabledDemo:           {Template: "Account deletion is disabled in demo mode"},
	ReasonAccountSoleAdminPromotionRequired:     {Template: "You are the only admin; choose another user to promote to admin before deleting your account"},
	ReasonAccountAPITokenScopesRequired:         {Template: "scopes must contain at least one scope"},
	ReasonAccountAPITokenScopeUnknown:           {Template: "Unknown scope: {scope}", Params: []string{"scope"}},
	ReasonAccountAPITokenExpiryConflict:         {Template: "expires_in_days cannot be combined with never_expires"},
	ReasonAccountAPITokenNeverExpiresNotAllowed: {Template: "never_expires is only allowed for CardDAV/CalDAV app passwords"},
	ReasonAccountAPITokenAlreadyRevoked:         {Template: "API token is already revoked; nothing to rotate"},
	ReasonValidationIDNotPositiveInteger:        {Template: "must be a positive integer"},
	ReasonContactShareWithSelf:                  {Template: "Cannot share a contact with yourself"},
	ReasonContactShareSectionUnknown:            {Template: "unknown export field section \"{section}\"", Params: []string{"section"}},
	ReasonContactShareAlreadyResponded:          {Template: "Share already responded to"},
	ReasonContactShareSessionMismatch:           {Template: "Session does not belong to this share"},

	// Integration errors (issue #2104).
	ReasonImmichApiKeyInvalid:                 {Template: "Immich API key is invalid, expired, or not configured"},
	ReasonImmichBaseUrlInvalid:                {Template: "Immich base URL is invalid"},
	ReasonImmichRedirect:                      {Template: "Immich answered with a redirect — check the base URL (http vs https, path)."},
	ReasonImmichUpstreamError:                 {Template: "Immich returned an error ({status}). The instance is reachable — this request itself failed.", Params: []string{"status"}},
	ReasonImmichResponseUnparseable:           {Template: "Immich returned a response that could not be parsed. The API may have changed — check Immich version compatibility."},
	ReasonImmichUnreachable:                   {Template: "Could not reach Immich. Is the instance up?"},
	ReasonImmichApiKeyRequired:                {Template: "an API key is required when first connecting Immich"},
	ReasonSeafileApiTokenInvalid:              {Template: "Seafile API token is invalid, expired, or not configured"},
	ReasonSeafileBaseUrlInvalid:               {Template: "Seafile base URL is invalid"},
	ReasonSeafileRedirect:                     {Template: "Seafile answered with a redirect — check the base URL (http vs https, path)."},
	ReasonSeafileUpstreamError:                {Template: "Seafile returned an error ({status}). The instance is reachable — this request itself failed.", Params: []string{"status"}},
	ReasonSeafileResponseUnparseable:          {Template: "Seafile returned a response that could not be parsed. The API may have changed — check Seafile version compatibility."},
	ReasonSeafileUnreachable:                  {Template: "Could not reach Seafile. Is the server up?"},
	ReasonSeafileApiTokenRequired:             {Template: "an API token is required when first connecting Seafile"},
	ReasonPaperlessApiTokenInvalid:            {Template: "Paperless API token is invalid, expired, or not configured"},
	ReasonPaperlessBaseUrlInvalid:             {Template: "Paperless base URL is invalid"},
	ReasonPaperlessRedirect:                   {Template: "Paperless answered with a redirect — check the base URL (http vs https, path)."},
	ReasonPaperlessUpstreamError:              {Template: "Paperless returned an error ({status}). The instance is reachable — this request itself failed.", Params: []string{"status"}},
	ReasonPaperlessResponseUnparseable:        {Template: "Paperless returned a response that could not be parsed. The API may have changed — check Paperless version compatibility."},
	ReasonPaperlessUnreachable:                {Template: "Could not reach Paperless. Is the instance up?"},
	ReasonPaperlessApiTokenRequired:           {Template: "an API token is required when first connecting Paperless"},
	ReasonGeopulseApiTokenInvalid:             {Template: "GeoPulse API token is invalid, expired, or not configured"},
	ReasonGeopulseBaseUrlInvalid:              {Template: "GeoPulse base URL is invalid"},
	ReasonGeopulseRedirect:                    {Template: "GeoPulse answered with a redirect — check the base URL (http vs https, path)."},
	ReasonGeopulseUpstreamError:               {Template: "GeoPulse returned an error ({status}). The instance is reachable — this request itself failed.", Params: []string{"status"}},
	ReasonGeopulseResponseUnparseable:         {Template: "GeoPulse returned a response that could not be parsed. The API may have changed — check GeoPulse version compatibility."},
	ReasonGeopulseUnreachable:                 {Template: "Could not reach GeoPulse. Is the instance up?"},
	ReasonGeopulseApiTokenRequired:            {Template: "an API token is required when first connecting GeoPulse"},
	ReasonWebdavAppPasswordInvalid:            {Template: "Nextcloud app password is invalid, expired, or not configured"},
	ReasonWebdavBaseUrlInvalid:                {Template: "Nextcloud base URL is invalid"},
	ReasonWebdavRedirect:                      {Template: "Nextcloud answered with a redirect — check the base URL (http vs https, path)."},
	ReasonWebdavUpstreamError:                 {Template: "Nextcloud returned an error ({status}). The instance is reachable — this request itself failed.", Params: []string{"status"}},
	ReasonWebdavResponseUnparseable:           {Template: "Nextcloud returned a response that could not be parsed. The WebDAV surface may have changed — check the instance version."},
	ReasonWebdavUnreachable:                   {Template: "Could not reach Nextcloud. Is the instance up?"},
	ReasonWebdavAppPasswordRequired:           {Template: "an app password is required when first connecting Nextcloud"},
	ReasonImmichPersonIdRequired:              {Template: "person_id is required"},
	ReasonPaperlessDocumentIdRequired:         {Template: "document_id is required"},
	ReasonWebdavPathRequired:                  {Template: "path is required"},
	ReasonSeafileRepoAndPathRequired:          {Template: "repo_id and path are required"},
	ReasonGeopulseDateRequired:                {Template: "date is required (YYYY-MM-DD)"},
	ReasonGeopulseDateInvalid:                 {Template: "date must be YYYY-MM-DD and timezone a valid IANA name"},
	ReasonGeopulseTokenUndecryptable:          {Template: "The stored GeoPulse API token can no longer be decrypted — re-enter it in Settings"},
	ReasonImmichSvgUnsupported:                {Template: "SVG images are not supported by the image proxy"},
	ReasonIntegrationRequestInvalid:           {Template: "Request validation failed"},
	ReasonIntegrationIdInvalid:                {Template: "must be a positive integer"},
	ReasonIntegrationPasswordReentryRequired:  {Template: "re-enter the password when changing the server"},
	ReasonIntegrationWebhookLimit:             {Template: "maximum of 20 webhooks per user reached"},
	ReasonCalendarSubscriptionLimit:           {Template: "maximum of 10 calendar subscriptions per user reached"},
	ReasonCalendarUrlSchemeInvalid:            {Template: "must be an http, https, or webcal URL"},
	ReasonCalendarUrlInvalid:                  {Template: "calendar URL is invalid"},
	ReasonCalendarAuthFailed:                  {Template: "authentication failed - check username and password"},
	ReasonCalendarNotFoundAtUrl:               {Template: "calendar not found at the given URL"},
	ReasonCalendarPrivateAddress:              {Template: "calendar URL resolves to a blocked private address"},
	ReasonCalendarResponseTooLarge:            {Template: "calendar response is too large"},
	ReasonCalendarDataUnparseable:             {Template: "calendar returned data that could not be parsed"},
	ReasonCalendarUnreachable:                 {Template: "calendar could not be reached — check the subscription URL"},
	ReasonContactSubscriptionLimit:            {Template: "maximum of 10 contact subscriptions per user reached"},
	ReasonContactSubscriptionUrlSchemeInvalid: {Template: "must be an http or https URL"},
	ReasonContactSubscriptionUrlInvalid:       {Template: "contact subscription URL is invalid"},
	ReasonContactSubscriptionAuthFailed:       {Template: "authentication failed - check username and password"},
	ReasonContactSubscriptionNotFoundAtUrl:    {Template: "address book not found at the given URL"},
	ReasonContactSubscriptionPrivateAddress:   {Template: "URL resolves to a blocked private address"},
	ReasonContactSubscriptionResponseTooLarge: {Template: "server response is too large"},
	ReasonContactSubscriptionDataUnparseable:  {Template: "server returned data that could not be parsed"},
	ReasonContactSubscriptionUnreachable:      {Template: "server could not be reached — check the subscription URL"},
	ReasonNotificationUrlInvalid:              {Template: "notification URL must be a valid http or https URL"},
	ReasonNotificationPushSubscriptionLimit:   {Template: "maximum of {max} push subscriptions per user reached", Params: []string{"max"}},
	ReasonNotificationDeviceRegistrationLimit: {Template: "maximum of {max} device registrations per user reached", Params: []string{"max"}},
	ReasonFeedLimitReached:                    {Template: "feed limit reached (maximum {max} active feeds)", Params: []string{"max"}},
	ReasonFeedEntityIdNotAllowed:              {Template: "must be empty for an aggregate feed"},

	ReasonAccountAttachmentQuotaReached:         {Template: "per-user attachment storage quota reached ({used} of {max_mb} used); delete attachments or raise PER_USER_ATTACHMENT_QUOTA_MB", Params: []string{"used", "max_mb"}},
	ReasonAccountResourceQuotaReached:           {Template: "per-user {resource} quota reached ({n} of {limit}); delete some {resource} or raise {env_var}", Params: []string{"resource", "n", "limit", "env_var"}},
	ReasonAdminErrorWindowInvalid:               {Template: "must be an integer between 1 and 168", Params: nil},
	ReasonAttachmentFileMissing:                 {Template: "No file uploaded", Params: nil},
	ReasonAttachmentFileTooLarge:                {Template: "File too large. Maximum size is {max_mb}MB", Params: []string{"max_mb"}},
	ReasonAttachmentInvalidID:                   {Template: "Invalid attachment ID", Params: nil},
	ReasonAttachmentMetadataStripFailed:         {Template: "The photo's location and camera data could not be removed. Re-save or re-export the image and upload it again", Params: nil},
	ReasonAttachmentUnsupportedType:             {Template: "SVG and HTML files are not supported", Params: nil},
	ReasonAuditEventPastRetention:               {Template: "This audit event is past its retention window and can no longer be undone", Params: nil},
	ReasonAuditUndoEntityUnsupported:            {Template: "undo is not supported for {entity_type}", Params: []string{"entity_type"}},
	ReasonAuditUndoUpdateOnly:                   {Template: "undo supports update events only", Params: nil},
	ReasonAuthDeviceAuthPending:                 {Template: "Waiting for the sign-in to be approved", Params: nil},
	ReasonAuthDeviceAuthSlowDown:                {Template: "Polling too fast; wait {interval} s between requests", Params: []string{"interval"}},
	ReasonAuthDeviceAuthDenied:                  {Template: "The sign-in request was denied", Params: nil},
	ReasonAuthDeviceAuthExpired:                 {Template: "The sign-in request expired; start again", Params: nil},
	ReasonAuthDeviceAuthInvalidGrant:            {Template: "This sign-in request is not valid or was already used", Params: nil},
	ReasonAuthDeviceAuthUserCodeInvalid:         {Template: "That code is not valid or has expired", Params: nil},
	ReasonAuthDeviceAuthInvalidRequest:          {Template: "The sign-in request has a missing, repeated or malformed parameter: {field}", Params: []string{"field"}},
	ReasonAuthDeviceAuthInvalidClient:           {Template: "This app cannot authenticate as a client; send only its client_id", Params: nil},
	ReasonAuthDeviceAuthInvalidScope:            {Template: "The requested access is not recognised: {scope}", Params: []string{"scope"}},
	ReasonAuthDeviceAuthUnsupportedGrantType:    {Template: "This sign-in method is not supported", Params: nil},
	ReasonAuthInteractiveSessionRequired:        {Template: "This endpoint requires an interactive session; API tokens cannot manage credentials", Params: nil},
	ReasonAuthLoginRequestInvalid:               {Template: "{reason}", Params: []string{"reason"}},
	ReasonAuthPasskeyRemovalVerifyOther:         {Template: "That is the passkey being removed. Verify with a different passkey.", Params: nil},
	ReasonAuthTokenScopeRequired:                {Template: "This token does not have the {scope} scope required for this request", Params: []string{"scope"}},
	ReasonAuthWebAuthnConfigInvalid:             {Template: "{reason}", Params: []string{"reason"}},
	ReasonBundleExportTooLarge:                  {Template: "The account bundle is {used} MiB, which is over the {max} MiB limit the import accepts. Remove contacts or profile photos you no longer need and try again, or use the CSV/vCard export instead.", Params: []string{"used", "max"}},
	ReasonCalendarSyncFailed:                    {Template: "{reason}", Params: []string{"reason"}},
	ReasonCommonIdempotencyKeyTooLong:           {Template: "must be at most {max} characters", Params: []string{"max"}},
	ReasonCommonPreconditionFailed:              {Template: "Precondition failed — the resource was modified since you last read it; re-fetch and retry", Params: nil},
	ReasonCommonRequestBodyTooLarge:             {Template: "request body too large", Params: nil},
	ReasonCommonRequestBodyUnreadable:           {Template: "Failed to read request body", Params: nil},
	ReasonContactAddressAlreadyExists:           {Template: "The contact already has this address", Params: nil},
	ReasonContactAddressKeyRequired:             {Template: "address_key is required", Params: nil},
	ReasonContactAddressSensitive:               {Template: "This address is marked {sensitivity}; send include_sensitive=true to geocode it", Params: []string{"sensitivity"}},
	ReasonContactAddressSourceKindInvalid:       {Template: "source_kind must be one of relationship, household", Params: nil},
	ReasonContactAddressSuggestionStale:         {Template: "The source contact no longer has that address — re-run the address suggestion scan", Params: nil},
	ReasonContactBulkCircleRequired:             {Template: "circle_id is required for this action", Params: nil},
	ReasonContactBulkTagRequired:                {Template: "tag_id is required for this action", Params: nil},
	ReasonContactDerivedRebuildInProgress:       {Template: "A derived-column rebuild is already in progress", Params: nil},
	ReasonContactFieldDefinitionUnknown:         {Template: "unknown or not-owned field definition", Params: nil},
	ReasonContactFieldOrderIncomplete:           {Template: "must include every one of the user's field definitions exactly once, with no duplicates", Params: nil},
	ReasonContactFieldValueInvalid:              {Template: "{reason}", Params: []string{"reason"}},
	ReasonContactGiftCurrencyRequired:           {Template: "A gift value requires an explicit ISO 4217 currency, and a currency is only meaningful alongside a value", Params: nil},
	ReasonContactHasContactInfoInvalid:          {Template: "must be one of: true, false", Params: nil},
	ReasonContactInvalidID:                      {Template: "Invalid contact ID", Params: nil},
	ReasonContactLifeEventEndBeforeStart:        {Template: "end date precedes the start date", Params: nil},
	ReasonContactLinkFieldOrderIncomplete:       {Template: "must include every one of the user's link field types exactly once, with no duplicates", Params: nil},
	ReasonContactMergeSameID:                    {Template: "must differ from keep_id", Params: nil},
	ReasonContactMergeUnresolvedConflicts:       {Template: "Unresolved merge conflicts", Params: nil},
	ReasonContactPreferenceLevelInvalid:         {Template: "a proficiency level is only valid for hobby/skill categories", Params: nil},
	ReasonContactSearchTooLong:                  {Template: "search must be at most {max} characters", Params: []string{"max"}},
	ReasonContactSharePayloadInvalid:            {Template: "{reason}", Params: []string{"reason"}},
	ReasonContactSortSinceConflict:              {Template: "sort=name and sort=created_at cannot be combined with since=", Params: nil},
	ReasonContactSubscriptionSyncFailed:         {Template: "{reason}", Params: []string{"reason"}},
	ReasonContactSyncConflictAlreadyResolved:    {Template: "sync conflict already resolved", Params: nil},
	ReasonContactSyncConflictRestoreFailed:      {Template: "{reason}", Params: []string{"reason"}},
	ReasonContactUIDImmutable:                   {Template: "Contact UID cannot be changed", Params: nil},
	ReasonExportAuditLimit:                      {Template: "Audit log exceeds the export limit of {max} rows; use the paginated /audit endpoint instead", Params: []string{"max"}},
	ReasonExportContactsLimit:                   {Template: "Export of {total} contacts exceeds the single-request limit of {max}; use the paginated /contacts API instead", Params: []string{"total", "max"}},
	ReasonExportFormatInvalid:                   {Template: "format must be one of vcard4, vcard3, jscontact", Params: nil},
	ReasonExportSelectionInvalid:                {Template: "{reason}", Params: []string{"reason"}},
	ReasonGeocoderCredentialsRejected:           {Template: "the provider rejected this server's credentials (check GEOCODER_API_KEY)", Params: nil},
	ReasonGeocoderDisabled:                      {Template: "geocoding is not enabled on this server", Params: nil},
	ReasonGeocoderNoResult:                      {Template: "the geocoder found no match for that address", Params: nil},
	ReasonGeocoderPrivateAddress:                {Template: "the provider resolved to a private address and was blocked", Params: nil},
	ReasonGeocoderRateLimited:                   {Template: "the provider is rate limiting requests; try again shortly", Params: nil},
	ReasonGeocoderResponseUnusable:              {Template: "the provider returned an unusable response", Params: nil},
	ReasonGeocoderUnreachable:                   {Template: "the provider could not be reached", Params: nil},
	ReasonGraphDepthInvalid:                     {Template: "depth must be an integer from 1 to {max}", Params: []string{"max"}},
	ReasonGraphDepthNotPositive:                 {Template: "depth must be a positive integer", Params: nil},
	ReasonGraphDepthTooLarge:                    {Template: "depth must be at most {max}", Params: []string{"max"}},
	ReasonGraphFromRequired:                     {Template: "from (a Contact.VCardUID) is required", Params: nil},
	ReasonGraphFullInvalid:                      {Template: "full must be true or false", Params: nil},
	ReasonHouseholdAddressStale:                 {Template: "The household no longer has that address — re-run the address suggestion scan", Params: nil},
	ReasonHouseholdAddressMissing:               {Template: "The household has no address to apply", Params: nil},
	ReasonHouseholdAddressSensitiveSource:       {Template: "Applying this household address would replace or copy a private or secret address", Params: nil},
	ReasonHouseholdMembersAddressMismatch:       {Template: "these contacts do not share an address", Params: nil},
	ReasonHouseholdMembersAlreadyTogether:       {Template: "These contacts are already in a household together", Params: nil},
	ReasonHouseholdMembersDistinctRequired:      {Template: "at least two distinct contacts are required to form a household", Params: nil},
	ReasonHouseholdMembersDistinctRequiredShort: {Template: "at least two distinct contacts are required", Params: nil},
	ReasonHouseholdMembersRequired:              {Template: "at least two contacts are required to form a household", Params: nil},
	ReasonHouseholdSuggestionDismissed:          {Template: "This suggestion was dismissed — re-run the scan to re-offer it, or create the household manually", Params: nil},
	ReasonHouseholdSuggestionMemberStale:        {Template: "The contact is no longer a member of this household", Params: nil},
	ReasonHouseholdSuggestionStale:              {Template: "The suggested members no longer share an address — re-run the suggestion scan", Params: nil},
	ReasonHouseholdTypeInvalid:                  {Template: "type must be one of family_unit, roommates, other", Params: nil},
	ReasonImportCSVNotText:                      {Template: "This file is not a plain-text CSV file. Export it again as CSV (UTF-8) and try again.", Params: nil},
	ReasonImportDiskSpaceLow:                    {Template: "not enough disk space to import {total} contacts: {reason}", Params: []string{"total", "reason"}},
	ReasonImportFieldMappingTargetInvalid:       {Template: "An imported value can only go into a custom field that applies to contacts", Params: nil},
	ReasonImportFieldMappingsInvalid:            {Template: "{reason}", Params: []string{"reason"}},
	ReasonImportRowDateInvalid:                  {Template: "Row {row} has a date that is not valid. Use YYYY-MM-DD, or --MM-DD without a year", Params: []string{"row"}},
	ReasonImportFileUnreadable:                  {Template: "{reason}", Params: []string{"reason"}},
	ReasonIntegrationRequestBodyInvalid:         {Template: "{reason}", Params: []string{"reason"}},
	ReasonIntegrationSaveFailed:                 {Template: "{reason}", Params: []string{"reason"}},
	ReasonOccasionAnchorDateIncomplete:          {Template: "An occasion anchor date requires both a month and a day", Params: nil},
	ReasonOccasionAnchorDateInvalid:             {Template: "That month and day do not exist together, for example February 30", Params: nil},
	ReasonOccasionAnchorDateRequired:            {Template: "An occasion needs a month and a day so it can remind you", Params: nil},
	ReasonOccasionDaysInvalid:                   {Template: "days must be 30 or 90", Params: nil},
	ReasonOccasionEventCirclesRequired:          {Template: "circle_ids is required", Params: nil},
	ReasonOccasionEventEndBeforeStart:           {Template: "Event end time cannot be before its start time", Params: nil},
	ReasonOccasionEventTimeInvalid:              {Template: "from and to must be RFC 3339 timestamps", Params: nil},
	ReasonOccasionKindInvalid:                   {Template: "kind must not contain control characters", Params: nil},
	ReasonPhotoFetchFailed:                      {Template: "Failed to fetch image from URL", Params: nil},
	ReasonPhotoFileTooLarge:                     {Template: "File too large. Maximum size is {max_mb}MB", Params: []string{"max_mb"}},
	ReasonPhotoInvalidPath:                      {Template: "Invalid photo path", Params: nil},
	ReasonPhotoProcessFailed:                    {Template: "Failed to process photo — check the file is a valid JPEG, PNG, or HEIC image", Params: nil},
	ReasonPhotoSvgUnsupported:                   {Template: "SVG images are not supported by the image proxy", Params: nil},
	ReasonPhotoUploadsDisabledDemo:              {Template: "Photo uploads are disabled in demo mode", Params: nil},
	ReasonRelationshipSuggestionStale:           {Template: "The suggested relationship no longer exists — re-run the address suggestion scan", Params: nil},
	ReasonSearchLimitInvalid:                    {Template: "limit must be a positive integer", Params: nil},
	ReasonSearchQueryRequired:                   {Template: "q (a search term) is required", Params: nil},
	ReasonSearchQueryTooLong:                    {Template: "q must be at most {max} characters", Params: []string{"max"}},
	ReasonSearchRebuildInProgress:               {Template: "A search index rebuild is already in progress", Params: nil},
	ReasonTimelineBucketInvalid:                 {Template: "must be one of: last_7_days, last_30_days, last_90_days, this_year, all", Params: nil},
	ReasonTimelineTypeInvalid:                   {Template: "unknown timeline type \"{type}\"; expected one of: {supported}", Params: []string{"type", "supported"}},
	ReasonValidationCursorExpired:               {Template: "cursor is older than the retention window (DELETED_RETENTION_DAYS); deleted rows have been purged — full resync required", Params: nil},
	ReasonValidationCursorInvalid:               {Template: "{reason}", Params: []string{"reason"}},
	ReasonValidationDataNotFound:                {Template: "validation data not found", Params: nil},
	ReasonValidationDataTypeInvalid:             {Template: "invalid validation data type", Params: nil},
	ReasonValidationRequestBodyInvalid:          {Template: "{reason}", Params: []string{"reason"}},
	ReasonValidationRequestFailed:               {Template: "Request validation failed", Params: nil},
	ReasonValidationSinceInvalid:                {Template: "{reason}", Params: []string{"reason"}},
	ReasonValidationSortInvalid:                 {Template: "must be one of: {supported}", Params: []string{"supported"}},
	ReasonValidationTimestampInvalid:            {Template: "must be an RFC3339 timestamp", Params: nil}}

// notFoundReasons maps the string-literal resources passed to ErrNotFound to their
// reason code. A resource not listed (including one passed as a variable) gets
// no code: that is the fallback, not a bug (issue #2099).
var notFoundReasons = map[string]ReasonCode{
	"API token":                          ReasonAccountApiTokenNotFound,
	"Activity":                           ReasonActivityNotFound,
	"Address":                            ReasonContactAddressNotFound,
	"Image":                              ReasonImageNotFound,
	"Organisation, place or pet":         ReasonEntityNotFound,
	"Link to organisation, place or pet": ReasonEntityLinkNotFound,
	"Attachment":                         ReasonAttachmentNotFound,
	"Attachment file":                    ReasonAttachmentFileNotFound,
	"Audit event":                        ReasonAdminAuditEventNotFound,
	"Cadence policy":                     ReasonContactCadencePolicyNotFound,
	"Calendar subscription":              ReasonCalendarSubscriptionNotFound,
	"Circle":                             ReasonCircleNotFound,
	"Circle membership":                  ReasonCircleMembershipNotFound,
	"Contact":                            ReasonContactNotFound,
	"Saved view":                         ReasonContactSavedViewNotFound,
	"Contact share":                      ReasonContactShareNotFound,
	"Share grant":                        ReasonShareGrantNotFound,
	"Contact subscription":               ReasonContactSubscriptionNotFound,
	"Conversation agenda item":           ReasonContactConversationAgendaItemNotFound,
	"Data decay policy":                  ReasonContactDataDecayPolicyNotFound,
	"Device grant":                       ReasonAuthDeviceGrantNotFound,
	"Device registration":                ReasonNotificationDeviceRegistrationNotFound,
	"Event attendee":                     ReasonOccasionEventAttendeeNotFound,
	"External activity":                  ReasonContactExternalActivityNotFound,
	"External identity":                  ReasonIntegrationExternalIdentityNotFound,
	"Feed":                               ReasonFeedNotFound,
	"Field definition":                   ReasonContactFieldDefinitionNotFound,
	"GeoPulse resource":                  ReasonGeopulseResourceNotFound,
	"Gift":                               ReasonContactGiftNotFound,
	"Household":                          ReasonHouseholdNotFound,
	"Household membership":               ReasonHouseholdMembershipNotFound,
	"Immich link":                        ReasonImmichLinkNotFound,
	"Immich person":                      ReasonImmichPersonNotFound,
	"Life event":                         ReasonContactLifeEventNotFound,
	"Link field type":                    ReasonContactLinkFieldTypeNotFound,
	"Member":                             ReasonCommonMemberNotFound,
	"Nextcloud file or folder":           ReasonNextcloudFileOrFolderNotFound,
	"Nextcloud link":                     ReasonNextcloudLinkNotFound,
	"Note":                               ReasonContactNoteNotFound,
	"Occasion event":                     ReasonOccasionEventNotFound,
	"Occasion obligation":                ReasonOccasionObligationNotFound,
	"One or more contacts":               ReasonContactSomeNotFound,
	"Paperless document":                 ReasonPaperlessDocumentNotFound,
	"Paperless link":                     ReasonPaperlessLinkNotFound,
	"Passkey":                            ReasonAuthPasskeyNotFound,
	"Photo":                              ReasonPhotoNotFound,
	"Preference":                         ReasonAccountPreferenceNotFound,
	"Push subscription":                  ReasonNotificationPushSubscriptionNotFound,
	"Reach-out suggestion":               ReasonContactReachOutSuggestionNotFound,
	"Recipient user":                     ReasonAccountRecipientUserNotFound,
	"Relationship edge":                  ReasonRelationshipEdgeNotFound,
	"Reminder":                           ReasonContactReminderNotFound,
	"Reminder completion":                ReasonContactReminderCompletionNotFound,
	"Seafile library or file":            ReasonSeafileLibraryOrFileNotFound,
	"Seafile link":                       ReasonSeafileLinkNotFound,
	"Sync conflict":                      ReasonCommonSyncConflictNotFound,
	"Tag":                                ReasonContactTagNotFound,
	"Tagging":                            ReasonContactTaggingNotFound,
	"Thumbnail":                          ReasonPhotoThumbnailNotFound,
	"User":                               ReasonAccountUserNotFound,
	"Webhook":                            ReasonIntegrationWebhookNotFound,
	"session":                            ReasonAuthSessionNotFound,
}

// alreadyExistsReasons is notFoundReasons for ErrAlreadyExists.
var alreadyExistsReasons = map[string]ReasonCode{
	"Cadence policy":                 ReasonContactCadencePolicyAlreadyExists,
	"Circle membership":              ReasonCircleMembershipAlreadyExists,
	"Data decay policy":              ReasonContactDataDecayPolicyAlreadyExists,
	"Event attendee":                 ReasonOccasionEventAttendeeAlreadyExists,
	"External activity":              ReasonContactExternalActivityAlreadyExists,
	"External identity":              ReasonIntegrationExternalIdentityAlreadyExists,
	"Field definition":               ReasonContactFieldDefinitionAlreadyExists,
	"Household membership":           ReasonHouseholdMembershipAlreadyExists,
	"Household suggestion dismissal": ReasonHouseholdSuggestionDismissalAlreadyExists,
	"Immich link":                    ReasonImmichLinkAlreadyExists,
	"Link field type":                ReasonContactLinkFieldTypeAlreadyExists,
	"Nextcloud link":                 ReasonNextcloudLinkAlreadyExists,
	"Paperless link":                 ReasonPaperlessLinkAlreadyExists,
	"Passkey":                        ReasonAuthPasskeyAlreadyExists,
	"Relationship edge":              ReasonRelationshipEdgeAlreadyExists,
	"Saved view":                     ReasonContactSavedViewAlreadyExists,
	"Seafile link":                   ReasonSeafileLinkAlreadyExists,
	"Tagging":                        ReasonContactTaggingAlreadyExists,
	"User":                           ReasonAccountUserAlreadyExists,
}

var reasonPlaceholder = regexp.MustCompile(`\{([^{}]*)\}`)

// WithReason attaches a reason code and params and sets Message and
// Details["reason"] to the rendered English template. If the code is unknown
// or the params do not match the registered names exactly, the error is left
// untouched (clients fall back to English) and an info line is logged; a
// request path never panics over this.
func (e *AppError) WithReason(code ReasonCode, params map[string]any) *AppError {
	return e.applyReason(code, params, true)
}

// withDefaultReason is WithReason for a constructor's built-in default code.
// It leaves Details alone: the sentence is the message itself, so a
// details["reason"] copy would be noise (and a 5xx must carry no details).
func (e *AppError) withDefaultReason(code ReasonCode, params map[string]any) *AppError {
	return e.applyReason(code, params, false)
}

func (e *AppError) applyReason(code ReasonCode, params map[string]any, setDetail bool) *AppError {
	spec, ok := reasonRegistry[code]
	if !ok || !paramsMatch(spec.Params, params) {
		logger.Logger.Info().
			Str(logger.FieldEvent, "reason_params_mismatch").
			Str(logger.FieldReasonCode, string(code)).
			Msg("reason params do not match registry; sending error without reason")
		return e
	}
	rendered := reasonPlaceholder.ReplaceAllStringFunc(spec.Template, func(m string) string {
		return fmt.Sprint(params[m[1:len(m)-1]])
	})
	e.ReasonCode = string(code)
	e.ReasonParams = params
	e.Message = rendered
	observeReason(code, params)
	if setDetail {
		e.WithDetails("reason", rendered)
	}
	return e
}

func paramsMatch(names []string, params map[string]any) bool {
	if len(names) != len(params) {
		return false
	}
	for _, n := range names {
		if _, ok := params[n]; !ok {
			return false
		}
	}
	return true
}

// ReasonCodes returns every registered code, sorted. Client drift tests
// consume it.
func ReasonCodes() []ReasonCode {
	out := make([]ReasonCode, 0, len(reasonRegistry))
	for c := range reasonRegistry {
		out = append(out, c)
	}
	sort.Slice(out, func(i, j int) bool { return strings.Compare(string(out[i]), string(out[j])) < 0 })
	return out
}

// ReasonSpecFor returns the English template and declared param order.
func ReasonSpecFor(code ReasonCode) (template string, params []string, ok bool) {
	spec, ok := reasonRegistry[code]
	if !ok {
		return "", nil, false
	}
	return spec.Template, append([]string(nil), spec.Params...), true
}
