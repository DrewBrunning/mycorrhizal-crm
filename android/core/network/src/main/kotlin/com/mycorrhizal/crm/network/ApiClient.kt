package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.model.network.AcceptHouseholdSuggestionInput
import com.mycorrhizal.crm.model.network.AcceptHouseholdSuggestionResponse
import com.mycorrhizal.crm.model.network.AccountBundleExport
import com.mycorrhizal.crm.model.network.ActivitiesPage
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.model.network.ActivityImagesResponse
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.AddCircleMemberResponse
import com.mycorrhizal.crm.model.network.AddContactTagResponse
import com.mycorrhizal.crm.model.network.AddContactToActivitiesResponse
import com.mycorrhizal.crm.model.network.AddHouseholdMemberResponse
import com.mycorrhizal.crm.model.network.AddOccasionEventAttendeeResponse
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressSuggestionsResponse
import com.mycorrhizal.crm.model.network.AdminUser
import com.mycorrhizal.crm.model.network.AdminUserCreateInput
import com.mycorrhizal.crm.model.network.AdminUserUpdateInput
import com.mycorrhizal.crm.model.network.AdminUsersListResponse
import com.mycorrhizal.crm.model.network.AdoptContactImageRequest
import com.mycorrhizal.crm.model.network.ApiToken
import com.mycorrhizal.crm.model.network.ApiTokenCreateResponse
import com.mycorrhizal.crm.model.network.ApiTokenInput
import com.mycorrhizal.crm.model.network.ApiTokensResponse
import com.mycorrhizal.crm.model.network.ApplyContactAddressSuggestionInput
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressInput
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressResponse
import com.mycorrhizal.crm.model.network.AttachmentListResponse
import com.mycorrhizal.crm.model.network.AuditEventsResponse
import com.mycorrhizal.crm.model.network.AuditUndoResponse
import com.mycorrhizal.crm.model.network.AuthConfig
import com.mycorrhizal.crm.model.network.BackendError
import com.mycorrhizal.crm.model.network.BirthdayFilter
import com.mycorrhizal.crm.model.network.BirthdaysResponse
import com.mycorrhizal.crm.model.network.BulkContactOperationInput
import com.mycorrhizal.crm.model.network.BulkOperationResult
import com.mycorrhizal.crm.model.network.CadencePoliciesResponse
import com.mycorrhizal.crm.model.network.CadencePolicy
import com.mycorrhizal.crm.model.network.CadencePolicyInput
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.CalendarSubscriptionInput
import com.mycorrhizal.crm.model.network.CalendarSubscriptionsResponse
import com.mycorrhizal.crm.model.network.CalendarSyncResult
import com.mycorrhizal.crm.model.network.CardDavSyncScope
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.CardDavSyncScopePreview
import com.mycorrhizal.crm.model.network.ChangePasswordRequest
import com.mycorrhizal.crm.model.network.CheckPasswordStrengthRequest
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.CircleDetailResponse
import com.mycorrhizal.crm.model.network.CircleInput
import com.mycorrhizal.crm.model.network.CircleMember
import com.mycorrhizal.crm.model.network.CircleMemberInput
import com.mycorrhizal.crm.model.network.CircleTimelinePage
import com.mycorrhizal.crm.model.network.CirclesPage
import com.mycorrhizal.crm.model.network.CompletionsResponse
import com.mycorrhizal.crm.model.network.ContactActivitiesRequest
import com.mycorrhizal.crm.model.network.ContactActivitiesResponse
import com.mycorrhizal.crm.model.network.ContactAddressSuggestionsResponse
import com.mycorrhizal.crm.model.network.ContactBriefing
import com.mycorrhizal.crm.model.network.ContactCounts
import com.mycorrhizal.crm.model.network.ContactEntityLink
import com.mycorrhizal.crm.model.network.ContactEntityLinkAdoptResponse
import com.mycorrhizal.crm.model.network.ContactEntityLinkFromExistingInput
import com.mycorrhizal.crm.model.network.ContactEntityLinkFromExistingResponse
import com.mycorrhizal.crm.model.network.ContactEntityLinkInput
import com.mycorrhizal.crm.model.network.ContactEntityLinksResponse
import com.mycorrhizal.crm.model.network.ContactFieldValuesInput
import com.mycorrhizal.crm.model.network.ContactFieldValuesResponse
import com.mycorrhizal.crm.model.network.ContactFieldVisibility
import com.mycorrhizal.crm.model.network.ContactFieldVisibilityInput
import com.mycorrhizal.crm.model.network.ContactImage
import com.mycorrhizal.crm.model.network.ContactImagesResponse
import com.mycorrhizal.crm.model.network.ContactMapResponse
import com.mycorrhizal.crm.model.network.ContactMarkdownDocument
import com.mycorrhizal.crm.model.network.ContactMergeCommitResponse
import com.mycorrhizal.crm.model.network.ContactMergePreviewResponse
import com.mycorrhizal.crm.model.network.ContactMergeRequest
import com.mycorrhizal.crm.model.network.ContactNotesResponse
import com.mycorrhizal.crm.model.network.ContactPhotosResponse
import com.mycorrhizal.crm.model.network.ContactRecordInput
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ContactRemindersResponse
import com.mycorrhizal.crm.model.network.ContactScoreResponse
import com.mycorrhizal.crm.model.network.ContactShare
import com.mycorrhizal.crm.model.network.ContactShareInput
import com.mycorrhizal.crm.model.network.ContactSharesPage
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.model.network.ContactSubscriptionInput
import com.mycorrhizal.crm.model.network.ContactSubscriptionsResponse
import com.mycorrhizal.crm.model.network.ContactSyncResult
import com.mycorrhizal.crm.model.network.ContactTag
import com.mycorrhizal.crm.model.network.ContactTagInput
import com.mycorrhizal.crm.model.network.ContactTargetClosenessResponse
import com.mycorrhizal.crm.model.network.ContactTimelinePage
import com.mycorrhizal.crm.model.network.ContactsPage
import com.mycorrhizal.crm.model.network.ConversationAgenda
import com.mycorrhizal.crm.model.network.ConversationAgendaInput
import com.mycorrhizal.crm.model.network.ConversationAgendaPage
import com.mycorrhizal.crm.model.network.CreateActivityResponse
import com.mycorrhizal.crm.model.network.CreateCadencePolicyResponse
import com.mycorrhizal.crm.model.network.CreateCircleResponse
import com.mycorrhizal.crm.model.network.CreateContactResponse
import com.mycorrhizal.crm.model.network.CreateContactShareResponse
import com.mycorrhizal.crm.model.network.CreateConversationAgendaResponse
import com.mycorrhizal.crm.model.network.CreateFieldDefinitionResponse
import com.mycorrhizal.crm.model.network.CreateGiftResponse
import com.mycorrhizal.crm.model.network.CreateHouseholdResponse
import com.mycorrhizal.crm.model.network.CreateLifeEventResponse
import com.mycorrhizal.crm.model.network.CreateLinkFieldTypeResponse
import com.mycorrhizal.crm.model.network.CreateNoteResponse
import com.mycorrhizal.crm.model.network.CreateOccasionEventResponse
import com.mycorrhizal.crm.model.network.CreateOccasionObligationResponse
import com.mycorrhizal.crm.model.network.CreatePreferenceResponse
import com.mycorrhizal.crm.model.network.CreateRelationshipEdgeResponse
import com.mycorrhizal.crm.model.network.CreateReminderResponse
import com.mycorrhizal.crm.model.network.CreateTagResponse
import com.mycorrhizal.crm.model.network.DashboardResponse
import com.mycorrhizal.crm.model.network.DataDecayPolicy
import com.mycorrhizal.crm.model.network.DavPasswordPolicyInput
import com.mycorrhizal.crm.model.network.DavPasswordPolicyResponse
import com.mycorrhizal.crm.model.network.DeleteAccountRequest
import com.mycorrhizal.crm.model.network.DeviceGrant
import com.mycorrhizal.crm.model.network.DeviceGrantCreateRequest
import com.mycorrhizal.crm.model.network.DeviceGrantCreateResponse
import com.mycorrhizal.crm.model.network.DeviceGrantExchangeRequest
import com.mycorrhizal.crm.model.network.DeviceGrantsListResponse
import com.mycorrhizal.crm.model.network.DeviceRegistration
import com.mycorrhizal.crm.model.network.DeviceRegistrationInput
import com.mycorrhizal.crm.model.network.DeviceRegistrationsResponse
import com.mycorrhizal.crm.model.network.DiscussConversationAgendaInput
import com.mycorrhizal.crm.model.network.DismissHouseholdSuggestionInput
import com.mycorrhizal.crm.model.network.DuplicateDismissalInput
import com.mycorrhizal.crm.model.network.DuplicatePairsResponse
import com.mycorrhizal.crm.model.network.EnabledContactFieldsInput
import com.mycorrhizal.crm.model.network.EnabledContactFieldsResponse
import com.mycorrhizal.crm.model.network.Entity
import com.mycorrhizal.crm.model.network.EntityContactLink
import com.mycorrhizal.crm.model.network.EntityContactsResponse
import com.mycorrhizal.crm.model.network.EntityDeleteResponse
import com.mycorrhizal.crm.model.network.EntityDismissInput
import com.mycorrhizal.crm.model.network.EntityDismissResponse
import com.mycorrhizal.crm.model.network.EntityFromContactsInput
import com.mycorrhizal.crm.model.network.EntityFromContactsResponse
import com.mycorrhizal.crm.model.network.EntityInput
import com.mycorrhizal.crm.model.network.EntityListResponse
import com.mycorrhizal.crm.model.network.EntityMergeInput
import com.mycorrhizal.crm.model.network.EntityMergeResponse
import com.mycorrhizal.crm.model.network.EntityRestoreResponse
import com.mycorrhizal.crm.model.network.EntitySuggestionsResponse
import com.mycorrhizal.crm.model.network.ErrorAggregationResponse
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.ExportLossPreflightResponse
import com.mycorrhizal.crm.model.network.ExternalActivitiesPage
import com.mycorrhizal.crm.model.network.ExternalActivity
import com.mycorrhizal.crm.model.network.ExternalIdentitiesPage
import com.mycorrhizal.crm.model.network.FavoriteCountriesResponse
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.FeedCreateResponse
import com.mycorrhizal.crm.model.network.FeedInput
import com.mycorrhizal.crm.model.network.FeedsResponse
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.FieldDefinitionInput
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationInput
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationPreview
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationPreviewResponse
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationResponse
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationResult
import com.mycorrhizal.crm.model.network.FieldDefinitionReorderInput
import com.mycorrhizal.crm.model.network.FieldDefinitionsResponse
import com.mycorrhizal.crm.model.network.GeoPulseConfigInput
import com.mycorrhizal.crm.model.network.GeoPulseConfigResponse
import com.mycorrhizal.crm.model.network.GeoPulseConnectionTestResult
import com.mycorrhizal.crm.model.network.GeoPulseSuggestionsResponse
import com.mycorrhizal.crm.model.network.GeocodeDraftRequest
import com.mycorrhizal.crm.model.network.GeocodeDraftResponse
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.GiftInput
import com.mycorrhizal.crm.model.network.GiftShoppingListResponse
import com.mycorrhizal.crm.model.network.GiftsPage
import com.mycorrhizal.crm.model.network.GraphConnectionsResponse
import com.mycorrhizal.crm.model.network.GraphEntitiesResponse
import com.mycorrhizal.crm.model.network.HideEmptyFieldsInput
import com.mycorrhizal.crm.model.network.HideEmptyFieldsResponse
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.HouseholdDetailResponse
import com.mycorrhizal.crm.model.network.HouseholdInput
import com.mycorrhizal.crm.model.network.HouseholdMember
import com.mycorrhizal.crm.model.network.HouseholdMemberInput
import com.mycorrhizal.crm.model.network.HouseholdsPage
import com.mycorrhizal.crm.model.network.ImageCrop
import com.mycorrhizal.crm.model.network.ImmichAssetSummary
import com.mycorrhizal.crm.model.network.ImmichAssetsResponse
import com.mycorrhizal.crm.model.network.ImmichConfigInput
import com.mycorrhizal.crm.model.network.ImmichConfigResponse
import com.mycorrhizal.crm.model.network.ImmichConnectionTestResult
import com.mycorrhizal.crm.model.network.ImmichLinkRequest
import com.mycorrhizal.crm.model.network.ImmichPeopleResponse
import com.mycorrhizal.crm.model.network.ImmichPerson
import com.mycorrhizal.crm.model.network.ImmichPersonSummary
import com.mycorrhizal.crm.model.network.ImmichSummaryResponse
import com.mycorrhizal.crm.model.network.ImportCancelRequest
import com.mycorrhizal.crm.model.network.ImportConfirmRequest
import com.mycorrhizal.crm.model.network.ImportPreviewRequest
import com.mycorrhizal.crm.model.network.ImportPreviewResponse
import com.mycorrhizal.crm.model.network.ImportRecordsRequest
import com.mycorrhizal.crm.model.network.ImportResult
import com.mycorrhizal.crm.model.network.ImportRun
import com.mycorrhizal.crm.model.network.ImportRunDetail
import com.mycorrhizal.crm.model.network.ImportUploadResponse
import com.mycorrhizal.crm.model.network.IncomingShareGrant
import com.mycorrhizal.crm.model.network.IncomingShareGrantResponse
import com.mycorrhizal.crm.model.network.IncomingShareGrantsPage
import com.mycorrhizal.crm.model.network.InviteeSuggestionsResponse
import com.mycorrhizal.crm.model.network.JobRunHealthResponse
import com.mycorrhizal.crm.model.network.JobRunsResponse
import com.mycorrhizal.crm.model.network.LifeEvent
import com.mycorrhizal.crm.model.network.LifeEventInput
import com.mycorrhizal.crm.model.network.LifeEventsPage
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import com.mycorrhizal.crm.model.network.LinkFieldTypeReorderInput
import com.mycorrhizal.crm.model.network.LinkFieldTypesResponse
import com.mycorrhizal.crm.model.network.LoginRequest
import com.mycorrhizal.crm.model.network.LoginResponse
import com.mycorrhizal.crm.model.network.MainImageResponse
import com.mycorrhizal.crm.model.network.MapConfig
import com.mycorrhizal.crm.model.network.McpCallDetail
import com.mycorrhizal.crm.model.network.McpCallFilters
import com.mycorrhizal.crm.model.network.McpCallList
import com.mycorrhizal.crm.model.network.MeerkatConnectRequest
import com.mycorrhizal.crm.model.network.MeerkatConnectResponse
import com.mycorrhizal.crm.model.network.MeerkatFetchRequest
import com.mycorrhizal.crm.model.network.MessageResponse
import com.mycorrhizal.crm.model.network.MonicaConnectRequest
import com.mycorrhizal.crm.model.network.MonicaConnectResponse
import com.mycorrhizal.crm.model.network.MonicaFetchRequest
import com.mycorrhizal.crm.model.network.MycorrhizalFetchRequest
import com.mycorrhizal.crm.model.network.MycorrhizalUploadResponse
import com.mycorrhizal.crm.model.network.NextcloudConfigInput
import com.mycorrhizal.crm.model.network.NextcloudConfigResponse
import com.mycorrhizal.crm.model.network.NextcloudConnectionTestResult
import com.mycorrhizal.crm.model.network.NextcloudItemsResponse
import com.mycorrhizal.crm.model.network.NextcloudLinkRequest
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteImage
import com.mycorrhizal.crm.model.network.NoteImagesResponse
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.model.network.NotesPage
import com.mycorrhizal.crm.model.network.NotificationConfig
import com.mycorrhizal.crm.model.network.NotificationConfigInput
import com.mycorrhizal.crm.model.network.NotificationHealth
import com.mycorrhizal.crm.model.network.NotificationReenableRequest
import com.mycorrhizal.crm.model.network.NotificationReenableResult
import com.mycorrhizal.crm.model.network.NotificationTestChannelRequest
import com.mycorrhizal.crm.model.network.NotificationTestResult
import com.mycorrhizal.crm.model.network.OccasionCardListSummary
import com.mycorrhizal.crm.model.network.OccasionEvent
import com.mycorrhizal.crm.model.network.OccasionEventAttendee
import com.mycorrhizal.crm.model.network.OccasionEventAttendeeInput
import com.mycorrhizal.crm.model.network.OccasionEventAttendeeUpdateInput
import com.mycorrhizal.crm.model.network.OccasionEventDetail
import com.mycorrhizal.crm.model.network.OccasionEventInput
import com.mycorrhizal.crm.model.network.OccasionEventsResponse
import com.mycorrhizal.crm.model.network.OccasionObligation
import com.mycorrhizal.crm.model.network.OccasionObligationInput
import com.mycorrhizal.crm.model.network.OccasionObligationsResponse
import com.mycorrhizal.crm.model.network.OidcNativeExchangeRequest
import com.mycorrhizal.crm.model.network.OidcNativeExchangeResponse
import com.mycorrhizal.crm.model.network.OidcReauthStartInput
import com.mycorrhizal.crm.model.network.OidcReauthStartResponse
import com.mycorrhizal.crm.model.network.OutgoingShareGrant
import com.mycorrhizal.crm.model.network.OutgoingShareGrantResponse
import com.mycorrhizal.crm.model.network.OutgoingShareGrantsPage
import com.mycorrhizal.crm.model.network.OverdueCadencesResponse
import com.mycorrhizal.crm.model.network.OverdueDataDecayPoliciesResponse
import com.mycorrhizal.crm.model.network.PaperlessConfigInput
import com.mycorrhizal.crm.model.network.PaperlessConfigResponse
import com.mycorrhizal.crm.model.network.PaperlessConnectionTestResult
import com.mycorrhizal.crm.model.network.PaperlessDocument
import com.mycorrhizal.crm.model.network.PaperlessDocumentsResponse
import com.mycorrhizal.crm.model.network.PaperlessLinkRequest
import com.mycorrhizal.crm.model.network.PasswordResetConfirmRequest
import com.mycorrhizal.crm.model.network.PasswordResetRequest
import com.mycorrhizal.crm.model.network.PasswordStrength
import com.mycorrhizal.crm.model.network.Preference
import com.mycorrhizal.crm.model.network.PreferenceInput
import com.mycorrhizal.crm.model.network.PreferencesPage
import com.mycorrhizal.crm.model.network.RegisterRequest
import com.mycorrhizal.crm.model.network.RelationshipEdge
import com.mycorrhizal.crm.model.network.RelationshipEdgeInput
import com.mycorrhizal.crm.model.network.RelationshipEdgesPage
import com.mycorrhizal.crm.model.network.RelationshipSuggestionsResponse
import com.mycorrhizal.crm.model.network.Reminder
import com.mycorrhizal.crm.model.network.ReminderCompleteResponse
import com.mycorrhizal.crm.model.network.ReminderCompletion
import com.mycorrhizal.crm.model.network.RevokeAllApiTokensResponse
import com.mycorrhizal.crm.model.network.RevokeAllDeviceGrantsResponse
import com.mycorrhizal.crm.model.network.RevokeAllFeedsResponse
import com.mycorrhizal.crm.model.network.RevokeOtherSessionsResponse
import com.mycorrhizal.crm.model.network.SeafileConfigInput
import com.mycorrhizal.crm.model.network.SeafileConfigResponse
import com.mycorrhizal.crm.model.network.SeafileConnectionTestResult
import com.mycorrhizal.crm.model.network.SeafileItem
import com.mycorrhizal.crm.model.network.SeafileItemsResponse
import com.mycorrhizal.crm.model.network.SeafileLibrariesResponse
import com.mycorrhizal.crm.model.network.SeafileLibrary
import com.mycorrhizal.crm.model.network.SeafileLinkRequest
import com.mycorrhizal.crm.model.network.SearchResult
import com.mycorrhizal.crm.model.network.SelfContactRequest
import com.mycorrhizal.crm.model.network.ServerHealth
import com.mycorrhizal.crm.model.network.SessionInfo
import com.mycorrhizal.crm.model.network.SessionsResponse
import com.mycorrhizal.crm.model.network.SetMainImageRequest
import com.mycorrhizal.crm.model.network.ShareBlock
import com.mycorrhizal.crm.model.network.ShareBlockInput
import com.mycorrhizal.crm.model.network.ShareBlockResponse
import com.mycorrhizal.crm.model.network.ShareBlocksResponse
import com.mycorrhizal.crm.model.network.ShareGrantContent
import com.mycorrhizal.crm.model.network.ShareGrantContentResponse
import com.mycorrhizal.crm.model.network.ShareGrantDeclineInput
import com.mycorrhizal.crm.model.network.ShareGrantInput
import com.mycorrhizal.crm.model.network.ShareGrantNotifications
import com.mycorrhizal.crm.model.network.ShareGrantPatch
import com.mycorrhizal.crm.model.network.SourceImportPreviewResponse
import com.mycorrhizal.crm.model.network.SourceImportStatus
import com.mycorrhizal.crm.model.network.SubsystemHealthResponse
import com.mycorrhizal.crm.model.network.SuggestRelationshipsResponse
import com.mycorrhizal.crm.model.network.SystemEventsResponse
import com.mycorrhizal.crm.model.network.SystemStatusResponse
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.model.network.TagDetailResponse
import com.mycorrhizal.crm.model.network.TagInput
import com.mycorrhizal.crm.model.network.TagsPage
import com.mycorrhizal.crm.model.network.TargetClosenessInput
import com.mycorrhizal.crm.model.network.TimelineBuckets
import com.mycorrhizal.crm.model.network.TimelineEvent
import com.mycorrhizal.crm.model.network.TimelineTypes
import com.mycorrhizal.crm.model.network.TimelineWireItem
import com.mycorrhizal.crm.model.network.TimelineWirePage
import com.mycorrhizal.crm.model.network.TrashEntityListResponse
import com.mycorrhizal.crm.model.network.TrashListResponse
import com.mycorrhizal.crm.model.network.TrashPurgeResponse
import com.mycorrhizal.crm.model.network.TrashRestoreResponse
import com.mycorrhizal.crm.model.network.TwoFactorCodeInput
import com.mycorrhizal.crm.model.network.TwoFactorConfirmResponse
import com.mycorrhizal.crm.model.network.TwoFactorSetupResponse
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.UpcomingOccasionsResponse
import com.mycorrhizal.crm.model.network.UpdateDateFormatRequest
import com.mycorrhizal.crm.model.network.UpdateLanguageRequest
import com.mycorrhizal.crm.model.network.UpdateTimeFormatRequest
import com.mycorrhizal.crm.model.network.UploadActivityImageResponse
import com.mycorrhizal.crm.model.network.UploadContactImageResponse
import com.mycorrhizal.crm.model.network.UploadNoteImageResponse
import com.mycorrhizal.crm.model.network.UserDirectoryEntry
import com.mycorrhizal.crm.model.network.UserDirectoryResponse
import com.mycorrhizal.crm.model.network.UserProfile
import com.mycorrhizal.crm.model.network.WebAuthnCredentialListResponse
import com.mycorrhizal.crm.model.network.WebAuthnDeleteCodeInput
import com.mycorrhizal.crm.model.network.WebAuthnProofBeginInput
import com.mycorrhizal.crm.model.network.WebAuthnRegisterBeginInput
import com.mycorrhizal.crm.model.network.WebAuthnRegisterResponse
import com.mycorrhizal.crm.model.network.WebDAVItem
import com.mycorrhizal.crm.model.network.Webhook
import com.mycorrhizal.crm.model.network.WebhookCreateResponse
import com.mycorrhizal.crm.model.network.WebhookDeliveriesResponse
import com.mycorrhizal.crm.model.network.WebhookDelivery
import com.mycorrhizal.crm.model.network.WebhookInput
import com.mycorrhizal.crm.model.network.WebhookTestResponse
import com.mycorrhizal.crm.model.network.WebhooksResponse
import com.mycorrhizal.crm.model.network.stripProjectedEntries
import com.squareup.moshi.JsonReader
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink

/**
 * Hand-written typed client for the Phase-1 backend surface (login, current
 * user, contacts list/detail). Request URLs use a placeholder origin; the
 * [BaseUrlInterceptor] rewrites them onto the user's configured server.
 *
 * Generated openapi-generator output is the long-term replacement once the
 * spec's allOf/oneOf schemas are flattened (ticket §1.3); this client is
 * deliberately small and endpoint-focused so the swap stays local to
 * :core:network.
 */
class ApiClient(
    private val okHttpClient: OkHttpClient,
    private val moshi: Moshi,
    /** The deadline for one [sendQueuedCreate] call. Injected so tests can shorten it. */
    private val queuedCreateTimeoutMillis: Long = QUEUED_CREATE_TIMEOUT_MILLIS,
    /**
     * The device's IANA zone id, read on every request (the user can cross zones). Injected so
     * tests can pin it; the default is the JVM's current default zone.
     */
    private val timeZoneId: () -> String = { ZoneId.systemDefault().id }
) {
    private val jsonMediaType = "application/json".toMediaType()

    /**
     * Adds the optional `tz` query parameter (backend #2762, ADR 0015 Rule 4) to a read that
     * decides which calendar day is "today", so the server counts from the device's day rather
     * than its own reminder zone (issues #2617, #2679). Skipped when the device zone is not one
     * the server accepts, because a bad value is a 400 `validation_timezone_invalid` that would
     * fail the whole read; an older server ignores the parameter.
     */
    private fun HttpUrl.Builder.addViewerTimeZone(): HttpUrl.Builder {
        viewerTimeZoneOrNull(timeZoneId())?.let { addQueryParameter("tz", it) }
        return this
    }

    /** A `tz`-carrying URL for a fixed [path] that has no other query parameters. */
    private fun withViewerTimeZone(path: String): String =
        path.toHttpUrl().newBuilder().addViewerTimeZone().build().toString()

    /**
     * POST /api/v1/login. For a 2FA account the response carries
     * `two_factor_required: true` and sets a short-lived `2fa_pending` cookie
     * but NO session — [LoginResult.twoFactorRequired] is set and
     * [LoginResult.pending2faCookie] holds the captured challenge value so a
     * later [complete2faLogin] can exchange it. For a non-2FA account the
     * `auth_token` JWT is captured from the Set-Cookie header as before.
     */
    suspend fun login(identifier: String, password: String): Result<LoginResult> = executePost(
        LOGIN_PATH,
        LoginRequest(identifier = identifier, password = password)
    ) { response, body ->
        val loginResponse = moshi.adapter(LoginResponse::class.java).fromJson(body)
        val twoFactorRequired = loginResponse?.twoFactorRequired == true
        val setCookies = response.headers("Set-Cookie")
        LoginResult(
            token = if (twoFactorRequired) null else extractCookie(setCookies, AUTH_COOKIE),
            language = loginResponse?.language,
            dateFormat = loginResponse?.dateFormat,
            twoFactorRequired = twoFactorRequired,
            pending2faCookie = if (twoFactorRequired) {
                extractCookie(
                    setCookies,
                    TWO_FACTOR_COOKIE
                )
            } else {
                null
            },
            methods = if (twoFactorRequired) loginResponse.methods else null
        )
    }

    /**
     * POST /api/v1/login/2fa — step 2 of interactive login for a 2FA account.
     * The server requires the short-lived `2fa_pending` challenge cookie from
     * the preceding [login]; the OkHttp stack has no cookie jar, so the value
     * captured by [login] is forwarded as a Cookie header. On success the real
     * `auth_token` cookie is captured exactly like [login].
     *
     * Errors stay distinguishable by status: 400 invalid code, 401 missing/
     * expired/consumed challenge, 429 account lockout — each surfaces as
     * [ApiError.Client] with that code (a 429 body's flat `message` is parsed
     * so it can be shown verbatim, mirroring the web's 429 branch).
     */
    suspend fun complete2faLogin(code: String, pending2faCookie: String): Result<LoginResult> {
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$LOGIN_2FA_PATH".toHttpUrl())
            .addHeader("Cookie", "$TWO_FACTOR_COOKIE=$pending2faCookie")
            .post(OneShotBody(TwoFactorCodeInput(code).toJsonBody()))
            .build()
        return execute(request) { response, body ->
            val loginResponse = moshi.adapter(LoginResponse::class.java).fromJson(body)
            val token = extractCookie(response.headers("Set-Cookie"), AUTH_COOKIE)
            LoginResult(
                token = token,
                language = loginResponse?.language,
                dateFormat = loginResponse?.dateFormat
            )
        }
    }

    // --- Issue #1293 WebAuthn / passkeys (backend #593; ADR 0034). Nothing in
    // the app calls these until the Credential Manager ceremony slice lands.
    // Option blobs and credential JSON are raw strings, passed through verbatim.

    /**
     * POST /api/v1/webauthn/login/begin — passkey step 2 of login. Needs the
     * `2fa_pending` cookie from [login] (no session yet, so it is forwarded as
     * a header like [complete2faLogin]). Returns the raw
     * PublicKeyCredentialRequestOptions JSON. 400 no challenge, 401 expired,
     * 409 no passkey registered / RP not configured.
     */
    suspend fun webauthnLoginBegin(pending2faCookie: String): Result<String> {
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$WEBAUTHN_PATH/login/begin".toHttpUrl())
            .addHeader("Cookie", "$TWO_FACTOR_COOKIE=$pending2faCookie")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        return execute(request) { _, body -> body.ifBlank { null } }
    }

    /**
     * POST /api/v1/webauthn/login/finish — [credentialJson] is the serialized
     * PublicKeyCredential from the authenticator, sent verbatim. On success the
     * real `auth_token` cookie is captured exactly like [complete2faLogin].
     * Errors: 400 no challenge, 401 rejected/expired, 403 client too old,
     * 409 no login in progress, 429 lockout.
     */
    suspend fun webauthnLoginFinish(
        credentialJson: String,
        pending2faCookie: String
    ): Result<LoginResult> {
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$WEBAUTHN_PATH/login/finish".toHttpUrl())
            .addHeader("Cookie", "$TWO_FACTOR_COOKIE=$pending2faCookie")
            .post(OneShotBody(credentialJson.toRequestBody(jsonMediaType)))
            .build()
        return execute(request) { response, body ->
            val loginResponse = runCatching {
                moshi.adapter(
                    LoginResponse::class.java
                ).fromJson(body)
            }.getOrNull()
            LoginResult(
                token = extractCookie(response.headers("Set-Cookie"), AUTH_COOKIE),
                language = loginResponse?.language,
                dateFormat = loginResponse?.dateFormat
            )
        }
    }

    /**
     * POST /api/v1/webauthn/login/passwordless/begin — passwordless passkey
     * login (discussion #2355). Public: no password and no `2fa_pending`
     * cookie. Returns the one-use ceremony token plus the raw
     * PublicKeyCredentialRequestOptions JSON.
     */
    suspend fun webauthnPasswordlessLoginBegin(): Result<PasswordlessLoginBegin> {
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$WEBAUTHN_PATH/login/passwordless/begin".toHttpUrl())
            .post(ByteArray(0).toRequestBody(null))
            .build()
        return execute(request) { _, body -> parsePasswordlessLoginBegin(body) }
    }

    /**
     * POST /api/v1/webauthn/login/passwordless/finish — [credentialJson] is the
     * serialized PublicKeyCredential from the authenticator, sent verbatim as
     * the body's `assertion` object alongside the ceremony token. On success
     * the real `auth_token` cookie is captured exactly like [webauthnLoginFinish].
     */
    suspend fun webauthnPasswordlessLoginFinish(
        ceremonyToken: String,
        credentialJson: String
    ): Result<LoginResult> {
        if (!isJsonObject(credentialJson)) {
            return Result.failure(ApiError.Parse(ASSERTION_NOT_OBJECT))
        }
        val tokenJson = moshi.adapter(String::class.java).toJson(ceremonyToken)
        val body = """{"ceremony_token":$tokenJson,"assertion":$credentialJson}"""
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$WEBAUTHN_PATH/login/passwordless/finish".toHttpUrl())
            .post(OneShotBody(body.toRequestBody(jsonMediaType)))
            .build()
        return execute(request) { response, responseBody ->
            val loginResponse = runCatching {
                moshi.adapter(
                    LoginResponse::class.java
                ).fromJson(responseBody)
            }.getOrNull()
            LoginResult(
                token = extractCookie(response.headers("Set-Cookie"), AUTH_COOKIE),
                language = loginResponse?.language,
                dateFormat = loginResponse?.dateFormat
            )
        }
    }

    /**
     * POST /api/v1/webauthn/register/begin — authenticated. Returns the raw
     * PublicKeyCredentialCreationOptions JSON. 400 invalid name or (issue
     * #1337) a missing/wrong proof, 403 OIDC account, 409 RP not configured,
     * 429 proof guessing locked out.
     *
     * The server needs the account password ([currentPassword], #3554) and,
     * once the account holds a second factor, a live proof: a TOTP/recovery
     * [code], or [assertionJson] — a serialized PublicKeyCredential obtained
     * against [webauthnProofBegin]'s options, embedded verbatim as the body's
     * `assertion` object. Only a request with no credential at all may use the
     * server's post-login window instead, so a null one is left out. A
     * malformed [assertionJson] is a [ApiError.Parse] without a round trip.
     */
    suspend fun webauthnRegisterBegin(
        name: String? = null,
        code: String? = null,
        assertionJson: String? = null,
        currentPassword: String? = null
    ): Result<String> {
        val cleanName = name?.takeIf { it.isNotBlank() }
        if (code == null && assertionJson == null && currentPassword == null) {
            return executePost(
                "$WEBAUTHN_PATH/register/begin",
                WebAuthnRegisterBeginInput(cleanName)
            ) { _, body -> body.ifBlank { null } }
        }
        val json = enrollmentProofBody(cleanName, code, assertionJson, currentPassword)
            ?: return Result.failure(ApiError.Parse(ASSERTION_NOT_OBJECT))
        return executeRawPost(
            "$WEBAUTHN_PATH/register/begin",
            json,
            oneShot = true
        ) { _, body -> body.ifBlank { null } }
    }

    /**
     * POST /api/v1/webauthn/register/finish — [credentialJson] is the
     * serialized attestation PublicKeyCredential, sent verbatim. 201 with the
     * new credential + any freshly minted recovery codes (shown once). The
     * server re-issues the session cookie when this is the account's first
     * factor, so [ReissuedTokenResult.reissuedToken] carries it.
     */
    suspend fun webauthnRegisterFinish(
        credentialJson: String
    ): Result<ReissuedTokenResult<WebAuthnRegisterResponse>> {
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$WEBAUTHN_PATH/register/finish".toHttpUrl())
            // The answer can carry recovery codes, shown once.
            .post(OneShotBody(credentialJson.toRequestBody(jsonMediaType)))
            .build()
        return execute(request) { response, body ->
            val parsed = moshi.adapter(WebAuthnRegisterResponse::class.java).fromJson(body)
            if (parsed == null) {
                null
            } else {
                ReissuedTokenResult(
                    parsed,
                    extractCookie(response.headers("Set-Cookie"), AUTH_COOKIE)
                )
            }
        }
    }

    /**
     * POST /api/v1/webauthn/assert/begin — authenticated proof-of-possession
     * options for removing a passkey. [excludeId] (the passkey being removed,
     * #1317) is left out of `allowCredentials` server-side so the authenticator
     * cannot pick it. 404 unknown/foreign id, 409 no other passkey remains.
     */
    suspend fun webauthnProofBegin(excludeId: String? = null): Result<String> = executePost(
        "$WEBAUTHN_PATH/assert/begin",
        WebAuthnProofBeginInput(excludeId?.takeIf { it.isNotBlank() })
    ) { _, body -> body.ifBlank { null } }

    /** GET /api/v1/webauthn/credentials — id, name and timestamps only. */
    suspend fun listWebAuthnCredentials(): Result<WebAuthnCredentialListResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$WEBAUTHN_PATH/credentials") { _, body ->
            moshi.adapter(WebAuthnCredentialListResponse::class.java).fromJson(body)
        }

    /**
     * DELETE /api/v1/webauthn/credentials/{id} with a TOTP/recovery [code]
     * proof. 400 missing/invalid proof, 404 unknown id. Removing the account's
     * LAST second factor bumps token_version server-side and re-issues the
     * session cookie (#1338), so [ReissuedTokenResult.reissuedToken] carries it.
     */
    suspend fun deleteWebAuthnCredential(
        id: String,
        code: String
    ): Result<ReissuedTokenResult<MessageResponse>> = deleteWebAuthnCredentialWithBody(
        id,
        moshi.adapter(
            WebAuthnDeleteCodeInput::class.java
        ).toJson(WebAuthnDeleteCodeInput(code))
    )

    /**
     * DELETE /api/v1/webauthn/credentials/{id} with a passkey-assertion proof:
     * [assertionJson] is the serialized PublicKeyCredential obtained against
     * [webauthnProofBegin]'s options (made with a DIFFERENT passkey), embedded
     * verbatim as the body's `assertion` object.
     */
    suspend fun deleteWebAuthnCredentialWithAssertion(
        id: String,
        assertionJson: String
    ): Result<ReissuedTokenResult<MessageResponse>> {
        // Validate it is a JSON object before splicing, so a malformed blob is a Parse error, not a 400 round-trip.
        if (!isJsonObject(
                assertionJson
            )
        ) {
            return Result.failure(ApiError.Parse(ASSERTION_NOT_OBJECT))
        }
        return deleteWebAuthnCredentialWithBody(id, "{\"assertion\":$assertionJson}")
    }

    private fun isJsonObject(json: String): Boolean = runCatching {
        moshi.adapter(
            Any::class.java
        ).fromJson(json) is Map<*, *>
    }.getOrDefault(false)

    /**
     * The enrollment body of [webauthnRegisterBegin] / [setupTwoFactor] when a
     * proof rides along (#1337): optional `name`, `current_password` and `code`,
     * and/or the raw `assertion` object spliced verbatim. Null when [assertionJson] is not a
     * JSON object.
     */
    private fun enrollmentProofBody(
        name: String?,
        code: String?,
        assertionJson: String?,
        currentPassword: String? = null
    ): String? {
        if (assertionJson != null && !isJsonObject(assertionJson)) return null
        val string = moshi.adapter(String::class.java)
        val parts = buildList {
            if (name != null) add("\"name\":${string.toJson(name)}")
            if (currentPassword != null) {
                add("\"current_password\":${string.toJson(currentPassword)}")
            }
            if (code != null) add("\"code\":${string.toJson(code)}")
            if (assertionJson != null) add("\"assertion\":$assertionJson")
        }
        return parts.joinToString(separator = ",", prefix = "{", postfix = "}")
    }

    private suspend fun <T> executeRawPost(
        path: String,
        jsonBody: String,
        oneShot: Boolean = false,
        mapper: (okhttp3.Response, String) -> T?
    ): Result<T> {
        val json = jsonBody.toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$path".toHttpUrl())
            .post(if (oneShot) OneShotBody(json) else json)
            .build()
        return execute(request, mapper = mapper)
    }

    private suspend fun deleteWebAuthnCredentialWithBody(
        id: String,
        jsonBody: String
    ): Result<ReissuedTokenResult<MessageResponse>> {
        val url = "$PLACEHOLDER_ORIGIN$WEBAUTHN_PATH/credentials".toHttpUrl().newBuilder()
            .addPathSegment(id)
            .build()
        val request = Request.Builder()
            .url(url)
            .delete(OneShotBody(jsonBody.toRequestBody(jsonMediaType)))
            .build()
        return execute(request) { response, body ->
            val parsed = moshi.adapter(MessageResponse::class.java).fromJson(body)
            if (parsed == null) {
                null
            } else {
                ReissuedTokenResult(
                    parsed,
                    extractCookie(response.headers("Set-Cookie"), AUTH_COOKIE)
                )
            }
        }
    }

    // --- N8 2FA management (issue #158, web parity #814). Authenticated —
    // the bearer session rides the Authorization header like every other
    // `/users/*` call. confirm/disable bump token_version server-side, which
    // re-issues the session as a fresh `auth_token` cookie: [ReissuedTokenResult]
    // carries that cookie so the data layer can refresh the stored JWT and the
    // current session survives the mutation.

    /** GET /api/v1/users/2fa/status — `{ enabled }`. */
    suspend fun getTwoFactorStatus(): Result<TwoFactorStatusResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$TWO_FACTOR_PATH/status") { _, body ->
            moshi.adapter(TwoFactorStatusResponse::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/users/2fa/setup — mints a pending TOTP secret. 409 if already enabled; 403 for OIDC accounts.
     * A passkey-only account already holds a second factor, so (issue #1337)
     * setup needs a live proof: a recovery [code], or [assertionJson] from
     * [webauthnProofBegin]'s options. 400 = missing/wrong proof, 429 = locked out.
     */
    suspend fun setupTwoFactor(
        code: String? = null,
        assertionJson: String? = null
    ): Result<TwoFactorSetupResponse> {
        val parse = { _: okhttp3.Response, body: String ->
            moshi.adapter(TwoFactorSetupResponse::class.java).fromJson(body)
        }
        if (code == null && assertionJson == null) {
            return executePostEmpty(
                "$TWO_FACTOR_PATH/setup",
                mapper = parse
            )
        }
        val json = enrollmentProofBody(null, code, assertionJson)
            ?: return Result.failure(ApiError.Parse(ASSERTION_NOT_OBJECT))
        return executeRawPost("$TWO_FACTOR_PATH/setup", json, oneShot = true, mapper = parse)
    }

    /** POST /api/v1/users/2fa/confirm — enables 2FA and mints the one-time recovery codes; re-issues the session cookie. */
    suspend fun confirmTwoFactor(
        code: String
    ): Result<ReissuedTokenResult<TwoFactorConfirmResponse>> = executePost(
        "$TWO_FACTOR_PATH/confirm",
        TwoFactorCodeInput(code),
        oneShot = true
    ) { response, body ->
        val parsed = moshi.adapter(TwoFactorConfirmResponse::class.java).fromJson(body)
        if (parsed == null) {
            null
        } else {
            ReissuedTokenResult(
                parsed,
                extractCookie(response.headers("Set-Cookie"), AUTH_COOKIE)
            )
        }
    }

    /** POST /api/v1/users/2fa/disable — disables 2FA with a live code; re-issues the session cookie. */
    suspend fun disableTwoFactor(code: String): Result<ReissuedTokenResult<MessageResponse>> =
        executePost(
            "$TWO_FACTOR_PATH/disable",
            TwoFactorCodeInput(code),
            oneShot = true
        ) { response, body ->
            val parsed = moshi.adapter(MessageResponse::class.java).fromJson(body)
            if (parsed == null) {
                null
            } else {
                ReissuedTokenResult(
                    parsed,
                    extractCookie(response.headers("Set-Cookie"), AUTH_COOKIE)
                )
            }
        }

    /**
     * POST /api/v1/users/2fa/recovery-codes/regenerate — new codes shown plaintext exactly once.
     * The proof is a live [code] (TOTP or recovery) or, issue #1354, [assertionJson] from
     * [webauthnProofBegin]'s options (the only proof a passkey-only account can give). 400 =
     * missing/wrong proof, 429 = locked out by the shared proof limiter (issue #1352).
     */
    suspend fun regenerateRecoveryCodes(
        code: String? = null,
        assertionJson: String? = null
    ): Result<ReissuedTokenResult<TwoFactorConfirmResponse>> {
        val json = enrollmentProofBody(null, code, assertionJson)
            ?: return Result.failure(ApiError.Parse(ASSERTION_NOT_OBJECT))
        return executeRawPost(
            "$TWO_FACTOR_PATH/recovery-codes/regenerate",
            json,
            oneShot = true
        ) { response, body ->
            val parsed = moshi.adapter(TwoFactorConfirmResponse::class.java).fromJson(body)
            if (parsed == null) {
                null
            } else {
                ReissuedTokenResult(
                    parsed,
                    extractCookie(response.headers("Set-Cookie"), AUTH_COOKIE)
                )
            }
        }
    }

    /** GET /api/v1/users/me. */
    suspend fun currentUser(): Result<UserProfile> =
        executeGet("$PLACEHOLDER_ORIGIN$ME_PATH") { _, body ->
            moshi.adapter(UserProfile::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/auth/oidc/config — public, unauthenticated. Fetched by
     * RegisterScreen to show a "registration disabled" notice up front and by
     * LoginScreen to decide whether the server advertises SSO.
     */
    suspend fun getAuthConfig(): Result<AuthConfig> =
        executeGet("$PLACEHOLDER_ORIGIN$AUTH_CONFIG_PATH") { _, body ->
            moshi.adapter(AuthConfig::class.java).fromJson(body)
        }

    /**
     * GET /health — public, unauthenticated, unversioned. The single source of
     * truth for the server version on this client (issue #528): the body
     * carries the server's own build version plus the compatibility contract
     * fields (`min_client_version` / `api_contract_version`). Fetched once per
     * session; any failure fails open to "compatible" (the policy's fail-open
     * rule), so callers must not treat this as a hard dependency.
     */
    suspend fun getHealth(): Result<ServerHealth> =
        executeGet("$PLACEHOLDER_ORIGIN$HEALTH_PATH") { _, body ->
            moshi.adapter(ServerHealth::class.java).fromJson(body)
        }

    // M26: account creation + password reset. All public and rate-limited
    // server-side (AuthRateLimitMiddleware); the register flow auto-logs-in on
    // success (the ticket's test case 3), so this surface pairs with [login].

    /** POST /api/v1/register — 201 `{ message }`; 409 on duplicate email/username. */
    suspend fun register(
        username: String,
        email: String,
        password: String
    ): Result<MessageResponse> = executePost(
        REGISTER_PATH,
        RegisterRequest(username = username, email = email, password = password)
    ) { _, body ->
        moshi.adapter(MessageResponse::class.java).fromJson(body)
    }

    /** POST /api/v1/check-password-strength — raw, unwrapped [PasswordStrength]. */
    suspend fun checkPasswordStrength(password: String): Result<PasswordStrength> = executePost(
        CHECK_PASSWORD_STRENGTH_PATH,
        CheckPasswordStrengthRequest(password)
    ) { _, body ->
        moshi.adapter(PasswordStrength::class.java).fromJson(body)
    }

    /** POST /api/v1/password-reset/request — anti-enumeration: always the same message. */
    suspend fun requestPasswordReset(email: String): Result<MessageResponse> =
        executePost(PASSWORD_RESET_REQUEST_PATH, PasswordResetRequest(email)) { _, body ->
            moshi.adapter(MessageResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/password-reset/confirm — resets the password and bumps TokenVersion. */
    suspend fun confirmPasswordReset(token: String, password: String): Result<MessageResponse> =
        executePost(
            PASSWORD_RESET_CONFIRM_PATH,
            PasswordResetConfirmRequest(token = token, password = password)
        ) { _, body ->
            moshi.adapter(MessageResponse::class.java).fromJson(body)
        }

    // --- M25: settings surfaces (profile prefs, webhooks, notification channels) ---
    // All endpoints pre-date the Android client (route table in
    // backend/routes/routes.go); the gap this ticket closes is the missing
    // client surface, not the backend.

    /** PATCH /api/v1/users/language — the same route web's SettingsPage uses. */
    suspend fun updateLanguage(language: String): Result<MessageResponse> = executePatch(
        "$PLACEHOLDER_ORIGIN$USERS_PATH/language",
        UpdateLanguageRequest(language)
    ) { _, body ->
        moshi.adapter(MessageResponse::class.java).fromJson(body)
    }

    /** PATCH /api/v1/users/date-format — the same route web's SettingsPage uses. */
    suspend fun updateDateFormat(dateFormat: String): Result<MessageResponse> = executePatch(
        "$PLACEHOLDER_ORIGIN$USERS_PATH/date-format",
        UpdateDateFormatRequest(dateFormat)
    ) { _, body ->
        moshi.adapter(MessageResponse::class.java).fromJson(body)
    }

    /** PATCH /api/v1/users/time-format — the same route web's SettingsPage uses. */
    suspend fun updateTimeFormat(timeFormat: String): Result<MessageResponse> = executePatch(
        "$PLACEHOLDER_ORIGIN$USERS_PATH/time-format",
        UpdateTimeFormatRequest(timeFormat)
    ) { _, body ->
        moshi.adapter(MessageResponse::class.java).fromJson(body)
    }

    /**
     * PATCH /api/v1/users/me/self-contact (T90, issue #831 Android parity) —
     * sets the caller's "Me" contact pointer to [vcardUid], the same route
     * web's Mark as Me / Unmark as Me uses. A null [vcardUid] clears the
     * pointer; a non-null one must resolve to a non-deleted contact the
     * caller owns (the server 404s otherwise).
     */
    suspend fun updateSelfContact(vcardUid: String?): Result<MessageResponse> = executePatch(
        "$PLACEHOLDER_ORIGIN$ME_PATH/self-contact",
        SelfContactRequest(vcardUid)
    ) { _, body ->
        moshi.adapter(MessageResponse::class.java).fromJson(body)
    }

    /**
     * GET /api/v1/users/enabled-contact-fields (issue #832 Android parity) —
     * the fields the "Contact field settings" screen has enabled. Null means
     * the user has never configured this; callers must run the result through
     * `resolveEnabledFields` rather than treating null/empty the same way.
     */
    suspend fun getEnabledContactFields(): Result<EnabledContactFieldsResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$USERS_PATH/enabled-contact-fields") { _, body ->
            moshi.adapter(EnabledContactFieldsResponse::class.java).fromJson(body)
        }

    /**
     * PATCH /api/v1/users/enabled-contact-fields (issue #832 Android parity)
     * — the same route web's ContactFieldSettings uses. [fields] is always a
     * concrete (possibly empty) list; the response echoes back the stored
     * list, never null.
     */
    suspend fun updateEnabledContactFields(
        fields: List<String>
    ): Result<EnabledContactFieldsResponse> = executePatch(
        "$PLACEHOLDER_ORIGIN$USERS_PATH/enabled-contact-fields",
        EnabledContactFieldsInput(fields)
    ) { _, body ->
        moshi.adapter(EnabledContactFieldsResponse::class.java).fromJson(body)
    }

    /** GET /api/v1/users/favorite-countries (#3206) — ordered favourites for the country picker. */
    suspend fun getFavoriteCountries(): Result<FavoriteCountriesResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$USERS_PATH/favorite-countries") { _, body ->
            moshi.adapter(FavoriteCountriesResponse::class.java).fromJson(body)
        }

    /**
     * PATCH /api/v1/users/dav-password-policy (issue #3895) — whether the account
     * password may authenticate CardDAV/CalDAV. Returns the stored value.
     */
    suspend fun updateDavPasswordPolicy(allow: Boolean): Result<Boolean> = executePatch(
        "$PLACEHOLDER_ORIGIN$DAV_PASSWORD_POLICY_PATH",
        DavPasswordPolicyInput(allow)
    ) { _, body ->
        moshi.adapter(DavPasswordPolicyResponse::class.java).fromJson(body)?.allowDavPassword
    }

    /**
     * GET /api/v1/users/me/birthday-filter (issue #3899; #3441, first shipped in v1.9.0) —
     * the account's birthday filter. An account that never set one answers `all` with no
     * circles; an unknown mode from a newer server is passed on untouched.
     */
    suspend fun getBirthdayFilter(): Result<BirthdayFilter> =
        executeGet("$PLACEHOLDER_ORIGIN$BIRTHDAY_FILTER_PATH") { _, body ->
            moshi.adapter(BirthdayFilter::class.java).fromJson(body)
        }

    /**
     * PUT /api/v1/users/me/birthday-filter (issue #3899; #3441, first shipped in v1.9.0) —
     * replaces the filter and returns what the server stored.
     */
    suspend fun saveBirthdayFilter(filter: BirthdayFilter): Result<BirthdayFilter> =
        executePut("$PLACEHOLDER_ORIGIN$BIRTHDAY_FILTER_PATH", filter) { _, body ->
            moshi.adapter(BirthdayFilter::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/users/me/carddav-sync-scope (issue #3900; #1993, ADR 0041, first shipped in
     * v1.6.0) — which circles the CardDAV address book serves. An account that never set a
     * scope answers `all` with no circles; an unknown mode is passed on untouched.
     */
    suspend fun getCardDavSyncScope(): Result<CardDavSyncScope> =
        executeGet("$PLACEHOLDER_ORIGIN$CARDDAV_SYNC_SCOPE_PATH") { _, body ->
            moshi.adapter(CardDavSyncScope::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/users/me/carddav-sync-scope/preview (issue #3900) — the counts and warnings
     * of an unsaved selection without storing it.
     */
    suspend fun previewCardDavSyncScope(
        input: CardDavSyncScopeInput
    ): Result<CardDavSyncScopePreview> = executePost(
        "$CARDDAV_SYNC_SCOPE_PATH/preview",
        cardDavSyncScopeBody(input)
    ) { _, body ->
        moshi.adapter(CardDavSyncScopePreview::class.java).fromJson(body)
    }

    /**
     * PUT /api/v1/users/me/carddav-sync-scope (issue #3900) — replaces the scope and returns
     * what the server stored. The body keeps `default_circle_id: null` explicit.
     */
    suspend fun saveCardDavSyncScope(input: CardDavSyncScopeInput): Result<CardDavSyncScope> =
        executePut(
            "$PLACEHOLDER_ORIGIN$CARDDAV_SYNC_SCOPE_PATH",
            cardDavSyncScopeBody(input)
        ) { _, body ->
            moshi.adapter(CardDavSyncScope::class.java).fromJson(body)
        }

    /**
     * The save/preview body needs explicit nulls: absent and `default_circle_id: null` differ,
     * and Moshi omits nulls by default, so the adapter opts in for this body only.
     */
    private fun cardDavSyncScopeBody(input: CardDavSyncScopeInput): PreSerializedJson =
        PreSerializedJson(
            moshi.adapter(CardDavSyncScopeInput::class.java)
                .serializeNulls()
                .toJson(input)
        )

    /**
     * DELETE /api/v1/account (ADR 0020, issues #3898/#4028/#4051) — permanently
     * delete the signed-in account and all its data. Password accounts send
     * [currentPassword]; password-less (OIDC) accounts send the fresh
     * re-authentication [oidcReauthProof] and its PKCE [oidcReauthCodeVerifier]
     * instead (null fields are omitted from the body). A 409 with usable
     * promotion candidates becomes [ApiError.AccountDeletionRequiresPromotion],
     * so the caller can choose who becomes the new admin and retry with
     * promoteUserId.
     *
     * It is never resent automatically: [AccountDeletionRequestTag] stops
     * [RetryInterceptor], and a one-shot body stops OkHttp's own recovery.
     */
    suspend fun deleteAccount(
        currentPassword: String?,
        totpCode: String?,
        promoteUserId: Long?,
        oidcReauthProof: String? = null,
        oidcReauthCodeVerifier: String? = null,
        assertionJson: String? = null
    ): Result<Unit> {
        if (assertionJson != null && !isJsonObject(assertionJson)) {
            return Result.failure(ApiError.Parse(ASSERTION_NOT_OBJECT))
        }
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$ACCOUNT_PATH".toHttpUrl())
            .delete(
                OneShotBody(
                    DeleteAccountRequest(
                        currentPassword = currentPassword,
                        oidcReauthProof = oidcReauthProof,
                        oidcReauthCodeVerifier = oidcReauthCodeVerifier,
                        totpCode = totpCode,
                        promoteUserId = promoteUserId,
                        assertion = assertionJson
                    ).toJsonBody()
                )
            )
            .tag(AccountDeletionRequestTag::class.java, AccountDeletionRequestTag)
            .build()
        val result = execute(request) { _, _ -> Unit }
        val failure = result.exceptionOrNull()
        if (failure is ApiError.Client && failure.code == HTTP_CONFLICT) {
            val candidates = parseAccountDeletionCandidates(failure.details)
            if (candidates.isNotEmpty()) {
                return Result.failure(ApiError.AccountDeletionRequiresPromotion(candidates))
            }
        }
        return result
    }

    /**
     * A body OkHttp may send once. `retryOnConnectionFailure` otherwise resends a request on a new
     * connection when a reused one drops before the answer.
     */
    private class OneShotBody(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    /**
     * The 409 `error.details.candidates` list, filtered like web's
     * `parseDeletionCandidates`: every entry must be an object with a numeric
     * `id` and a string `username`. Empty means it was not a usable promotion
     * response, so the ordinary 409 error stays.
     */
    private fun parseAccountDeletionCandidates(
        details: Map<String, Any?>?
    ): List<UserDirectoryEntry> {
        val raw = details?.let { it["candidates"] } as? List<*> ?: return emptyList()
        return raw.mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull null
            val id = map["id"] as? Number ?: return@mapNotNull null
            val username = map["username"] as? String ?: return@mapNotNull null
            UserDirectoryEntry(id.toLong(), username)
        }
    }

    /**
     * PATCH /api/v1/users/hide-empty-fields (issue #1997) — the account-wide
     * hide-empty default. A per-contact override wins over it.
     */
    suspend fun updateHideEmptyFields(hideEmpty: Boolean): Result<HideEmptyFieldsResponse> =
        executePatch(
            "$PLACEHOLDER_ORIGIN$USERS_PATH/hide-empty-fields",
            HideEmptyFieldsInput(hideEmpty)
        ) { _, body ->
            moshi.adapter(HideEmptyFieldsResponse::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/users/change-password — the server bumps TokenVersion on
     * success, invalidating every JWT (including the caller's bearer token),
     * so the Android session must re-login afterwards. A wrong current
     * password is a 400 with the server's message, surfaced via [ApiError].
     */
    suspend fun changePassword(
        currentPassword: String,
        newPassword: String
    ): Result<MessageResponse> = executePost(
        "$USERS_PATH/change-password",
        ChangePasswordRequest(currentPassword, newPassword)
    ) { _, body ->
        moshi.adapter(MessageResponse::class.java).fromJson(body)
    }

    /** GET /api/v1/notifications/config — flat per-user notification config. */
    suspend fun getNotificationConfig(): Result<NotificationConfig> =
        executeGet("$PLACEHOLDER_ORIGIN$NOTIFICATIONS_CONFIG_PATH") { _, body ->
            moshi.adapter(NotificationConfig::class.java).fromJson(body)
        }

    /** PUT /api/v1/notifications/config — full config echo; the token is never returned. */
    suspend fun saveNotificationConfig(input: NotificationConfigInput): Result<NotificationConfig> =
        executePut("$PLACEHOLDER_ORIGIN$NOTIFICATIONS_CONFIG_PATH", input) { _, body ->
            moshi.adapter(NotificationConfig::class.java).fromJson(body)
        }

    /** GET /api/v1/notifications/health — the caller's per-channel delivery health (#3157). */
    suspend fun getNotificationHealth(): Result<NotificationHealth> =
        executeGet("$PLACEHOLDER_ORIGIN$NOTIFICATIONS_HEALTH_PATH") { _, body ->
            moshi.adapter(NotificationHealth::class.java).fromJson(body)
        }

    /** POST /api/v1/notifications/health/reenable — clear failure state and send a test. */
    suspend fun reenableNotificationChannel(
        request: NotificationReenableRequest
    ): Result<NotificationReenableResult> = executePost(
        "$NOTIFICATIONS_HEALTH_PATH/reenable",
        request
    ) { _, body ->
        moshi.adapter(NotificationReenableResult::class.java).fromJson(body)
    }

    /** POST /api/v1/notifications/config/test — diagnosed failures are HTTP 200 `{ok:false}`. */
    suspend fun testNotificationChannel(channel: String): Result<NotificationTestResult> =
        executePost(
            "$NOTIFICATIONS_CONFIG_PATH/test",
            NotificationTestChannelRequest(channel)
        ) { _, body ->
            moshi.adapter(NotificationTestResult::class.java).fromJson(body)
        }

    // M5 §5a (issue #152): mobile push device registrations — the Android FCM
    // client registers on login and deletes on logout. The backend endpoints
    // (M2) pre-date this client; the gap was the missing Android surface.

    /** POST /api/v1/notifications/devices — 201, the raw [DeviceRegistration] row. */
    suspend fun registerDevice(input: DeviceRegistrationInput): Result<DeviceRegistration> =
        executePost(NOTIFICATIONS_DEVICES_PATH, input) { _, body ->
            moshi.adapter(DeviceRegistration::class.java).fromJson(body)
        }

    /**
     * DELETE /api/v1/notifications/devices/:id — `{ message }`. [callTimeoutSeconds] bounds the
     * whole call, retries included (issue #4029: sign-out must not wait on a silent server).
     */
    suspend fun deleteDevice(id: Int, callTimeoutSeconds: Long? = null): Result<Unit> =
        executeDelete(
            "$PLACEHOLDER_ORIGIN$NOTIFICATIONS_DEVICES_PATH/$id",
            callTimeoutSeconds = callTimeoutSeconds
        )

    /** GET /api/v1/notifications/devices — `{ devices: [...] }`, unwrapped here. */
    suspend fun listDeviceRegistrations(): Result<List<DeviceRegistration>> =
        executeGet("$PLACEHOLDER_ORIGIN$NOTIFICATIONS_DEVICES_PATH") { _, body ->
            moshi.adapter(DeviceRegistrationsResponse::class.java).fromJson(body)?.devices
        }

    // Issue #866: active-session inventory. Issue #957 is the first Android
    // consumer — CurrentSessionRevoker finds this install's own row (the
    // `current` flag) and revokes it on logout, using the session's own
    // still-valid bearer.

    /** GET /api/v1/sessions — `{ sessions: [...] }`, unwrapped here. */
    suspend fun listSessions(callTimeoutSeconds: Long? = null): Result<List<SessionInfo>> =
        executeGet(
            "$PLACEHOLDER_ORIGIN$SESSIONS_PATH",
            callTimeoutSeconds = callTimeoutSeconds
        ) { _, body ->
            moshi.adapter(SessionsResponse::class.java).fromJson(body)?.sessions
        }

    /** DELETE /api/v1/sessions/:id — `{ message }`. */
    suspend fun revokeSession(id: String, callTimeoutSeconds: Long? = null): Result<Unit> =
        executeDelete(
            "$PLACEHOLDER_ORIGIN$SESSIONS_PATH/$id",
            callTimeoutSeconds = callTimeoutSeconds
        )

    /** DELETE /api/v1/sessions — revokes all sessions except this one, returning the count. */
    suspend fun revokeOtherSessions(): Result<Int> =
        executeDelete("$PLACEHOLDER_ORIGIN$SESSIONS_PATH") { _, body ->
            moshi.adapter(RevokeOtherSessionsResponse::class.java).fromJson(body)?.revoked
        }

    /** GET /api/v1/webhooks — `{ webhooks: [...] }`, unwrapped here. */
    suspend fun listWebhooks(): Result<List<Webhook>> =
        executeGet("$PLACEHOLDER_ORIGIN$WEBHOOKS_PATH") { _, body ->
            moshi.adapter(WebhooksResponse::class.java).fromJson(body)?.webhooks
        }

    /** POST /api/v1/webhooks — 201; the only response that carries the plaintext secret. */
    suspend fun createWebhook(input: WebhookInput): Result<WebhookCreateResponse> =
        executePost(WEBHOOKS_PATH, input, oneShot = true) { _, body ->
            moshi.adapter(WebhookCreateResponse::class.java).fromJson(body)
        }

    /** PUT /api/v1/webhooks/{id} — raw Webhook response (no secret). */
    suspend fun updateWebhook(id: Int, input: WebhookInput): Result<Webhook> =
        executePut("$PLACEHOLDER_ORIGIN$WEBHOOKS_PATH/$id", input) { _, body ->
            moshi.adapter(Webhook::class.java).fromJson(body)
        }

    /** DELETE /api/v1/webhooks/{id} — `{ message }`. */
    suspend fun deleteWebhook(id: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$WEBHOOKS_PATH/$id")

    /** POST /api/v1/webhooks/{id}/test — `{ delivery: {...} }`, unwrapped here. */
    suspend fun testWebhook(id: Int): Result<WebhookDelivery> =
        executePostEmpty("$WEBHOOKS_PATH/$id/test") { _, body ->
            moshi.adapter(WebhookTestResponse::class.java).fromJson(body)?.delivery
        }

    /** GET /api/v1/webhooks/{id}/deliveries — `{ deliveries: [...] }`, most recent 50, unwrapped here. */
    suspend fun getWebhookDeliveries(id: Int): Result<List<WebhookDelivery>> =
        executeGet("$PLACEHOLDER_ORIGIN$WEBHOOKS_PATH/$id/deliveries") { _, body ->
            moshi.adapter(WebhookDeliveriesResponse::class.java).fromJson(body)?.deliveries
        }

    // --- Issue #413 / #573: API token lifecycle (list/create/revoke/rotate). ---
    // The endpoints pre-date the Android client (backend/routes/routes.go); the
    // gap this closes is the missing Android surface, same as webhooks (M25).

    /** GET /api/v1/api-tokens — `{ tokens: [...] }`, unwrapped here. */
    suspend fun listApiTokens(): Result<List<ApiToken>> =
        executeGet("$PLACEHOLDER_ORIGIN$API_TOKENS_PATH") { _, body ->
            moshi.adapter(ApiTokensResponse::class.java).fromJson(body)?.tokens
        }

    /** GET /api/v1/mcp-calls — the caller's MCP call history, newest first (#3351). */
    suspend fun listMcpCalls(filters: McpCallFilters = McpCallFilters()): Result<McpCallList> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$MCP_CALLS_PATH".toHttpUrl().newBuilder()
        filters.tool.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("tool", it) }
        filters.result.takeIf { it.isNotBlank() }?.let {
            urlBuilder.addQueryParameter(
                "result",
                it
            )
        }
        filters.since.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("since", it) }
        filters.until.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("until", it) }
        filters.limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        filters.cursor.takeIf { it.isNotBlank() }?.let {
            urlBuilder.addQueryParameter(
                "cursor",
                it
            )
        }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(McpCallList::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/mcp-calls/{id} — one call with its masked params/response summaries. */
    suspend fun getMcpCall(id: Int): Result<McpCallDetail> =
        executeGet("$PLACEHOLDER_ORIGIN$MCP_CALLS_PATH/$id") { _, body ->
            moshi.adapter(McpCallDetail::class.java).fromJson(body)
        }

    /** POST /api/v1/api-tokens — 201; the only response that carries the plaintext token. */
    suspend fun createApiToken(input: ApiTokenInput): Result<ApiTokenCreateResponse> =
        executePost(API_TOKENS_PATH, input, oneShot = true) { _, body ->
            moshi.adapter(ApiTokenCreateResponse::class.java).fromJson(body)
        }

    /** DELETE /api/v1/api-tokens/{id} — `{ message }`. */
    suspend fun revokeApiToken(id: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$API_TOKENS_PATH/$id")

    /**
     * POST /api/v1/api-tokens/revoke-all — ends every one of the caller's
     * standing tokens at once (e.g. a lost device); `{ revoked: N }`.
     */
    suspend fun revokeAllApiTokens(): Result<RevokeAllApiTokensResponse> =
        executePostEmpty("$API_TOKENS_PATH/revoke-all") { _, body ->
            moshi.adapter(RevokeAllApiTokensResponse::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/api-tokens/{id}/rotate — 201; revokes the token and
     * reissues a new one with the same name/scope. Like create, the new
     * plaintext is shown exactly once.
     */
    suspend fun rotateApiToken(id: Int): Result<ApiTokenCreateResponse> =
        executePostEmpty("$API_TOKENS_PATH/$id/rotate", oneShot = true) { _, body ->
            moshi.adapter(ApiTokenCreateResponse::class.java).fromJson(body)
        }

    // --- Issue #390's Android follow-up (#628): calendar (CalDAV/iCal) and
    // contact (CardDAV) subscription sync-health surface. The endpoints
    // pre-date the Android client (backend/routes/routes.go); the gap this
    // closes is the missing Android surface, same as webhooks (M25).

    /** GET /api/v1/calendars — `{ calendars: [...] }`, unwrapped here. */
    suspend fun listCalendarSubscriptions(): Result<List<CalendarSubscription>> =
        executeGet("$PLACEHOLDER_ORIGIN$CALENDARS_PATH") { _, body ->
            moshi.adapter(CalendarSubscriptionsResponse::class.java).fromJson(body)?.calendars
        }

    /** POST /api/v1/calendars — 201; raw response, not wrapped. */
    suspend fun createCalendarSubscription(
        input: CalendarSubscriptionInput
    ): Result<CalendarSubscription> = executePost(
        CALENDARS_PATH,
        input,
        // Adding is not idempotent: OkHttp must not resend it on its own.
        oneShot = true
    ) { _, body ->
        moshi.adapter(CalendarSubscription::class.java).fromJson(body)
    }

    /** PUT /api/v1/calendars/{id} — raw updated subscription. */
    suspend fun updateCalendarSubscription(
        id: Int,
        input: CalendarSubscriptionInput
    ): Result<CalendarSubscription> =
        executePut("$PLACEHOLDER_ORIGIN$CALENDARS_PATH/$id", input) { _, body ->
            moshi.adapter(CalendarSubscription::class.java).fromJson(body)
        }

    /** DELETE /api/v1/calendars/{id} — `{ message }`. Imported activities are kept. */
    suspend fun deleteCalendarSubscription(id: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$CALENDARS_PATH/$id")

    /** POST /api/v1/calendars/{id}/sync — triggers an immediate sync (120 s). */
    suspend fun syncCalendarSubscription(id: Int): Result<CalendarSyncResult> = executePostEmpty(
        "$CALENDARS_PATH/$id/sync",
        readTimeoutSeconds = SUBSCRIPTION_SYNC_TIMEOUT_SECONDS,
        // A sync writes activities, so it is never sent twice either.
        oneShot = true
    ) { _, body ->
        moshi.adapter(CalendarSyncResult::class.java).fromJson(body)
    }

    /**
     * GET /api/v1/contact-subscriptions — `{ contact_subscriptions: [...] }`,
     * unwrapped here.
     */
    suspend fun listContactSubscriptions(): Result<List<ContactSubscription>> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACT_SUBSCRIPTIONS_PATH") { _, body ->
            moshi.adapter(
                ContactSubscriptionsResponse::class.java
            ).fromJson(body)?.contactSubscriptions
        }

    /** POST /api/v1/contact-subscriptions — 201; raw response, not wrapped. */
    suspend fun createContactSubscription(
        input: ContactSubscriptionInput
    ): Result<ContactSubscription> = executePost(
        CONTACT_SUBSCRIPTIONS_PATH,
        input,
        // Adding is not idempotent: OkHttp must not resend it on its own.
        oneShot = true
    ) { _, body ->
        moshi.adapter(ContactSubscription::class.java).fromJson(body)
    }

    /** PUT /api/v1/contact-subscriptions/{id} — raw updated subscription. */
    suspend fun updateContactSubscription(
        id: Int,
        input: ContactSubscriptionInput
    ): Result<ContactSubscription> =
        executePut("$PLACEHOLDER_ORIGIN$CONTACT_SUBSCRIPTIONS_PATH/$id", input) { _, body ->
            moshi.adapter(ContactSubscription::class.java).fromJson(body)
        }

    /** DELETE /api/v1/contact-subscriptions/{id} — `{ message }`. Imported contacts are kept. */
    suspend fun deleteContactSubscription(id: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$CONTACT_SUBSCRIPTIONS_PATH/$id")

    /** POST /api/v1/contact-subscriptions/{id}/sync — triggers an immediate sync (120 s). */
    suspend fun syncContactSubscription(id: Int): Result<ContactSyncResult> = executePostEmpty(
        "$CONTACT_SUBSCRIPTIONS_PATH/$id/sync",
        readTimeoutSeconds = SUBSCRIPTION_SYNC_TIMEOUT_SECONDS,
        // A sync can archive contacts, so it is never sent twice either.
        oneShot = true
    ) { _, body ->
        moshi.adapter(ContactSyncResult::class.java).fromJson(body)
    }

    // --- Issue #3902: private Atom feeds (ADR 0030). The plaintext subscription
    // address is returned once by create and rotate; it is a credential and is
    // never logged by this client (the debug HTTP logger stays at BASIC).

    /** GET /api/v1/feeds — `{ feeds: [...] }`, unwrapped here. */
    suspend fun listFeeds(): Result<List<Feed>> =
        executeGet("$PLACEHOLDER_ORIGIN$FEEDS_PATH") { _, body ->
            moshi.adapter(FeedsResponse::class.java).fromJson(body)?.feeds
        }

    /** POST /api/v1/feeds — 201; the only create response carries the one-time URL. */
    suspend fun createFeed(input: FeedInput): Result<FeedCreateResponse> =
        executePost(FEEDS_PATH, input, oneShot = true) { _, body ->
            moshi.adapter(FeedCreateResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/feeds/{id}/rotate — 201; revokes the old URL and returns the new one once. */
    suspend fun rotateFeed(id: String): Result<FeedCreateResponse> =
        executePostEmpty("$FEEDS_PATH/$id/rotate", oneShot = true) { _, body ->
            moshi.adapter(FeedCreateResponse::class.java).fromJson(body)
        }

    /** DELETE /api/v1/feeds/{id} — 204. A missing or already-revoked feed is 404. */
    suspend fun revokeFeed(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$FEEDS_PATH/$id")

    /** POST /api/v1/feeds/revoke-all — `{ revoked: N }`, unwrapped here. */
    suspend fun revokeAllFeeds(): Result<Int> =
        executePostEmpty("$FEEDS_PATH/revoke-all") { _, body ->
            moshi.adapter(RevokeAllFeedsResponse::class.java).fromJson(body)?.revoked
        }

    // --- Issue #722: fully biometric login — device grants. The exchange is
    // public and rate-limited like /login; create/revoke are authenticated.

    /** GET /api/v1/auth/device/grants — the enrolled devices on this account (no token). */
    suspend fun listDeviceGrants(): Result<List<DeviceGrant>> =
        executeGet("$PLACEHOLDER_ORIGIN$DEVICE_GRANTS_PATH") { _, body ->
            moshi.adapter(DeviceGrantsListResponse::class.java).fromJson(body)?.deviceGrants
        }

    /**
     * POST /api/v1/auth/device/grants — enroll this device; `token` is shown exactly once.
     * [currentPassword] re-authenticates (Settings), with [code] or [assertionJson] (a serialized
     * PublicKeyCredential, embedded as the body's `assertion` object) when a second factor is
     * enrolled; the post-login offer sends none and rides the server's single-use post-login
     * window. A malformed [assertionJson] is a [ApiError.Parse] without a request.
     */
    suspend fun createDeviceGrant(
        label: String?,
        currentPassword: String? = null,
        code: String? = null,
        assertionJson: String? = null
    ): Result<DeviceGrantCreateResponse> {
        if (assertionJson != null && !isJsonObject(assertionJson)) {
            return Result.failure(ApiError.Parse(ASSERTION_NOT_OBJECT))
        }
        return executePost(
            "$DEVICE_GRANTS_PATH",
            DeviceGrantCreateRequest(
                label = label,
                currentPassword = currentPassword,
                code = code,
                assertion = assertionJson
            ),
            oneShot = true
        ) { _, body ->
            moshi.adapter(DeviceGrantCreateResponse::class.java).fromJson(body)
        }
    }

    /**
     * POST /api/v1/auth/device/session — exchange possession of an unrevoked
     * device grant for a fresh session. Like [login], the new JWT arrives as
     * the `auth_token` Set-Cookie and is captured and returned here; the body
     * only carries language/date_format.
     */
    suspend fun exchangeDeviceSession(deviceToken: String): Result<String> = executePost(
        "$DEVICE_SESSION_PATH",
        DeviceGrantExchangeRequest(deviceToken = deviceToken)
    ) { response, _ ->
        extractCookie(response.headers("Set-Cookie"), AUTH_COOKIE)
    }

    /**
     * POST /api/v1/auth/device/grants/link — records that the session of [bearer] belongs to the
     * device holding [deviceToken] (issue #4049). Both the server ([origin]) and the session are
     * passed in, so a profile switch before the request leaves cannot send the grant elsewhere.
     * 404: unknown grant, or a server older than v1.10.0.
     */
    suspend fun linkDeviceGrant(deviceToken: String, origin: String, bearer: String): Result<Unit> {
        val body = moshi.adapter(DeviceGrantExchangeRequest::class.java)
            .toJson(DeviceGrantExchangeRequest(deviceToken = deviceToken))
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$DEVICE_GRANTS_PATH/link".toHttpUrl())
            .post(body.toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $bearer")
            .tag(PinnedOrigin::class.java, PinnedOrigin(origin))
            .build()
        return execute(request) { _, _ -> }
    }

    /** POST /api/v1/auth/device/grants/revoke-all — the lost-phone path; `{ revoked: N }`. */
    suspend fun revokeAllDeviceGrants(): Result<RevokeAllDeviceGrantsResponse> =
        executePostEmpty("$DEVICE_GRANTS_PATH/revoke-all") { _, body ->
            moshi.adapter(RevokeAllDeviceGrantsResponse::class.java).fromJson(body)
        }

    // --- Issue #965: Android OIDC native return. The callback delivers a
    // short-lived, PKCE-bound code through an interceptable custom scheme; the
    // app redeems it here with the verifier that never left the device.

    /**
     * POST /api/v1/auth/oidc/native/exchange — redeem the deep link's code for
     * a session JWT. Returns just the token; the caller fetches the profile and
     * persists the session like any other login.
     */
    suspend fun exchangeOidcNativeCode(code: String, codeVerifier: String): Result<String> =
        executePost(
            OIDC_NATIVE_EXCHANGE_PATH,
            OidcNativeExchangeRequest(code = code, codeVerifier = codeVerifier),
            oneShot = true
        ) { _, body ->
            moshi.adapter(OidcNativeExchangeResponse::class.java)
                .fromJson(body)?.token?.takeIf { it.isNotBlank() }
        }

    /**
     * POST /api/v1/account/reauth/oidc (issue #4028/#4051) — start a fresh
     * OIDC re-authentication for a password-less account. Authenticated; the
     * server's route is absent (404) when OIDC is not enabled. Returns the
     * provider authorization URL to open in the browser.
     */
    suspend fun startOidcReauth(
        state: String,
        codeChallenge: String
    ): Result<OidcReauthStartResponse> = executePost(
        OIDC_REAUTH_PATH,
        OidcReauthStartInput(
            client = "android",
            state = state,
            codeChallenge = codeChallenge,
            codeChallengeMethod = "S256"
        )
    ) { _, body ->
        moshi.adapter(OidcReauthStartResponse::class.java)
            .fromJson(body)?.takeIf { it.authorizationUrl.isNotBlank() }
    }

    /** DELETE /api/v1/auth/device/grants/{id} — revoke one enrolled device. */
    suspend fun revokeDeviceGrant(id: Long): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$DEVICE_GRANTS_PATH/$id")

    /** GET /api/v1/contacts (cursor-paginated list). */
    suspend fun listContacts(
        cursor: String? = null,
        limit: Int? = null,
        search: String? = null,
        includeArchived: Boolean? = null,
        // M23: filters by a circle NAME — the backend's `?circle=` matches
        // `circles.name` (contact_controller.go), matching web's filter value.
        circle: String? = null,
        // M26: the circle/tag-triage lookup — `?circle_legacy=` filters by a
        // legacy free-text circle string from the old flat `contacts.circles`
        // JSON column (CircleTagTriagePage's contact collection).
        circleLegacy: String? = null,
        // Issue #212: `?favorites=true` narrows to the caller's favorite
        // contacts only — the wire contract web #173 shipped.
        favorites: Boolean? = null,
        // T103/#3258: `?has_contact_info=true` narrows to contacts with at
        // least one non-empty email, phone or URL (web #1788 parity).
        hasContactInfo: Boolean? = null,
        // Issue #1762: the contact list's sort key ("updated_at" default,
        // "name", or "created_at") and direction. Omitted leaves the server
        // default.
        sort: String? = null,
        order: String? = null,
        vcardUids: List<String>? = null,
        // T17 change feed (issue #959): `?since=<opaque cursor>` returns every
        // row changed after the cursor — created, updated, AND soft-deleted
        // (`deleted:true` tombstones) — ordered forward and ignoring every
        // filter. This is the ONLY path that surfaces tombstones, so the offline
        // mirror's delete propagation depends on it. See `syncContacts`.
        since: String? = null
    ): Result<ContactsPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$CONTACTS_PATH".toHttpUrl().newBuilder()
        if (!vcardUids.isNullOrEmpty()) {
            // ?vcard_uid= (repeatable) short-circuits the backend's whole
            // search/sort/pagination path (contact_controller.go), so don't
            // send cursor/limit/search alongside it -- they'd be silently
            // ignored server-side, and sending them here would be misleading.
            vcardUids.forEach { urlBuilder.addQueryParameter("vcard_uid", it) }
            includeArchived?.let { urlBuilder.addQueryParameter("include_archived", it.toString()) }
        } else if (since != null) {
            // The change feed is sync state, not browsing: the backend ignores
            // search/circle/archive/favorites under ?since= (a feed must carry
            // every row), so send only since + limit rather than attaching
            // filters that would be silently dropped.
            urlBuilder.addQueryParameter("since", since)
            limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        } else {
            cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
            limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
            search?.let { urlBuilder.addQueryParameter("search", it) }
            includeArchived?.let { urlBuilder.addQueryParameter("include_archived", it.toString()) }
            circle?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("circle", it) }
            circleLegacy?.takeIf { it.isNotBlank() }?.let {
                urlBuilder.addQueryParameter(
                    "circle_legacy",
                    it
                )
            }
            favorites?.let { urlBuilder.addQueryParameter("favorites", it.toString()) }
            hasContactInfo?.let { urlBuilder.addQueryParameter("has_contact_info", it.toString()) }
            sort?.let { urlBuilder.addQueryParameter("sort", it) }
            order?.let { urlBuilder.addQueryParameter("order", it) }
        }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ContactsPage::class.java).fromJson(body)
        }
    }

    /**
     * Issue #3258 (web #3255): GET /api/v1/contacts/counts — the All /
     * Favorites / Has contact info totals for the current search/circle/
     * archive scope. Online-only: the caller treats failure as "no numbers".
     * Deliberately sends no include_sensitive flag, exactly like listContacts:
     * contact rows have no sensitivity tier, and the server applies the same
     * owner-view filter builder either way.
     */
    suspend fun getContactCounts(
        search: String? = null,
        circle: String? = null,
        includeArchived: Boolean? = null,
        archived: Boolean? = null
    ): Result<ContactCounts> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/counts".toHttpUrl().newBuilder()
        search?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("search", it) }
        circle?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("circle", it) }
        includeArchived?.let { urlBuilder.addQueryParameter("include_archived", it.toString()) }
        archived?.let { urlBuilder.addQueryParameter("archived", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ContactCounts::class.java).fromJson(body)
        }
    }

    /**
     * M26: GET /api/v1/contacts/circles?legacy=true — the distinct legacy
     * free-text circle strings still sitting in the old flat `contacts.circles`
     * JSON column, as a bare JSON array of strings. The circle/tag-triage tool
     * classifies each one.
     */
    suspend fun listLegacyCircles(): Result<List<String>> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/circles?legacy=true") { _, body ->
            moshi.adapter<List<String>>(
                com.squareup.moshi.Types.newParameterizedType(List::class.java, String::class.java)
            ).fromJson(body) ?: emptyList() // older servers send `null` for none (#2936)
        }

    /** GET /api/v1/contacts/{id} (full neutral Record/Card). */
    suspend fun getContact(id: Int): Result<ContactRecordResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$id") { _, body ->
            moshi.adapter(ContactRecordResponse::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/contacts/{id}/briefing — the N2 prep-view composite (M11):
     * everything the user wants to remember before seeing a person in one
     * response. N2's backend does all the assembly; this is a read. The six
     * collection blocks are normalized in [ContactBriefing] (absent/null/[]
     * all decode to an empty list), so the screen can dereference `.size`
     * unconditionally — the exact contract regression that crashed web's prep
     * view into its ErrorBoundary (`/CLAUDE.md` frontend trap #8).
     */
    suspend fun getBriefing(contactId: Int): Result<ContactBriefing> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/briefing") { _, body ->
            moshi.adapter(ContactBriefing::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/contacts/{id}/score — issue #383 (ADR-0023) relationship
     * health score: the 0-100 [ContactScoreResponse.score], its
     * moss/chanterelle/russula [ContactScoreResponse.band], and the five
     * weighted facets (recency/frequency/closeness/reach_out/last_updated)
     * with their plain-language reasons. Computed entirely server-side; this
     * is a pure read, never recomputed on-device.
     */
    suspend fun getContactScore(contactId: Int): Result<ContactScoreResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/score") { _, body ->
            moshi.adapter(ContactScoreResponse::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/dashboard — the M3 "today/overview" composite (M10): one
     * call replacing the four-request fan-out the dashboard used to fire
     * (`listUpcomingBirthdays`, `listUpcomingReminders`,
     * `listOverdueCadences`, plus a per-reminder contact lookup). The
     * backend embeds each reminder's contact display name (M3 design
     * decision 2), so no second fetch is needed. All four blocks are
     * normalized to `[]` server-side; see [DashboardResponse]'s doc comment.
     */
    suspend fun getDashboard(): Result<DashboardResponse> =
        executeGet(withViewerTimeZone("$PLACEHOLDER_ORIGIN$DASHBOARD_PATH")) { _, body ->
            moshi.adapter(DashboardResponse::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/reach-out-suggestions/{id}/dismiss — dismisses a pending
     * event-driven reach-out suggestion (issue #177) so it stops appearing on
     * the dashboard. Idempotent server-side; no body.
     */
    suspend fun dismissReachOutSuggestion(id: String): Result<MessageResponse> =
        executePostEmpty("$REACH_OUT_SUGGESTIONS_PATH/$id/dismiss") { _, body ->
            moshi.adapter(MessageResponse::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/search — cross-entity FTS across notes and activities (T87: folded into the
     * contact list rather than a dedicated search screen). `q`'s two-character gate is the
     * backend's own; callers should apply it too rather than firing a request destined to
     * return empty. The response's `contacts` group is deliberately unmodeled — see
     * [SearchResult]'s doc comment.
     */
    suspend fun search(
        q: String,
        limit: Int? = null,
        householdId: String? = null
    ): Result<SearchResult> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$SEARCH_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("q", q)
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        householdId?.let { urlBuilder.addQueryParameter("household_id", it) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(SearchResult::class.java).fromJson(body)
        }
    }

    /**
     * POST /api/v1/contacts. The create endpoint wraps its response as
     * `{ message, contact }` (ticket §2.6 asymmetry) — this method unwraps it
     * so callers receive the bare ContactRecordResponse.
     */
    suspend fun createContact(input: ContactRecordInput): Result<ContactRecordResponse> =
        // ADR 0043 echo suppression: a projected `ent-` ORG/ADR is never the contact's own value.
        executePost(CONTACTS_PATH, input.stripProjectedEntries()) { _, body ->
            moshi.adapter(CreateContactResponse::class.java).fromJson(body)?.contact
        }

    /** PUT /api/v1/contacts/{id} — returns the raw ContactRecordResponse (200). */
    suspend fun updateContact(
        id: Int,
        input: ContactRecordInput,
        ifMatchRevision: Int? = null
    ): Result<ContactRecordResponse> = executePut(
        "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$id",
        input.stripProjectedEntries(),
        ifMatchRevision
    ) { _, body ->
        moshi.adapter(ContactRecordResponse::class.java).fromJson(body)
    }

    // M24: top-level contact actions (delete/archive/unarchive/export). The
    // endpoints all pre-date the Android client (route table in
    // backend/routes/routes.go) — the gap this ticket closes is the missing
    // client surface, not the backend.

    /** DELETE /api/v1/contacts/{id} — soft-delete; the row stays for undo (T60/M16). */
    suspend fun deleteContact(id: Int, ifMatchRevision: Int? = null): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$id", ifMatchRevision)

    /** POST /api/v1/contacts/{id}/archive — archives the contact and retires its reminders. */
    suspend fun archiveContact(id: Int): Result<Unit> =
        executePostEmpty("$CONTACTS_PATH/$id/archive") { _, _ -> Unit }

    /** POST /api/v1/contacts/{id}/unarchive — restores an archived contact. */
    suspend fun unarchiveContact(id: Int): Result<Unit> =
        executePostEmpty("$CONTACTS_PATH/$id/unarchive") { _, _ -> Unit }

    // Issue #212 (web #173): the CRM-local favorite toggle. The endpoints
    // return the updated flat models.Contact; the Android client only needs
    // success/failure (the optimistic star flip is reconciled on error), so
    // the body is discarded — the same shape as archive/unarchive above.

    /** POST /api/v1/contacts/{id}/favorite — marks the contact as a favorite. */
    suspend fun favoriteContact(id: Int): Result<Unit> =
        executePostEmpty("$CONTACTS_PATH/$id/favorite") { _, _ -> Unit }

    /** POST /api/v1/contacts/{id}/unfavorite — clears the favorite flag. */
    suspend fun unfavoriteContact(id: Int): Result<Unit> =
        executePostEmpty("$CONTACTS_PATH/$id/unfavorite") { _, _ -> Unit }

    // Issue #1798 (ADR 0023 amendment): target closeness is set and cleared
    // through its own routes, like favorite. They are toggle-shaped actions
    // exempt from If-Match (`reasonToggle`), so neither sends the header.

    /** PUT /api/v1/contacts/{id}/target-closeness — sets the relationship goal tier. */
    suspend fun setTargetCloseness(id: Int, tier: String): Result<ContactTargetClosenessResponse> =
        executePut(
            "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$id/target-closeness",
            TargetClosenessInput(tier)
        ) { _, body ->
            moshi.adapter(ContactTargetClosenessResponse::class.java).fromJson(body)
        }

    /** DELETE /api/v1/contacts/{id}/target-closeness — clears the target (idempotent). */
    suspend fun clearTargetCloseness(id: Int): Result<ContactTargetClosenessResponse> =
        executeDelete("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$id/target-closeness") { _, body ->
            moshi.adapter(ContactTargetClosenessResponse::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/export/vcf?vcard_uid=… — exports a single contact as vCard
     * (4.0 default, 3.0 when [version] == 3), honoring the backend's default
     * field selection (all sections, private/secret sensitivity excluded).
     * Returns the raw file bytes; see `executeGetBytes`.
     */
    suspend fun exportContactVcf(vcardUid: String, version: Int? = null): Result<ByteArray> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$EXPORT_VCF_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("vcard_uid", vcardUid)
        if (version == 3) urlBuilder.addQueryParameter("version", "3")
        return executeGetBytes(urlBuilder.build().toString())
    }

    /**
     * GET /api/v1/contacts/{id}/export.md — one contact as a Markdown document (issue #3358,
     * part of #3154). Follows the single-contact vCard export's sensitivity pattern: private and
     * secret rows are excluded unless [includeSensitive] sets the same explicit
     * `include_sensitive=true` flag the bulk exports use. The body is returned verbatim; the
     * filename comes from the server's `Content-Disposition` (see
     * [parseContentDispositionFilename]). A foreign or missing contact is a 404 failure with no
     * document.
     */
    suspend fun exportContactMarkdown(
        id: Int,
        includeSensitive: Boolean = false
    ): Result<ContactMarkdownDocument> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$id/export.md".toHttpUrl().newBuilder()
        if (includeSensitive) urlBuilder.addQueryParameter("include_sensitive", "true")
        return executeGetBytesWithHeaders(urlBuilder.build().toString()).map { (bytes, headers) ->
            ContactMarkdownDocument(
                filename = parseContentDispositionFilename(headers["Content-Disposition"])
                    ?: ContactMarkdownDocument.FALLBACK_FILENAME,
                bytes = bytes
            )
        }
    }

    /**
     * GET /api/v1/export/vcf — every contact as one .vcf file (web's "Export
     * vCard" full-dataset action). Same endpoint as [exportContactVcf]; the
     * absence of `vcard_uid` widens it to the whole address book. With
     * [sections] null, honors the backend's default field selection (all
     * sections, private/secret sensitivity excluded) — issue #835 adds the T9
     * selective-export params: [sections] is comma-joined into a single
     * `sections` query param (the backend's `c.Query("sections")` reads only
     * the first occurrence of a repeated key, so this — not one `sections`
     * param per value — is the form that actually narrows the export), and
     * [includeSensitive] sets `include_sensitive=true`. Returns the raw file
     * bytes.
     */
    suspend fun exportAllContactsVcf(
        version: Int? = null,
        sections: List<String>? = null,
        includeSensitive: Boolean = false
    ): Result<ByteArray> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$EXPORT_VCF_PATH".toHttpUrl().newBuilder()
        if (version == 3) urlBuilder.addQueryParameter("version", "3")
        if (sections != null) urlBuilder.addQueryParameter("sections", sections.joinToString(","))
        if (includeSensitive) urlBuilder.addQueryParameter("include_sensitive", "true")
        return executeGetBytes(urlBuilder.build().toString())
    }

    /**
     * GET /api/v1/export — the full per-user backup as one CSV file with
     * section banner rows (CONTACTS/RELATIONSHIPS/ACTIVITIES/NOTES/
     * REMINDERS), formula-injection-neutralized. Returns the raw file bytes.
     */
    suspend fun exportDataCsv(): Result<ByteArray> =
        executeGetBytes("$PLACEHOLDER_ORIGIN$EXPORT_PATH")

    /**
     * GET /api/v1/export/jscontact — every contact as a JSContact (RFC 9553)
     * JSON array document. See [exportAllContactsVcf] for the [sections]/
     * [includeSensitive] param contract (issue #835). Returns the raw file
     * bytes.
     */
    suspend fun exportAllContactsJsContact(
        sections: List<String>? = null,
        includeSensitive: Boolean = false
    ): Result<ByteArray> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$EXPORT_JSCONTACT_PATH".toHttpUrl().newBuilder()
        if (sections != null) urlBuilder.addQueryParameter("sections", sections.joinToString(","))
        if (includeSensitive) urlBuilder.addQueryParameter("include_sensitive", "true")
        return executeGetBytes(urlBuilder.build().toString())
    }

    /**
     * GET /api/v1/export/preflight (DATA-02, issue #442; Android parity issue
     * #835) — what an export with the given params would lose, computed
     * without producing the file. [format] is one of `vcard4`/`vcard3`/
     * `jscontact` (see `PREFLIGHT_FORMAT` in web's api/export.ts).
     */
    suspend fun exportPreflight(
        format: String,
        sections: List<String>,
        includeSensitive: Boolean
    ): Result<ExportLossPreflightResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$EXPORT_PREFLIGHT_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("format", format)
        urlBuilder.addQueryParameter("sections", sections.joinToString(","))
        if (includeSensitive) urlBuilder.addQueryParameter("include_sensitive", "true")
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ExportLossPreflightResponse::class.java).fromJson(body)
        }
    }

    /**
     * GET /api/v1/audit/export — the caller's full audit trail as CSV (every
     * event, oldest first, unlike the capped interactive list). Returns the
     * raw file bytes.
     */
    suspend fun exportAuditLogCsv(): Result<ByteArray> =
        executeGetBytes("$PLACEHOLDER_ORIGIN$AUDIT_EXPORT_PATH")

    /**
     * POST /api/v1/contacts/{id}/profile_picture — a multipart upload with
     * form field `photo`, matching web's `uploadProfilePicture` and the
     * backend's `AddPhotoToContact`. The backend re-sniffs the image format
     * from the bytes (JPEG/PNG/HEIC), so [mimeType] is informational; the
     * server enforces the 10MB cap itself (400 on excess). [fileName] is
     * arbitrary (the server names the stored file itself) — "profile.jpg" is
     * only a fallback for providers that need one. The 200 body is the updated
     * flat Contact, which this caller ignores: the detail (including the fresh
     * `card.photoUri`/`photoThumbnail`) is refetched by the ViewModel.
     */
    suspend fun uploadContactPhoto(
        id: Int,
        bytes: ByteArray,
        mimeType: String = "image/jpeg"
    ): Result<Unit> = executeMultipartUpload(
        path = "$CONTACTS_PATH/$id/profile_picture",
        fieldName = "photo",
        fileName = "profile.jpg",
        mediaType = mimeType,
        fileBytes = bytes
    ) { _, _ -> Unit }

    // N7 contact attachments: the per-contact file/document feature whose
    // metadata rows are the ContactAttachment DTO (the bytes stay server-side
    // under a generated UUID name). Endpoints in backend/routes/routes.go.

    /** GET /api/v1/contacts/{id}/attachments — the contact's non-deleted attachments, newest first. */
    suspend fun listContactAttachments(contactId: Int): Result<AttachmentListResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/attachments") { _, body ->
            moshi.adapter(AttachmentListResponse::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/contacts/{id}/attachments — a multipart upload with form
     * field `file`, matching web's AttachmentsSection. The server stores the
     * bytes under its own UUID name and enforces the 25MB cap and the
     * SVG/HTML reject itself (400 on excess/forbidden type). [fileName] is
     * display-only; [mimeType] should reflect the picked file so the backend
     * can classify it.
     */
    suspend fun uploadContactAttachment(
        id: Int,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<Unit> = executeMultipartUpload(
        path = "$CONTACTS_PATH/$id/attachments",
        fieldName = "file",
        fileName = fileName,
        mediaType = mimeType,
        fileBytes = bytes
    ) { _, _ -> Unit }

    /** GET /api/v1/attachments/{id}/download — the raw attachment bytes. */
    suspend fun downloadAttachment(attachmentId: Int): Result<ByteArray> =
        executeGetBytes("$PLACEHOLDER_ORIGIN$ATTACHMENTS_PATH/$attachmentId/download")

    /** DELETE /api/v1/attachments/{id} — soft-deletes the attachment (T26 tombstone). */
    suspend fun deleteAttachment(attachmentId: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$ATTACHMENTS_PATH/$attachmentId")

    /**
     * GET /api/v1/field-definitions (T84). [includeRetired] adds `include_retired=true` (ADR 0046,
     * the Settings view); it is omitted otherwise, so an older server sees the request it always did.
     */
    suspend fun listFieldDefinitions(
        limit: Int? = null,
        includeRetired: Boolean = false
    ): Result<FieldDefinitionsResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$FIELD_DEFINITIONS_PATH".toHttpUrl().newBuilder()
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        if (includeRetired) urlBuilder.addQueryParameter("include_retired", "true")
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(FieldDefinitionsResponse::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/field-definitions/{id} (issue #830) — raw FieldDefinition; prefills the edit form. */
    suspend fun getFieldDefinition(id: String): Result<FieldDefinition> =
        executeGet("$PLACEHOLDER_ORIGIN$FIELD_DEFINITIONS_PATH/$id") { _, body ->
            moshi.adapter(FieldDefinition::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/field-definitions (issue #830) — wrapped `{ message, field_definition }`,
     * unwrapped here. 409 (ALREADY_EXISTS) on a duplicate (user, key) pair — see
     * field_definition_controller.go's CreateFieldDefinition — surfaces as-is via the normal
     * ApiError path, no special-casing needed.
     */
    suspend fun createFieldDefinition(input: FieldDefinitionInput): Result<FieldDefinition> =
        executePost(FIELD_DEFINITIONS_PATH, input) { _, body ->
            moshi.adapter(CreateFieldDefinitionResponse::class.java).fromJson(body)?.fieldDefinition
        }

    /**
     * PUT /api/v1/field-definitions/{id} (issue #830) — raw FieldDefinition response. [input]'s
     * key is accepted but silently ignored server-side (UpdateFieldDefinition's own doc comment);
     * the UI disables the key field when editing rather than relying on this.
     */
    suspend fun updateFieldDefinition(
        id: String,
        input: FieldDefinitionInput
    ): Result<FieldDefinition> =
        executePut("$PLACEHOLDER_ORIGIN$FIELD_DEFINITIONS_PATH/$id", input) { _, body ->
            moshi.adapter(FieldDefinition::class.java).fromJson(body)
        }

    /**
     * DELETE /api/v1/field-definitions/{id} — ADR 0046: this now RETIRES the definition; its values
     * are kept and the key stays reserved. [purgeFieldDefinition] is the destructive path.
     */
    suspend fun deleteFieldDefinition(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$FIELD_DEFINITIONS_PATH/$id")

    /** POST /api/v1/field-definitions/{id}/restore (ADR 0046) — wrapped `{ message, field_definition }`. */
    suspend fun restoreFieldDefinition(id: String): Result<FieldDefinition> =
        executePostEmpty("$FIELD_DEFINITIONS_PATH/$id/restore") { _, body ->
            moshi.adapter(CreateFieldDefinitionResponse::class.java).fromJson(body)?.fieldDefinition
        }

    /**
     * POST /api/v1/field-definitions/{id}/migrate/preview (ADR 0046 decision 2) — writes nothing;
     * unwraps `{ migration_preview }`. A missing envelope is a parse error, never an empty preview.
     */
    suspend fun previewFieldDefinitionMigration(
        id: String,
        input: FieldDefinitionMigrationInput
    ): Result<FieldDefinitionMigrationPreview> =
        executePost("$FIELD_DEFINITIONS_PATH/$id/migrate/preview", input) { _, body ->
            moshi.adapter(FieldDefinitionMigrationPreviewResponse::class.java).fromJson(body)
                ?.migrationPreview
        }

    /**
     * POST /api/v1/field-definitions/{id}/migrate (ADR 0046 decision 2) — creates the new
     * definition and writes the mapped values in one server transaction; the old definition is
     * untouched. Unwraps `{ migration }`.
     */
    suspend fun migrateFieldDefinitionValues(
        id: String,
        input: FieldDefinitionMigrationInput
    ): Result<FieldDefinitionMigrationResult> =
        executePost("$FIELD_DEFINITIONS_PATH/$id/migrate", input) { _, body ->
            moshi.adapter(FieldDefinitionMigrationResponse::class.java).fromJson(body)?.migration
        }

    /**
     * DELETE /api/v1/field-definitions/{id}/purge?confirm=<key> (ADR 0046) — permanently deletes a
     * RETIRED definition and all its values. [confirm] must equal the definition's key (a mismatch
     * is a 400, an active definition a 409). The key is URL-encoded by the query builder.
     */
    suspend fun purgeFieldDefinition(id: String, confirm: String): Result<Unit> {
        val url = "$PLACEHOLDER_ORIGIN$FIELD_DEFINITIONS_PATH/$id/purge".toHttpUrl().newBuilder()
            .addQueryParameter("confirm", confirm)
            .build()
            .toString()
        return executeDelete(url)
    }

    /**
     * PUT /api/v1/field-definitions/reorder (issue #1210) — persists the user's display order.
     * [order] must be the complete set of the caller's definition ids, duplicate-free; the backend
     * rejects anything else with a 400. The response is `{ field_definitions: [...] }` in the new
     * order, parsed by the same [FieldDefinitionsResponse] the list endpoint uses.
     */
    suspend fun reorderFieldDefinitions(order: List<String>): Result<FieldDefinitionsResponse> =
        executePut(
            "$PLACEHOLDER_ORIGIN$FIELD_DEFINITIONS_PATH/reorder",
            FieldDefinitionReorderInput(order)
        ) { _, body ->
            moshi.adapter(FieldDefinitionsResponse::class.java).fromJson(body)
        }

    /** GET /api/v1/contacts/{id}/field-values (T84). */
    suspend fun listContactFieldValues(contactId: Int): Result<ContactFieldValuesResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/field-values") { _, body ->
            moshi.adapter(ContactFieldValuesResponse::class.java).fromJson(body)
        }

    /**
     * PUT /api/v1/contacts/{id}/field-values (T84; UI caller added by issue #830) — full-replace;
     * see [ContactFieldValuesInput]'s doc comment. Called by ContactDetailViewModel.saveFieldValue,
     * which always resends the complete value set (a partial payload would delete every other
     * definition's value on this contact).
     */
    suspend fun replaceContactFieldValues(
        contactId: Int,
        input: ContactFieldValuesInput
    ): Result<ContactFieldValuesResponse> =
        executePut("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/field-values", input) { _, body ->
            moshi.adapter(ContactFieldValuesResponse::class.java).fromJson(body)
        }

    // --- Per-contact field visibility (issue #1997) ---

    /** GET /contacts/{id}/field-visibility — overrides plus the resolved rendering decision. */
    suspend fun getContactFieldVisibility(contactId: Int): Result<ContactFieldVisibility> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/field-visibility") { _, body ->
            moshi.adapter(ContactFieldVisibility::class.java).fromJson(body)
        }

    /** PUT /contacts/{id}/field-visibility — full replace of the override set. */
    suspend fun putContactFieldVisibility(
        contactId: Int,
        input: ContactFieldVisibilityInput
    ): Result<ContactFieldVisibility> = executePut(
        "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/field-visibility",
        input
    ) { _, body ->
        moshi.adapter(ContactFieldVisibility::class.java).fromJson(body)
    }

    /** DELETE /contacts/{id}/field-visibility — reset to the account defaults. */
    suspend fun resetContactFieldVisibility(contactId: Int): Result<ContactFieldVisibility> =
        executeDelete("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/field-visibility") { _, body ->
            moshi.adapter(ContactFieldVisibility::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/contacts/{id}/activities — add the contact to existing activities (issue
     * #2136). One request for 1-100 ids; the server reports `added` / `already_member` /
     * `not_found` per activity. Writes only the join table, never the activity itself.
     */
    suspend fun addContactToActivities(
        contactId: Int,
        activityIds: List<Int>
    ): Result<AddContactToActivitiesResponse> = executePost(
        "$CONTACTS_PATH/$contactId/activities",
        ContactActivitiesRequest(activityIds)
    ) { _, body ->
        moshi.adapter(AddContactToActivitiesResponse::class.java).fromJson(body)
    }

    /**
     * GET /api/v1/contacts/{id}/activities — a contact's activities (M19:
     * T17 cursor-paginated; [search]/[fromDate]/[toDate] filter server-side).
     */
    suspend fun listContactActivities(
        contactId: Int,
        cursor: String? = null,
        limit: Int? = null,
        search: String? = null,
        fromDate: String? = null,
        toDate: String? = null
    ): Result<ContactActivitiesResponse> {
        val urlBuilder =
            "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/activities".toHttpUrl().newBuilder()
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        search?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("search", it) }
        fromDate?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("fromDate", it) }
        toDate?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("toDate", it) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ContactActivitiesResponse::class.java).fromJson(body)
        }
    }

    /** DELETE /api/v1/activities/{id} — soft-deletes an activity (M19). */
    suspend fun deleteActivity(id: Int, ifMatchRevision: Int? = null): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$ACTIVITIES_PATH/$id", ifMatchRevision)

    /**
     * POST /api/v1/activities — wrapped `{ message, activity }`, unwrapped here.
     *
     * ANDROID-02 (issue #479): the outbox sync passes the row's [idempotencyKey] so a retry
     * after an ambiguous failure (server committed, response lost) replays the stored response
     * instead of creating a second Activity — see CON-04/ADR-0010. Other callers omit it and
     * get a plain, non-idempotent create.
     */
    suspend fun createActivity(
        input: ActivityInput,
        idempotencyKey: String? = null
    ): Result<Activity> =
        executePost(ACTIVITIES_PATH, input, idempotencyKey = idempotencyKey) { _, body ->
            moshi.adapter(CreateActivityResponse::class.java).fromJson(body)?.activity
        }

    /**
     * Sends a create stored by the offline queue (ADR 0052) and reports what is known about the
     * result. [bodyJson] goes out as stored: the server fingerprints the bytes and refuses a key
     * reused with different ones. Redirects are not followed, so a sign-in page elsewhere is not
     * read as an answer. Failures are outcomes, never exceptions.
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    suspend fun sendQueuedCreate(
        kind: QueuedCreateKind,
        path: String,
        bodyJson: String,
        idempotencyKey: String
    ): QueuedCreateOutcome = withContext(Dispatchers.IO) {
        val listener = TransmissionListener()
        try {
            val request = Request.Builder()
                .url("$PLACEHOLDER_ORIGIN$path".toHttpUrl())
                .post(bodyJson.toByteArray(Charsets.UTF_8).toRequestBody(jsonMediaType))
                .addHeader(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                .build()
            val callClient = okHttpClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .callTimeout(queuedCreateTimeoutMillis, TimeUnit.MILLISECONDS)
                .eventListener(listener)
                .build()
            callClient.newCall(request).execute().use { response ->
                // A body cut off mid-way reads as empty, so the status still counts.
                val body = runCatching { response.body.string() }.getOrDefault("")
                moshi.queuedCreateOutcome(kind, response.code, body, ::parseError)
            }
        } catch (e: Exception) {
            if (listener.transmitted) {
                QueuedCreateOutcome.Uncertain(serverError = false)
            } else {
                QueuedCreateOutcome.NotTransmitted
            }
        }
    }

    /** PUT /api/v1/activities/{id} — raw Activity response. */
    suspend fun updateActivity(
        id: Int,
        input: ActivityInput,
        ifMatchRevision: Int? = null
    ): Result<Activity> =
        executePut("$PLACEHOLDER_ORIGIN$ACTIVITIES_PATH/$id", input, ifMatchRevision) { _, body ->
            moshi.adapter(Activity::class.java).fromJson(body)
        }

    /** GET /api/v1/activities/{id} — a single activity (with participants). */
    suspend fun getActivity(id: Int): Result<Activity> =
        executeGet("$PLACEHOLDER_ORIGIN$ACTIVITIES_PATH/$id") { _, body ->
            moshi.adapter(Activity::class.java).fromJson(body)
        }

    // --- Activity images (ADR 0040 slice a, issue #1994) ---

    /** GET /api/v1/activities/{id}/images — the activity's live images, newest first. */
    suspend fun listActivityImages(activityId: Int): Result<ActivityImagesResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$ACTIVITIES_PATH/$activityId/images") { _, body ->
            moshi.adapter(ActivityImagesResponse::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/activities/{id}/images — multipart `file`. The server sniffs and
     * re-encodes the bytes, so [mimeType]/[fileName] are informational only.
     */
    suspend fun uploadActivityImage(
        activityId: Int,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<ActivityImage> = executeMultipartUpload(
        path = "$ACTIVITIES_PATH/$activityId/images",
        fieldName = "file",
        fileName = fileName,
        mediaType = mimeType,
        fileBytes = bytes
    ) { _, body ->
        moshi.adapter(UploadActivityImageResponse::class.java).fromJson(body)?.image
    }

    /** DELETE /api/v1/activities/{id}/images/{imageId} — soft-deletes the image. */
    suspend fun deleteActivityImage(activityId: Int, imageId: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$ACTIVITIES_PATH/$activityId/images/$imageId")

    /** PATCH /api/v1/activities/{id}/images/{imageId} with only `sensitivity` (#2369). */
    suspend fun patchActivityImageSensitivity(
        activityId: Int,
        imageId: Int,
        sensitivity: String
    ): Result<ActivityImage> {
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$ACTIVITIES_PATH/$activityId/images/$imageId".toHttpUrl())
            .patch("""{"sensitivity":"$sensitivity"}""".toRequestBody(jsonMediaType))
            .build()
        return execute(request) { _, body ->
            moshi.adapter(UploadActivityImageResponse::class.java).fromJson(body)?.image
        }
    }

    /** GET the stored full variant bytes; [path] is the server's ready-made relative URL. */
    suspend fun downloadActivityImage(path: String): Result<ByteArray> =
        executeGetBytes("$PLACEHOLDER_ORIGIN$path")

    /** GET the stored thumbnail bytes; [path] is the server's ready-made relative URL. */
    suspend fun downloadActivityImageThumbnail(path: String): Result<ByteArray> =
        executeGetBytes("$PLACEHOLDER_ORIGIN$path")

    /**
     * GET /api/v1/activities (cursor-paginated, all activities). [includeContacts] appends
     * `?include=contacts` — matches `GetActivities`' `c.DefaultQuery("include", "")` check —
     * so the M9 Activities inbox can show each activity's participants. [sortByDate] appends
     * `sort=date` (issue #2360): the activity's own date, newest first, instead of the default
     * last-modified sync order, so editing an old activity does not move it to the top.
     */
    suspend fun listActivities(
        cursor: String? = null,
        limit: Int? = null,
        includeContacts: Boolean = false,
        search: String? = null,
        sortByDate: Boolean = false
    ): Result<ActivitiesPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$ACTIVITIES_PATH".toHttpUrl().newBuilder()
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        if (includeContacts) urlBuilder.addQueryParameter("include", "contacts")
        search?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("search", it) }
        if (sortByDate) urlBuilder.addQueryParameter("sort", "date")
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ActivitiesPage::class.java).fromJson(body)
        }
    }

    // --- Note images (ADR 0040 slice b, issue #2004) ---

    suspend fun listNoteImages(noteId: Int): Result<NoteImagesResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$NOTES_PATH/$noteId/images") { _, body ->
            moshi.adapter(NoteImagesResponse::class.java).fromJson(body)
        }

    suspend fun uploadNoteImage(
        noteId: Int,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<NoteImage> = executeMultipartUpload(
        path = "$NOTES_PATH/$noteId/images",
        fieldName = "file",
        fileName = fileName,
        mediaType = mimeType,
        fileBytes = bytes
    ) { _, body ->
        moshi.adapter(UploadNoteImageResponse::class.java).fromJson(body)?.image
    }

    /** PATCH /api/v1/notes/{id}/images/{imageId} with only `sensitivity` (#2369). */
    suspend fun patchNoteImageSensitivity(
        noteId: Int,
        imageId: Int,
        sensitivity: String
    ): Result<NoteImage> {
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$NOTES_PATH/$noteId/images/$imageId".toHttpUrl())
            .patch("""{"sensitivity":"$sensitivity"}""".toRequestBody(jsonMediaType))
            .build()
        return execute(request) { _, body ->
            moshi.adapter(UploadNoteImageResponse::class.java).fromJson(body)?.image
        }
    }

    suspend fun deleteNoteImage(noteId: Int, imageId: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$NOTES_PATH/$noteId/images/$imageId")

    suspend fun downloadNoteImage(path: String): Result<ByteArray> =
        executeGetBytes("$PLACEHOLDER_ORIGIN$path")

    // --- Contact gallery images (ADR 0040 slice c, issue #2004) ---

    suspend fun listContactImages(contactId: Int): Result<ContactImagesResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/images") { _, body ->
            moshi.adapter(ContactImagesResponse::class.java).fromJson(body)
        }

    suspend fun uploadContactImage(
        contactId: Int,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<ContactImage> = executeMultipartUpload(
        path = "$CONTACTS_PATH/$contactId/images",
        fieldName = "file",
        fileName = fileName,
        mediaType = mimeType,
        fileBytes = bytes
    ) { _, body ->
        moshi.adapter(UploadContactImageResponse::class.java).fromJson(body)?.image
    }

    suspend fun deleteContactImage(contactId: Int, imageId: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/images/$imageId")

    suspend fun downloadContactImage(path: String): Result<ByteArray> =
        executeGetBytes("$PLACEHOLDER_ORIGIN$path")

    /** GET /contacts/{id}/photos — the Photos tab: own, note and activity images with source labels. */
    suspend fun listContactPhotos(contactId: Int): Result<ContactPhotosResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/photos") { _, body ->
            moshi.adapter(ContactPhotosResponse::class.java).fromJson(body)
        }

    /** PUT /contacts/{id}/main-image — choose the main image; the server derives the avatar. */
    suspend fun setContactMainImage(
        contactId: Int,
        imageId: Int,
        ifMatchRevision: Int? = null
    ): Result<MainImageResponse> = executePut(
        "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/main-image",
        SetMainImageRequest(imageId),
        ifMatchRevision
    ) { _, body ->
        moshi.adapter(MainImageResponse::class.java).fromJson(body)
    }

    /** DELETE /contacts/{id}/main-image — clear the pointer and the derived avatar. */
    suspend fun clearContactMainImage(
        contactId: Int,
        ifMatchRevision: Int? = null
    ): Result<MainImageResponse> = executeDelete(
        "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/main-image",
        ifMatchRevision
    ) { _, body ->
        moshi.adapter(MainImageResponse::class.java).fromJson(body)
    }

    /**
     * PATCH /contacts/{id}/images/{imageId} with only `crop`. A null [crop] sends an explicit
     * `"crop":null`, which clears the stored crop (an absent key would leave it unchanged).
     */
    suspend fun patchContactImageCrop(
        contactId: Int,
        imageId: Int,
        crop: ImageCrop?
    ): Result<ContactImage> {
        val cropJson = if (crop == null) {
            "null"
        } else {
            moshi.adapter(ImageCrop::class.java).toJson(crop)
        }
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/images/$imageId".toHttpUrl())
            .patch("""{"crop":$cropJson}""".toRequestBody(jsonMediaType))
            .build()
        return execute(request) { _, body ->
            moshi.adapter(UploadContactImageResponse::class.java).fromJson(body)?.image
        }
    }

    /**
     * PATCH /contacts/{id}/images/{imageId} with only `sensitivity` (an absent `crop` key
     * leaves the stored crop alone). The server clears the main image when it is raised
     * above `normal`.
     */
    suspend fun patchContactImageSensitivity(
        contactId: Int,
        imageId: Int,
        sensitivity: String
    ): Result<ContactImage> {
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/images/$imageId".toHttpUrl())
            .patch("""{"sensitivity":"$sensitivity"}""".toRequestBody(jsonMediaType))
            .build()
        return execute(request) { _, body ->
            moshi.adapter(UploadContactImageResponse::class.java).fromJson(body)?.image
        }
    }

    /** POST /contacts/{id}/images/adopt — copy a note/activity image into the contact gallery. */
    suspend fun adoptContactImage(
        contactId: Int,
        sourceKind: String,
        sourceId: Int,
        imageId: Int
    ): Result<ContactImage> = executePost(
        "$CONTACTS_PATH/$contactId/images/adopt",
        AdoptContactImageRequest(sourceKind, sourceId, imageId)
    ) { _, body ->
        moshi.adapter(UploadContactImageResponse::class.java).fromJson(body)?.image
    }

    /**
     * GET /api/v1/notes — the Notes drawer entry, cursor-paginated. With no [scope] the server
     * returns the N4 unfiled-notes inbox; `scope=all` lists every note (issue #2224, additive from
     * #2223) and [includeContacts] fills each note's nested `contact` (the caller's own contacts).
     * [sort] is `date` for the note's own date, newest first (issue #2744); the cursor it returns
     * is specific to that sort, so a caller must send the same [sort] on every page of a list. An
     * older server ignores the parameter.
     */
    suspend fun listNotes(
        cursor: String? = null,
        limit: Int? = null,
        scope: String? = null,
        includeContacts: Boolean = false,
        sort: String? = null
    ): Result<NotesPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$NOTES_PATH".toHttpUrl().newBuilder()
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        scope?.let { urlBuilder.addQueryParameter("scope", it) }
        if (includeContacts) urlBuilder.addQueryParameter("include", "contacts")
        sort?.let { urlBuilder.addQueryParameter("sort", it) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(NotesPage::class.java).fromJson(body)
        }
    }

    /**
     * GET /api/v1/contacts/{id}/notes — a contact's notes (M19: T17
     * cursor-paginated; [search]/[fromDate]/[toDate] filter server-side). [sort] is `date` for the
     * note's own date, newest first (issue #2797, backend #2813); the cursor it returns is specific
     * to that sort, so a caller must send the same [sort] on every page of a list. An older server
     * ignores the parameter and keeps the last-edited order.
     */
    suspend fun listContactNotes(
        contactId: Int,
        cursor: String? = null,
        limit: Int? = null,
        search: String? = null,
        fromDate: String? = null,
        toDate: String? = null,
        sort: String? = null
    ): Result<ContactNotesResponse> {
        val urlBuilder =
            "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/notes".toHttpUrl().newBuilder()
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        search?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("search", it) }
        fromDate?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("fromDate", it) }
        toDate?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("toDate", it) }
        sort?.let { urlBuilder.addQueryParameter("sort", it) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ContactNotesResponse::class.java).fromJson(body)
        }
    }

    /** DELETE /api/v1/notes/{id} — soft-deletes a note (M19). */
    suspend fun deleteNote(id: Int, ifMatchRevision: Int? = null): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$NOTES_PATH/$id", ifMatchRevision)

    /** POST /api/v1/contacts/{id}/notes — wrapped `{ message, note }`, unwrapped here. */
    suspend fun createNote(
        contactId: Int,
        input: NoteInput,
        idempotencyKey: String? = null
    ): Result<Note> = executePost(
        "$CONTACTS_PATH/$contactId/notes",
        input,
        idempotencyKey = idempotencyKey
    ) { _, body ->
        moshi.adapter(CreateNoteResponse::class.java).fromJson(body)?.note
    }

    /** POST /api/v1/notes — create an unassigned note (contact_id honored, unlike the nested route). */
    suspend fun createUnassignedNote(
        input: NoteInput,
        idempotencyKey: String? = null
    ): Result<Note> = executePost(NOTES_PATH, input, idempotencyKey = idempotencyKey) { _, body ->
        moshi.adapter(CreateNoteResponse::class.java).fromJson(body)?.note
    }

    /** PUT /api/v1/notes/{id} — wrapped `{ message, note }`, unwrapped here. */
    suspend fun updateNote(id: Int, input: NoteInput, ifMatchRevision: Int? = null): Result<Note> =
        executePut("$PLACEHOLDER_ORIGIN$NOTES_PATH/$id", input, ifMatchRevision) { _, body ->
            moshi.adapter(CreateNoteResponse::class.java).fromJson(body)?.note
        }

    /** GET /api/v1/notes/{id} — a single note. */
    suspend fun getNote(id: Int): Result<Note> =
        executeGet("$PLACEHOLDER_ORIGIN$NOTES_PATH/$id") { _, body ->
            moshi.adapter(Note::class.java).fromJson(body)
        }

    /** GET /api/v1/contacts/{id}/reminders — a contact's reminders. */
    suspend fun listContactReminders(contactId: Int): Result<ContactRemindersResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/reminders") { _, body ->
            moshi.adapter(ContactRemindersResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/contacts/{id}/reminders — wrapped `{ message, reminder }`, unwrapped here. */
    suspend fun createReminder(contactId: Int, reminder: Reminder): Result<Reminder> =
        executePost("$CONTACTS_PATH/$contactId/reminders", reminder) { _, body ->
            moshi.adapter(CreateReminderResponse::class.java).fromJson(body)?.reminder
        }

    /** PUT /api/v1/reminders/{id} — wrapped `{ message, reminder }`, unwrapped here. */
    suspend fun updateReminder(
        id: Int,
        reminder: Reminder,
        ifMatchRevision: Int? = null
    ): Result<Reminder> =
        // The revision rides in If-Match, never the body (a request body is not the precondition).
        executePut(
            "$PLACEHOLDER_ORIGIN$REMINDERS_PATH/$id",
            reminder.copy(revision = null),
            ifMatchRevision
        ) { _, body ->
            moshi.adapter(CreateReminderResponse::class.java).fromJson(body)?.reminder
        }

    /**
     * POST /api/v1/reminders/{id}/complete — completes a reminder (no body).
     * [skip] is the M10 skip path: `?skip=true` reschedules recurring
     * reminders without recording completion in the timeline (the web
     * confirms before calling it — match that at the call site).
     */
    suspend fun completeReminder(id: Int, skip: Boolean = false): Result<ReminderCompleteResponse> {
        val path = if (skip) "$REMINDERS_PATH/$id/complete?skip=true" else "$REMINDERS_PATH/$id/complete"
        return executePostEmpty(path) { _, body ->
            moshi.adapter(ReminderCompleteResponse::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/reminders — all reminders for the user. */
    suspend fun listReminders(): Result<ContactRemindersResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$REMINDERS_PATH") { _, body ->
            moshi.adapter(ContactRemindersResponse::class.java).fromJson(body)
        }

    /** GET /api/v1/reminders/upcoming?tz= — reminders due within ~7 days from the device's today. */
    suspend fun listUpcomingReminders(): Result<ContactRemindersResponse> =
        executeGet(withViewerTimeZone("$PLACEHOLDER_ORIGIN$REMINDERS_PATH/upcoming")) { _, body ->
            moshi.adapter(ContactRemindersResponse::class.java).fromJson(body)
        }

    /** GET /api/v1/reminders/{id} — a single reminder. */
    suspend fun getReminder(id: Int): Result<Reminder> =
        executeGet("$PLACEHOLDER_ORIGIN$REMINDERS_PATH/$id") { _, body ->
            moshi.adapter(Reminder::class.java).fromJson(body)
        }

    /** DELETE /api/v1/reminders/{id} — delete a reminder. */
    suspend fun deleteReminder(id: Int, ifMatchRevision: Int? = null): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$REMINDERS_PATH/$id", ifMatchRevision)

    /** GET /api/v1/contacts/{id}/reminder-completions — a contact's completion timeline. */
    suspend fun listContactReminderCompletions(contactId: Int): Result<CompletionsResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/reminder-completions") { _, body ->
            moshi.adapter(CompletionsResponse::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/contacts/{id}/timeline — issue #1401 (web T78 parity): a cursor page of the
     * contact's merged timeline across the six event types. [types] (a subset of
     * [TimelineTypes.ALL]) is sent comma-joined only when it is a proper, non-empty subset —
     * empty or all six is the same query as no filter; [bucket] is sent unless it is null/`all`;
     * [cursor] is the previous page's `next_cursor`. Events whose `type` this client doesn't
     * know are skipped (forward compatibility), never a parse failure.
     */
    suspend fun getContactTimeline(
        contactId: Int,
        types: Collection<String> = emptyList(),
        bucket: String? = null,
        cursor: String? = null,
        limit: Int = 25
    ): Result<ContactTimelinePage> {
        val urlBuilder =
            "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/timeline".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("limit", limit.toString())
        val selectedTypes = TimelineTypes.ALL.filter { it in types }
        if (selectedTypes.isNotEmpty() && selectedTypes.size < TimelineTypes.ALL.size) {
            urlBuilder.addQueryParameter("type", selectedTypes.joinToString(","))
        }
        if (!bucket.isNullOrEmpty() && bucket != TimelineBuckets.ALL) {
            urlBuilder.addQueryParameter("bucket", bucket)
        }
        if (!cursor.isNullOrEmpty()) {
            urlBuilder.addQueryParameter("cursor", cursor)
        }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(TimelineWirePage::class.java).fromJson(body)?.let(::decodeTimelinePage)
        }
    }

    private fun decodeTimelinePage(wire: TimelineWirePage): ContactTimelinePage {
        fun <T : Any> entity(item: TimelineWireItem, cls: Class<T>): T? =
            item.data?.let { moshi.adapter(cls).fromJsonValue(it) }
        val events = wire.items.orEmpty().mapNotNull { item ->
            val base = TimelineEvent(item.type, item.id, item.date)
            when (item.type) {
                TimelineTypes.NOTE -> base.copy(note = entity(item, Note::class.java))

                TimelineTypes.ACTIVITY -> base.copy(activity = entity(item, Activity::class.java))

                TimelineTypes.COMPLETION -> base.copy(
                    completion = entity(item, ReminderCompletion::class.java)
                )

                TimelineTypes.LIFE_EVENT -> base.copy(
                    lifeEvent = entity(item, LifeEvent::class.java)
                )

                TimelineTypes.EXTERNAL_ACTIVITY ->
                    base.copy(externalActivity = entity(item, ExternalActivity::class.java))

                TimelineTypes.GIFT -> base.copy(gift = entity(item, Gift::class.java))

                else -> null
            }
        }
        return ContactTimelinePage(events, wire.nextCursor?.ifEmpty { null }, wire.limit)
    }

    /** DELETE /api/v1/reminder-completions/{id} — remove a completion (undo). */
    suspend fun deleteReminderCompletion(id: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$REMINDER_COMPLETIONS_PATH/$id")

    /** GET /api/v1/contacts/birthdays?tz= — upcoming birthdays from the device's today. */
    suspend fun listUpcomingBirthdays(): Result<BirthdaysResponse> =
        executeGet(withViewerTimeZone("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/birthdays")) { _, body ->
            moshi.adapter(BirthdaysResponse::class.java).fromJson(body)
        }

    /** GET /api/v1/cadence-policies/overdue — overdue cadences. */
    suspend fun listOverdueCadences(): Result<OverdueCadencesResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CADENCE_POLICIES_PATH/overdue") { _, body ->
            moshi.adapter(OverdueCadencesResponse::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/cadence-policies?entity_id=… — a contact's policies
     * (0 or 1, server-enforced). `entity_id` is the Contact.VCardUID.
     */
    suspend fun listCadencePolicies(entityId: String): Result<CadencePoliciesResponse> {
        val url = "$PLACEHOLDER_ORIGIN$CADENCE_POLICIES_PATH".toHttpUrl().newBuilder()
            .addQueryParameter("entity_id", entityId)
            .build()
        return executeGet(url.toString()) { _, body ->
            moshi.adapter(CadencePoliciesResponse::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/cadence-policies/{id} — raw (unwrapped) policy with health. */
    suspend fun getCadencePolicy(id: String): Result<CadencePolicy> =
        executeGet("$PLACEHOLDER_ORIGIN$CADENCE_POLICIES_PATH/$id") { _, body ->
            moshi.adapter(CadencePolicy::class.java).fromJson(body)
        }

    /** POST /api/v1/cadence-policies — wrapped `{ cadence_policy }`, unwrapped here. */
    suspend fun createCadencePolicy(input: CadencePolicyInput): Result<CadencePolicy> =
        executePost(CADENCE_POLICIES_PATH, input) { _, body ->
            moshi.adapter(CreateCadencePolicyResponse::class.java).fromJson(body)?.cadencePolicy
        }

    /**
     * PUT /api/v1/cadence-policies/{id} — raw (unwrapped) updated policy,
     * unlike create's wrapped response (deliberate backend asymmetry).
     */
    suspend fun updateCadencePolicy(id: String, input: CadencePolicyInput): Result<CadencePolicy> =
        executePut("$PLACEHOLDER_ORIGIN$CADENCE_POLICIES_PATH/$id", input) { _, body ->
            moshi.adapter(CadencePolicy::class.java).fromJson(body)
        }

    /** DELETE /api/v1/cadence-policies/{id} — `{ message }`. */
    suspend fun deleteCadencePolicy(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$CADENCE_POLICIES_PATH/$id")

    // --- Link field types (issue #3870) ---

    /** GET /api/v1/link-field-types — `{ link_field_types: [...] }` (defaults seed server-side). */
    suspend fun listLinkFieldTypes(): Result<LinkFieldTypesResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$LINK_FIELD_TYPES_PATH") { _, body ->
            moshi.adapter(LinkFieldTypesResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/link-field-types — wrapped `{ link_field_type }`, unwrapped here. */
    suspend fun createLinkFieldType(input: LinkFieldTypeInput): Result<LinkFieldType> =
        executePost(LINK_FIELD_TYPES_PATH, input) { _, body ->
            moshi.adapter(CreateLinkFieldTypeResponse::class.java).fromJson(body)?.linkFieldType
        }

    /** PUT /api/v1/link-field-types/{id} — full replace; raw (unwrapped) type response. */
    suspend fun updateLinkFieldType(id: String, input: LinkFieldTypeInput): Result<LinkFieldType> =
        executePut("$PLACEHOLDER_ORIGIN$LINK_FIELD_TYPES_PATH/$id", input) { _, body ->
            moshi.adapter(LinkFieldType::class.java).fromJson(body)
        }

    /** DELETE /api/v1/link-field-types/{id} — `{ message }`. */
    suspend fun deleteLinkFieldType(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$LINK_FIELD_TYPES_PATH/$id")

    /**
     * PUT /api/v1/link-field-types/reorder — [order] must be every one of the user's type ids
     * exactly once; the server rejects an incomplete, duplicate or foreign set. Returns
     * `{ link_field_types: [...] }` in the new order.
     */
    suspend fun reorderLinkFieldTypes(order: List<String>): Result<LinkFieldTypesResponse> =
        executePut(
            "$PLACEHOLDER_ORIGIN$LINK_FIELD_TYPES_PATH/reorder",
            LinkFieldTypeReorderInput(order)
        ) { _, body ->
            moshi.adapter(LinkFieldTypesResponse::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/data-decay-policies/overdue — contacts whose info is due
     * for re-verification (issue #352). Android v1 scope is view + confirm
     * only (this call, plus [verifyDataDecayPolicy]) — creating/editing a
     * policy is web-only for now, docs/adrs/0027-data-decay.md.
     */
    suspend fun listOverdueDataDecayPolicies(): Result<OverdueDataDecayPoliciesResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$DATA_DECAY_POLICIES_PATH/overdue") { _, body ->
            moshi.adapter(OverdueDataDecayPoliciesResponse::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/data-decay-policies/{id}/verify — the "confirm still
     * current" action: stamps last_verified_at = now server-side. No body;
     * returns the raw (unwrapped) updated policy.
     */
    suspend fun verifyDataDecayPolicy(id: String): Result<DataDecayPolicy> =
        executePostEmpty("$DATA_DECAY_POLICIES_PATH/$id/verify") { _, body ->
            moshi.adapter(DataDecayPolicy::class.java).fromJson(body)
        }

    // --- Occasion obligations (docs/adrs/0024-occasions.md, issue #2521) ---

    /** GET /api/v1/occasion-obligations — cursor-paginated, optionally for one contact. */
    suspend fun listOccasionObligations(
        entityId: String? = null,
        cursor: String? = null,
        limit: Int? = null
    ): Result<OccasionObligationsResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$OCCASION_OBLIGATIONS_PATH".toHttpUrl().newBuilder()
        entityId?.let { urlBuilder.addQueryParameter("entity_id", it) }
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(OccasionObligationsResponse::class.java).fromJson(body)
        }
    }

    /** POST /api/v1/occasion-obligations — wrapped `{ occasion_obligation }`, unwrapped here. */
    suspend fun createOccasionObligation(
        input: OccasionObligationInput
    ): Result<OccasionObligation> = executePost(OCCASION_OBLIGATIONS_PATH, input) { _, body ->
        moshi.adapter(CreateOccasionObligationResponse::class.java)
            .fromJson(body)?.occasionObligation
    }

    /** PUT /api/v1/occasion-obligations/{id} — full replace, raw (unwrapped) obligation. */
    suspend fun updateOccasionObligation(
        id: String,
        input: OccasionObligationInput
    ): Result<OccasionObligation> =
        executePut("$PLACEHOLDER_ORIGIN$OCCASION_OBLIGATIONS_PATH/$id", input) { _, body ->
            moshi.adapter(OccasionObligation::class.java).fromJson(body)
        }

    /** DELETE /api/v1/occasion-obligations/{id} — soft delete, `{ message }`. */
    suspend fun deleteOccasionObligation(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$OCCASION_OBLIGATIONS_PATH/$id")

    /**
     * GET /api/v1/occasion-obligations/gift-shopping-list?days=30|90&tz= — upcoming gift obligations
     * joined to this cycle's gift (ADR 0024 part 5). Above-normal obligations are never requested
     * (no `include_sensitive`), matching the web surface.
     */
    suspend fun getGiftShoppingList(days: Int): Result<GiftShoppingListResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$OCCASION_OBLIGATIONS_PATH/gift-shopping-list"
            .toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("days", days.toString())
        urlBuilder.addViewerTimeZone()
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(GiftShoppingListResponse::class.java).fromJson(body)
        }
    }

    /**
     * GET /api/v1/occasion-obligations/card-list?kind=… — the sensitivity-filtered CSV of
     * contacts with an active obligation of [kind] (ADR 0024 part 4). Returns the raw file bytes;
     * above-normal addresses are left out because `include_sensitive` is never sent.
     */
    suspend fun exportOccasionCardListCsv(kind: String): Result<ByteArray> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$OCCASION_OBLIGATIONS_PATH/card-list"
            .toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("kind", kind)
        return executeGetBytes(urlBuilder.build().toString())
    }

    /**
     * GET /api/v1/occasion-obligations/card-list/summary?kind=… (issue #2786): counts-only twin of
     * the CSV. `include_sensitive` is never sent, matching the CSV, so `included` equals the
     * rows of the file this app shares.
     */
    suspend fun getOccasionCardListSummary(kind: String): Result<OccasionCardListSummary> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$OCCASION_OBLIGATIONS_PATH/card-list/summary"
            .toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("kind", kind)
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(OccasionCardListSummary::class.java).fromJson(body)
        }
    }

    /**
     * GET /api/v1/occasions/upcoming?days=30|90&tz= — birthdays, anniversaries, life events and active
     * obligations in the window (ADR 0024 part 3). `include_sensitive` is never sent.
     */
    suspend fun getUpcomingOccasions(days: Int): Result<UpcomingOccasionsResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$API_V1/occasions/upcoming".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("days", days.toString())
        urlBuilder.addViewerTimeZone()
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(UpcomingOccasionsResponse::class.java).fromJson(body)
        }
    }

    // --- Occasion events (docs/adrs/0026-occasions-events.md, issue #1228) ---

    /**
     * GET /api/v1/occasion-events — the user's events, newest-updated first.
     * [includeAttendees] requests the ADR 0048 additive expansion
     * (`?include=attendees`); callers must gate it behind
     * [com.mycorrhizal.crm.domain.compat.ServerFeature.OCCASION_EVENT_LIST_ATTENDEES].
     */
    suspend fun listOccasionEvents(
        includeAttendees: Boolean = false,
        cursor: String? = null,
        limit: Int? = null
    ): Result<OccasionEventsResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$OCCASION_EVENTS_PATH".toHttpUrl().newBuilder()
        if (includeAttendees) urlBuilder.addQueryParameter("include", "attendees")
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(OccasionEventsResponse::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/occasion-events/{id} — the event plus its attendee/RSVP list. */
    suspend fun getOccasionEvent(id: String): Result<OccasionEventDetail> =
        executeGet("$PLACEHOLDER_ORIGIN$OCCASION_EVENTS_PATH/$id") { _, body ->
            moshi.adapter(OccasionEventDetail::class.java).fromJson(body)
        }

    /** POST /api/v1/occasion-events — wrapped `{ occasion_event }`, unwrapped here. */
    suspend fun createOccasionEvent(input: OccasionEventInput): Result<OccasionEvent> =
        executePost(OCCASION_EVENTS_PATH, input) { _, body ->
            moshi.adapter(CreateOccasionEventResponse::class.java).fromJson(body)?.occasionEvent
        }

    /** PUT /api/v1/occasion-events/{id} — raw (unwrapped) updated event. */
    suspend fun updateOccasionEvent(id: String, input: OccasionEventInput): Result<OccasionEvent> =
        executePut("$PLACEHOLDER_ORIGIN$OCCASION_EVENTS_PATH/$id", input) { _, body ->
            moshi.adapter(OccasionEvent::class.java).fromJson(body)
        }

    /** DELETE /api/v1/occasion-events/{id} — `{ message }`. */
    suspend fun deleteOccasionEvent(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$OCCASION_EVENTS_PATH/$id")

    /** POST /api/v1/occasion-events/{id}/attendees — wrapped `{ attendee }`. */
    suspend fun addOccasionEventAttendee(
        eventId: String,
        input: OccasionEventAttendeeInput
    ): Result<OccasionEventAttendee> =
        executePost("$OCCASION_EVENTS_PATH/$eventId/attendees", input) { _, body ->
            moshi.adapter(AddOccasionEventAttendeeResponse::class.java).fromJson(body)?.attendee
        }

    /** PUT /api/v1/occasion-events/{id}/attendees/{vcard_uid} — raw attendee. */
    suspend fun updateOccasionEventAttendee(
        eventId: String,
        vcardUid: String,
        rsvp: String
    ): Result<OccasionEventAttendee> = executePut(
        "$PLACEHOLDER_ORIGIN$OCCASION_EVENTS_PATH/$eventId/attendees/$vcardUid",
        OccasionEventAttendeeUpdateInput(rsvp)
    ) { _, body ->
        moshi.adapter(OccasionEventAttendee::class.java).fromJson(body)
    }

    /** DELETE /api/v1/occasion-events/{id}/attendees/{vcard_uid}. */
    suspend fun removeOccasionEventAttendee(eventId: String, vcardUid: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$OCCASION_EVENTS_PATH/$eventId/attendees/$vcardUid")

    /** GET /api/v1/occasion-events/invitee-suggestions?circle_ids=…[&event_id=…]. */
    suspend fun suggestInvitees(
        circleIds: List<String>,
        eventId: String?
    ): Result<InviteeSuggestionsResponse> {
        val builder = "$PLACEHOLDER_ORIGIN$OCCASION_EVENTS_PATH/invitee-suggestions"
            .toHttpUrl().newBuilder()
            .addQueryParameter("circle_ids", circleIds.joinToString(","))
        if (!eventId.isNullOrBlank()) builder.addQueryParameter("event_id", eventId)
        return executeGet(builder.build().toString()) { _, body ->
            moshi.adapter(InviteeSuggestionsResponse::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/circles — cursor-paginated; members when include_members=true. */
    suspend fun listCircles(
        cursor: String? = null,
        limit: Int? = null,
        includeMembers: Boolean = false
    ): Result<CirclesPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$CIRCLES_PATH".toHttpUrl().newBuilder()
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        if (includeMembers) urlBuilder.addQueryParameter("include_members", "true")
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(CirclesPage::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/circles/{id} — `{ circle, members }`. */
    suspend fun getCircle(id: String): Result<CircleDetailResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CIRCLES_PATH/$id") { _, body ->
            moshi.adapter(CircleDetailResponse::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/circles/{id}/timeline — issue #1995/#2361 (web parity): a cursor page of the
     * merged timeline of the circle's live members, each entry naming the member(s) it is about.
     * An empty `next_cursor` is mapped to null.
     */
    suspend fun getCircleTimeline(
        circleId: String,
        cursor: String? = null,
        limit: Int = 25
    ): Result<CircleTimelinePage> {
        val urlBuilder =
            "$PLACEHOLDER_ORIGIN$CIRCLES_PATH/$circleId/timeline".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("limit", limit.toString())
        if (!cursor.isNullOrEmpty()) urlBuilder.addQueryParameter("cursor", cursor)
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(CircleTimelinePage::class.java).fromJson(body)
                ?.let { it.copy(nextCursor = it.nextCursor?.ifEmpty { null }) }
        }
    }

    /** POST /api/v1/circles — wrapped `{ message, circle }`, unwrapped here. */
    suspend fun createCircle(input: CircleInput): Result<Circle> =
        executePost(CIRCLES_PATH, input) { _, body ->
            moshi.adapter(CreateCircleResponse::class.java).fromJson(body)?.circle
        }

    /** PUT /api/v1/circles/{id} — raw Circle response. */
    suspend fun updateCircle(id: String, input: CircleInput): Result<Circle> =
        executePut("$PLACEHOLDER_ORIGIN$CIRCLES_PATH/$id", input) { _, body ->
            moshi.adapter(Circle::class.java).fromJson(body)
        }

    /** DELETE /api/v1/circles/{id}. */
    suspend fun deleteCircle(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$CIRCLES_PATH/$id")

    /** POST /api/v1/circles/{id}/members — wrapped `{ message, member }`. */
    suspend fun addCircleMember(circleId: String, input: CircleMemberInput): Result<CircleMember> =
        executePost("$CIRCLES_PATH/$circleId/members", input) { _, body ->
            moshi.adapter(AddCircleMemberResponse::class.java).fromJson(body)?.member
        }

    /** DELETE /api/v1/circles/{id}/members/{vcard_uid}. */
    suspend fun removeCircleMember(circleId: String, vcardUid: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$CIRCLES_PATH/$circleId/members/$vcardUid")

    /** GET /api/v1/tags — cursor-paginated; contacts when include_contacts=true. */
    suspend fun listTags(
        cursor: String? = null,
        limit: Int? = null,
        includeContacts: Boolean = false
    ): Result<TagsPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$TAGS_PATH".toHttpUrl().newBuilder()
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        if (includeContacts) urlBuilder.addQueryParameter("include_contacts", "true")
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(TagsPage::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/tags/{id} — `{ tag, contacts }`. */
    suspend fun getTag(id: String): Result<TagDetailResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$TAGS_PATH/$id") { _, body ->
            moshi.adapter(TagDetailResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/tags — wrapped `{ message, tag }`, unwrapped here. */
    suspend fun createTag(input: TagInput): Result<Tag> = executePost(TAGS_PATH, input) { _, body ->
        moshi.adapter(CreateTagResponse::class.java).fromJson(body)?.tag
    }

    /** PUT /api/v1/tags/{id} — raw Tag response. */
    suspend fun updateTag(id: String, input: TagInput): Result<Tag> =
        executePut("$PLACEHOLDER_ORIGIN$TAGS_PATH/$id", input) { _, body ->
            moshi.adapter(Tag::class.java).fromJson(body)
        }

    /** DELETE /api/v1/tags/{id}. */
    suspend fun deleteTag(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$TAGS_PATH/$id")

    /** POST /api/v1/tags/{id}/contacts — wrapped `{ message, tagging }`. */
    suspend fun addContactTag(tagId: String, input: ContactTagInput): Result<ContactTag> =
        executePost("$TAGS_PATH/$tagId/contacts", input) { _, body ->
            moshi.adapter(AddContactTagResponse::class.java).fromJson(body)?.tagging
        }

    /** DELETE /api/v1/tags/{id}/contacts/{vcard_uid}. */
    suspend fun removeContactTag(tagId: String, vcardUid: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$TAGS_PATH/$tagId/contacts/$vcardUid")

    /** GET /api/v1/households — cursor-paginated; members when include_members=true. */
    suspend fun listHouseholds(
        cursor: String? = null,
        limit: Int? = null,
        includeMembers: Boolean = false,
        memberVcardUid: String? = null
    ): Result<HouseholdsPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$HOUSEHOLDS_PATH".toHttpUrl().newBuilder()
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        if (includeMembers) urlBuilder.addQueryParameter("include_members", "true")
        memberVcardUid?.let { urlBuilder.addQueryParameter("member_vcard_uid", it) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(HouseholdsPage::class.java).fromJson(body)
        }
    }

    /**
     * Household write body, built field by field: an absent `address` and an explicit null differ
     * server-side (#3163: absent = unchanged, null = clear), so the null is serialised for this
     * body only rather than turning on `serializeNulls` for every DTO.
     */
    private fun householdBody(input: HouseholdInput): PreSerializedJson {
        val fields = linkedMapOf<String, Any?>("name" to input.name, "type" to input.type)
        when {
            input.address != null ->
                fields["address"] = moshi.adapter(Address::class.java).toJsonValue(input.address)

            input.clearAddress -> fields["address"] = null
        }
        val json = moshi.adapter<Map<String, Any?>>(
            Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        ).serializeNulls().toJson(fields)
        return PreSerializedJson(json)
    }

    /** A request body already rendered to JSON (see [householdBody]); [toJsonBody] sends it as is. */
    private class PreSerializedJson(val json: String)

    /** GET /api/v1/households/{id} — `{ household, members }`. */
    suspend fun getHousehold(id: String): Result<HouseholdDetailResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$HOUSEHOLDS_PATH/$id") { _, body ->
            moshi.adapter(HouseholdDetailResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/households — wrapped `{ message, household }`, unwrapped here. */
    suspend fun createHousehold(input: HouseholdInput): Result<Household> =
        executePost(HOUSEHOLDS_PATH, householdBody(input)) { _, body ->
            moshi.adapter(CreateHouseholdResponse::class.java).fromJson(body)?.household
        }

    /** PUT /api/v1/households/{id} — raw Household response. */
    suspend fun updateHousehold(id: String, input: HouseholdInput): Result<Household> =
        executePut("$PLACEHOLDER_ORIGIN$HOUSEHOLDS_PATH/$id", householdBody(input)) { _, body ->
            moshi.adapter(Household::class.java).fromJson(body)
        }

    /** DELETE /api/v1/households/{id}. */
    suspend fun deleteHousehold(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$HOUSEHOLDS_PATH/$id")

    /** POST /api/v1/households/{id}/members — wrapped `{ message, member }`. */
    suspend fun addHouseholdMember(
        id: String,
        input: HouseholdMemberInput
    ): Result<HouseholdMember> = executePost("$HOUSEHOLDS_PATH/$id/members", input) { _, body ->
        moshi.adapter(AddHouseholdMemberResponse::class.java).fromJson(body)?.member
    }

    /** DELETE /api/v1/households/{id}/members/{vcard_uid}. */
    suspend fun removeHouseholdMember(id: String, vcardUid: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$HOUSEHOLDS_PATH/$id/members/$vcardUid")

    /** PATCH /api/v1/households/{id}/members/{vcard_uid} — update role/since/until. */
    suspend fun updateHouseholdMember(
        id: String,
        vcardUid: String,
        input: HouseholdMemberInput
    ): Result<Unit> =
        executePatch("$PLACEHOLDER_ORIGIN$HOUSEHOLDS_PATH/$id/members/$vcardUid", input)

    /** POST /api/v1/households/{id}/suggest-relationships — trigger the relationship-suggestion engine. */
    suspend fun suggestHouseholdRelationships(id: String): Result<SuggestRelationshipsResponse> =
        executePostEmpty("$HOUSEHOLDS_PATH/$id/suggest-relationships") { _, body ->
            moshi.adapter(SuggestRelationshipsResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/households/{id}/apply-address — preview or apply the shared address (ADR 0051). */
    suspend fun applyHouseholdAddress(
        id: String,
        input: ApplyHouseholdAddressInput
    ): Result<ApplyHouseholdAddressResponse> =
        executePost("$HOUSEHOLDS_PATH/$id/apply-address", input) { _, body ->
            moshi.adapter(ApplyHouseholdAddressResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/households/suggest-addresses — T40 shared-address scan (read-only, idempotent). */
    suspend fun suggestAddressHouseholds(): Result<AddressSuggestionsResponse> =
        executePostEmpty("$HOUSEHOLDS_PATH/suggest-addresses") { _, body ->
            moshi.adapter(AddressSuggestionsResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/households/suggestions/accept — materialize a household from a suggested group; unwrapped `{ household }`. */
    suspend fun acceptHouseholdSuggestion(
        input: AcceptHouseholdSuggestionInput
    ): Result<Household> = executePost("$HOUSEHOLDS_PATH/suggestions/accept", input) { _, body ->
        moshi.adapter(AcceptHouseholdSuggestionResponse::class.java).fromJson(body)?.household
    }

    /** POST /api/v1/households/suggestions/dismiss — permanently dismiss a suggested group. */
    suspend fun dismissHouseholdSuggestion(input: DismissHouseholdSuggestionInput): Result<Unit> =
        executePost("$HOUSEHOLDS_PATH/suggestions/dismiss", input) { _, _ -> Unit }

    /** GET /api/v1/relationship-edges — cursor-paginated, filtered by contact. */
    suspend fun listRelationshipEdges(
        contactId: String,
        status: String? = null,
        cursor: String? = null,
        limit: Int? = null
    ): Result<RelationshipEdgesPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$RELATIONSHIP_EDGES_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("contact_id", contactId)
        status?.let { urlBuilder.addQueryParameter("status", it) }
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(RelationshipEdgesPage::class.java).fromJson(body)
        }
    }

    /** POST /api/v1/relationship-edges — wrapped `{ relationship_edge }`, unwrapped here. */
    suspend fun createRelationshipEdge(input: RelationshipEdgeInput): Result<RelationshipEdge> =
        executePost(RELATIONSHIP_EDGES_PATH, input) { _, body ->
            moshi.adapter(
                CreateRelationshipEdgeResponse::class.java
            ).fromJson(body)?.relationshipEdge
        }

    /** PUT /api/v1/relationship-edges/{id} — raw (unwrapped) updated edge, unlike create's wrapped response. */
    suspend fun updateRelationshipEdge(
        id: String,
        input: RelationshipEdgeInput
    ): Result<RelationshipEdge> =
        executePut("$PLACEHOLDER_ORIGIN$RELATIONSHIP_EDGES_PATH/$id", input) { _, body ->
            moshi.adapter(RelationshipEdge::class.java).fromJson(body)
        }

    /** PATCH /api/v1/relationship-edges/{id}/accept — promotes a suggestion; raw edge. */
    suspend fun acceptRelationshipEdge(id: String): Result<RelationshipEdge> =
        executePatchEmpty("$PLACEHOLDER_ORIGIN$RELATIONSHIP_EDGES_PATH/$id/accept") { _, body ->
            moshi.adapter(RelationshipEdge::class.java).fromJson(body)
        }

    /** DELETE /api/v1/relationship-edges/{id} — doubles as reject for suggestions. */
    suspend fun deleteRelationshipEdge(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$RELATIONSHIP_EDGES_PATH/$id")

    /** POST /api/v1/relationship-edges/suggest — T104 graph-inference trigger (one round, idempotent). */
    suspend fun suggestRelationshipEdges(): Result<RelationshipSuggestionsResponse> =
        executePostEmpty("$RELATIONSHIP_EDGES_PATH/suggest") { _, body ->
            moshi.adapter(RelationshipSuggestionsResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/contacts/address-suggestions — read-only, idempotent address-suggestion scan. */
    suspend fun suggestContactAddresses(): Result<ContactAddressSuggestionsResponse> =
        executePostEmpty("$CONTACTS_PATH/address-suggestions") { _, body ->
            moshi.adapter(ContactAddressSuggestionsResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/contacts/address-suggestions/apply — apply one address suggestion. */
    suspend fun applyContactAddressSuggestion(
        input: ApplyContactAddressSuggestionInput
    ): Result<Unit> =
        executePost("$CONTACTS_PATH/address-suggestions/apply", input) { _, _ -> Unit }

    // --- Issue #220: ExternalIdentity substrate (T14) + the Immich integration (T15/T16) ---
    // All endpoints pre-date the Android client; the backend is platform-agnostic
    // (external_identity_controller.go, immich_controller.go). The Android surface
    // is a read-only External Links list + delete, plus the Immich "choose from
    // Immich" profile-photo flow. Thumbnails/photos render via Coil against the
    // proxied URLs (auth attached by the shared stack); picks are fetched as bytes.

    /** GET /api/v1/external-identities?contact_id=… — cursor-paginated, full_resync. */
    suspend fun listExternalIdentities(
        contactId: String,
        limit: Int = 100
    ): Result<ExternalIdentitiesPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$EXTERNAL_IDENTITIES_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("contact_id", contactId)
        urlBuilder.addQueryParameter("limit", limit.toString())
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ExternalIdentitiesPage::class.java).fromJson(body)
        }
    }

    /** DELETE /api/v1/external-identities/:id — hard delete (edge-shaped row). */
    suspend fun deleteExternalIdentity(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$EXTERNAL_IDENTITIES_PATH/$id")

    /** GET /api/v1/external-activities?contact_id=… — cursor-paginated, full_resync (issue #836). */
    suspend fun listExternalActivities(
        contactId: String,
        limit: Int = 100
    ): Result<ExternalActivitiesPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$EXTERNAL_ACTIVITIES_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("contact_id", contactId)
        urlBuilder.addQueryParameter("limit", limit.toString())
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ExternalActivitiesPage::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/immich/config — `has_api_key` gates the Immich UI entry points. */
    suspend fun getImmichConfig(): Result<ImmichConfigResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$IMMICH_PATH/config") { _, body ->
            moshi.adapter(ImmichConfigResponse::class.java).fromJson(body)
        }

    /** GET /api/v1/immich/people — every person in the user's instance, unwrapped. */
    suspend fun listImmichPeople(): Result<List<ImmichPerson>> =
        executeGet("$PLACEHOLDER_ORIGIN$IMMICH_PATH/people") { _, body ->
            moshi.adapter(ImmichPeopleResponse::class.java).fromJson(body)?.people
        }

    /** POST /api/v1/immich/contacts/:vcard_uid/link — links the person; 201. */
    suspend fun linkImmichContact(
        vcardUid: String,
        personId: String,
        personName: String
    ): Result<Unit> = executePost(
        "$IMMICH_PATH/contacts/$vcardUid/link",
        ImmichLinkRequest(personId, personName)
    ) { _, _ -> Unit }

    /** DELETE /api/v1/immich/contacts/:vcard_uid/link — unlinks; keeps enrichment history. */
    suspend fun unlinkImmichContact(vcardUid: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$IMMICH_PATH/contacts/$vcardUid/link")

    /** GET /api/v1/immich/contacts/:vcard_uid/summary — null when unlinked. */
    suspend fun getImmichContactSummary(vcardUid: String): Result<ImmichPersonSummary?> {
        // The mapper returns the non-null wrapper so `summary: null` is a
        // success-with-null, not a parse failure (execute treats a null mapper
        // result as "empty body").
        val response = executeGet(
            "$PLACEHOLDER_ORIGIN$IMMICH_PATH/contacts/$vcardUid/summary"
        ) { _, body ->
            moshi.adapter(ImmichSummaryResponse::class.java).fromJson(body)
        }
        return response.map { it.summary }
    }

    /** GET /api/v1/immich/contacts/:vcard_uid/assets — recent photos (id + occurred_at). */
    suspend fun listImmichContactAssets(vcardUid: String): Result<List<ImmichAssetSummary>> =
        executeGet("$PLACEHOLDER_ORIGIN$IMMICH_PATH/contacts/$vcardUid/assets") { _, body ->
            moshi.adapter(ImmichAssetsResponse::class.java).fromJson(body)?.assets
        }

    /** GET /api/v1/immich/contacts/:vcard_uid/thumbnail — the linked person's photo bytes. */
    suspend fun getImmichThumbnailBytes(vcardUid: String): Result<ByteArray> =
        executeGetBytes("$PLACEHOLDER_ORIGIN$IMMICH_PATH/contacts/$vcardUid/thumbnail")

    /** GET /api/v1/immich/contacts/:vcard_uid/assets/:asset_id/image — one photo's bytes. */
    suspend fun getImmichAssetImageBytes(vcardUid: String, assetId: String): Result<ByteArray> =
        executeGetBytes("$PLACEHOLDER_ORIGIN$IMMICH_PATH/contacts/$vcardUid/assets/$assetId/image")

    // --- Issue #236: Immich config CRUD + test-connection, and the Paperless/Seafile/
    // Nextcloud create/link surfaces. See FileLinkIntegrations.kt's doc comment for why
    // these three write the ExternalIdentity row server-side via their own /link endpoint
    // rather than the generic POST /external-identities.

    /** PUT /api/v1/immich/config — full config echo; the API key is never returned. */
    suspend fun saveImmichConfig(input: ImmichConfigInput): Result<ImmichConfigResponse> =
        executePut("$PLACEHOLDER_ORIGIN$IMMICH_PATH/config", input) { _, body ->
            moshi.adapter(ImmichConfigResponse::class.java).fromJson(body)
        }

    /** DELETE /api/v1/immich/config. */
    suspend fun deleteImmichConfig(): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$IMMICH_PATH/config")

    /** POST /api/v1/immich/test-connection — diagnosed failures are HTTP 200 `{ok:false}`. */
    suspend fun testImmichConnection(): Result<ImmichConnectionTestResult> =
        executePostEmpty("$IMMICH_PATH/test-connection") { _, body ->
            moshi.adapter(ImmichConnectionTestResult::class.java).fromJson(body)
        }

    // --- Issue #160 / ADR 0033: GeoPulse location-history correlation (mirrors frontend/src/api/geopulse.ts) ---

    /** GET /api/v1/geopulse/config — `has_api_key` gates the "Log from location history" entry points. */
    suspend fun getGeoPulseConfig(): Result<GeoPulseConfigResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$GEOPULSE_PATH/config") { _, body ->
            moshi.adapter(GeoPulseConfigResponse::class.java).fromJson(body)
        }

    /** PUT /api/v1/geopulse/config — the token is write-only; 400 on `api_key` when it is required but empty. */
    suspend fun saveGeoPulseConfig(input: GeoPulseConfigInput): Result<GeoPulseConfigResponse> =
        executePut("$PLACEHOLDER_ORIGIN$GEOPULSE_PATH/config", input) { _, body ->
            moshi.adapter(GeoPulseConfigResponse::class.java).fromJson(body)
        }

    /** DELETE /api/v1/geopulse/config — already-confirmed Activities are ordinary and kept. */
    suspend fun deleteGeoPulseConfig(): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$GEOPULSE_PATH/config")

    /** POST /api/v1/geopulse/test-connection — diagnosed failures are HTTP 200 `{ok:false}`. */
    suspend fun testGeoPulseConnection(): Result<GeoPulseConnectionTestResult> =
        executePostEmpty("$GEOPULSE_PATH/test-connection") { _, body ->
            moshi.adapter(GeoPulseConnectionTestResult::class.java).fromJson(body)
        }

    /** GET /api/v1/geopulse/suggestions?date=YYYY-MM-DD&timezone=<IANA> — one ephemeral lookup for a day. */
    suspend fun getGeoPulseSuggestions(
        date: String,
        timezone: String? = null
    ): Result<GeoPulseSuggestionsResponse> {
        val url = "$PLACEHOLDER_ORIGIN$GEOPULSE_PATH/suggestions".toHttpUrl().newBuilder()
            .addQueryParameter("date", date)
            .apply {
                timezone?.takeIf { it.isNotBlank() }?.let {
                    addQueryParameter(
                        "timezone",
                        it
                    )
                }
            }
            .build()
        return executeGet(url.toString()) { _, body ->
            moshi.adapter(GeoPulseSuggestionsResponse::class.java).fromJson(body)
        }
    }

    /** POST /api/v1/immich/sync — the manual "sync now" trigger (issue #836); response body ignored. */
    suspend fun syncImmichNow(): Result<Unit> =
        executePostEmpty("$IMMICH_PATH/sync") { _, _ -> Unit }

    /** GET /api/v1/paperless/config — `has_api_token` gates the Paperless UI entry points. */
    suspend fun getPaperlessConfig(): Result<PaperlessConfigResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$PAPERLESS_PATH/config") { _, body ->
            moshi.adapter(PaperlessConfigResponse::class.java).fromJson(body)
        }

    /** PUT /api/v1/paperless/config — full config echo; the token is never returned. */
    suspend fun savePaperlessConfig(input: PaperlessConfigInput): Result<PaperlessConfigResponse> =
        executePut("$PLACEHOLDER_ORIGIN$PAPERLESS_PATH/config", input) { _, body ->
            moshi.adapter(PaperlessConfigResponse::class.java).fromJson(body)
        }

    /** DELETE /api/v1/paperless/config. */
    suspend fun deletePaperlessConfig(): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$PAPERLESS_PATH/config")

    /** POST /api/v1/paperless/test-connection — diagnosed failures are HTTP 200 `{ok:false}`. */
    suspend fun testPaperlessConnection(): Result<PaperlessConnectionTestResult> =
        executePostEmpty("$PAPERLESS_PATH/test-connection") { _, body ->
            moshi.adapter(PaperlessConnectionTestResult::class.java).fromJson(body)
        }

    /** GET /api/v1/paperless/documents?query=… — full list when [query] is null; unwrapped. */
    suspend fun searchPaperlessDocuments(query: String? = null): Result<List<PaperlessDocument>> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$PAPERLESS_PATH/documents".toHttpUrl().newBuilder()
        if (!query.isNullOrBlank()) urlBuilder.addQueryParameter("query", query)
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(PaperlessDocumentsResponse::class.java).fromJson(body)?.documents
        }
    }

    /** POST /api/v1/paperless/contacts/:vcard_uid/link — 201; writes the ExternalIdentity server-side. */
    suspend fun linkPaperlessContact(vcardUid: String, documentId: String): Result<Unit> =
        executePost(
            "$PAPERLESS_PATH/contacts/$vcardUid/link",
            PaperlessLinkRequest(documentId)
        ) { _, _ -> Unit }

    /** GET /api/v1/seafile/config — `has_api_token` gates the Seafile UI entry points. */
    suspend fun getSeafileConfig(): Result<SeafileConfigResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$SEAFILE_PATH/config") { _, body ->
            moshi.adapter(SeafileConfigResponse::class.java).fromJson(body)
        }

    /** PUT /api/v1/seafile/config — full config echo; the token is never returned. */
    suspend fun saveSeafileConfig(input: SeafileConfigInput): Result<SeafileConfigResponse> =
        executePut("$PLACEHOLDER_ORIGIN$SEAFILE_PATH/config", input) { _, body ->
            moshi.adapter(SeafileConfigResponse::class.java).fromJson(body)
        }

    /** DELETE /api/v1/seafile/config. */
    suspend fun deleteSeafileConfig(): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$SEAFILE_PATH/config")

    /** POST /api/v1/seafile/test-connection — diagnosed failures are HTTP 200 `{ok:false}`. */
    suspend fun testSeafileConnection(): Result<SeafileConnectionTestResult> =
        executePostEmpty("$SEAFILE_PATH/test-connection") { _, body ->
            moshi.adapter(SeafileConnectionTestResult::class.java).fromJson(body)
        }

    /** GET /api/v1/seafile/libraries — unwrapped. */
    suspend fun listSeafileLibraries(): Result<List<SeafileLibrary>> =
        executeGet("$PLACEHOLDER_ORIGIN$SEAFILE_PATH/libraries") { _, body ->
            moshi.adapter(SeafileLibrariesResponse::class.java).fromJson(body)?.libraries
        }

    /** GET /api/v1/seafile/libraries/:repo_id/dir?path=… — unwrapped. */
    suspend fun listSeafileDir(repoId: String, path: String): Result<List<SeafileItem>> {
        val urlBuilder =
            "$PLACEHOLDER_ORIGIN$SEAFILE_PATH/libraries/$repoId/dir".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("path", path)
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(SeafileItemsResponse::class.java).fromJson(body)?.items
        }
    }

    /** POST /api/v1/seafile/contacts/:vcard_uid/link — 201; writes the ExternalIdentity server-side. */
    suspend fun linkSeafileContact(vcardUid: String, request: SeafileLinkRequest): Result<Unit> =
        executePost("$SEAFILE_PATH/contacts/$vcardUid/link", request) { _, _ -> Unit }

    /** GET /api/v1/nextcloud/config — `has_app_password` gates the Nextcloud UI entry points. */
    suspend fun getNextcloudConfig(): Result<NextcloudConfigResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$NEXTCLOUD_PATH/config") { _, body ->
            moshi.adapter(NextcloudConfigResponse::class.java).fromJson(body)
        }

    /** PUT /api/v1/nextcloud/config — full config echo; the app password is never returned. */
    suspend fun saveNextcloudConfig(input: NextcloudConfigInput): Result<NextcloudConfigResponse> =
        executePut("$PLACEHOLDER_ORIGIN$NEXTCLOUD_PATH/config", input) { _, body ->
            moshi.adapter(NextcloudConfigResponse::class.java).fromJson(body)
        }

    /** DELETE /api/v1/nextcloud/config. */
    suspend fun deleteNextcloudConfig(): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$NEXTCLOUD_PATH/config")

    /** POST /api/v1/nextcloud/test-connection — diagnosed failures are HTTP 200 `{ok:false}`. */
    suspend fun testNextcloudConnection(): Result<NextcloudConnectionTestResult> =
        executePostEmpty("$NEXTCLOUD_PATH/test-connection") { _, body ->
            moshi.adapter(NextcloudConnectionTestResult::class.java).fromJson(body)
        }

    /** GET /api/v1/nextcloud/dir?path=… — defaults to the dav root; unwrapped. */
    suspend fun listNextcloudDir(path: String = "/"): Result<List<WebDAVItem>> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$NEXTCLOUD_PATH/dir".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("path", path)
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(NextcloudItemsResponse::class.java).fromJson(body)?.items
        }
    }

    /** POST /api/v1/nextcloud/contacts/:vcard_uid/link — 201; writes the ExternalIdentity server-side. */
    suspend fun linkNextcloudContact(
        vcardUid: String,
        request: NextcloudLinkRequest
    ): Result<Unit> =
        executePost("$NEXTCLOUD_PATH/contacts/$vcardUid/link", request) { _, _ -> Unit }

    // --- Life events ---

    suspend fun listLifeEvents(
        entityId: String? = null,
        cursor: String? = null,
        limit: Int? = null
    ): Result<LifeEventsPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$LIFE_EVENTS_PATH".toHttpUrl().newBuilder()
        entityId?.let { urlBuilder.addQueryParameter("entity_id", it) }
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(LifeEventsPage::class.java).fromJson(body)
        }
    }

    suspend fun createLifeEvent(input: LifeEventInput): Result<LifeEvent> =
        executePost(LIFE_EVENTS_PATH, input) { _, body ->
            moshi.adapter(CreateLifeEventResponse::class.java).fromJson(body)?.lifeEvent
        }

    suspend fun updateLifeEvent(
        id: String,
        input: LifeEventInput,
        ifMatchRevision: Int? = null
    ): Result<LifeEvent> =
        executePut("$PLACEHOLDER_ORIGIN$LIFE_EVENTS_PATH/$id", input, ifMatchRevision) { _, body ->
            moshi.adapter(LifeEvent::class.java).fromJson(body)
        }

    suspend fun deleteLifeEvent(id: String, ifMatchRevision: Int? = null): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$LIFE_EVENTS_PATH/$id", ifMatchRevision)

    // --- Gifts ---

    suspend fun listGifts(
        entityId: String? = null,
        cursor: String? = null,
        limit: Int? = null
    ): Result<GiftsPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$GIFTS_PATH".toHttpUrl().newBuilder()
        entityId?.let { urlBuilder.addQueryParameter("entity_id", it) }
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(GiftsPage::class.java).fromJson(body)
        }
    }

    suspend fun createGift(input: GiftInput): Result<Gift> =
        executePost(GIFTS_PATH, input) { _, body ->
            moshi.adapter(CreateGiftResponse::class.java).fromJson(body)?.gift
        }

    suspend fun updateGift(id: String, input: GiftInput): Result<Gift> =
        executePut("$PLACEHOLDER_ORIGIN$GIFTS_PATH/$id", input) { _, body ->
            moshi.adapter(Gift::class.java).fromJson(body)
        }

    suspend fun deleteGift(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$GIFTS_PATH/$id")

    // --- Preferences ---

    suspend fun listPreferences(
        entityId: String? = null,
        cursor: String? = null,
        limit: Int? = null
    ): Result<PreferencesPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$PREFERENCES_PATH".toHttpUrl().newBuilder()
        entityId?.let { urlBuilder.addQueryParameter("entity_id", it) }
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(PreferencesPage::class.java).fromJson(body)
        }
    }

    suspend fun createPreference(input: PreferenceInput): Result<Preference> =
        executePost(PREFERENCES_PATH, input) { _, body ->
            moshi.adapter(CreatePreferenceResponse::class.java).fromJson(body)?.preference
        }

    suspend fun updatePreference(id: String, input: PreferenceInput): Result<Preference> =
        executePut("$PLACEHOLDER_ORIGIN$PREFERENCES_PATH/$id", input) { _, body ->
            moshi.adapter(Preference::class.java).fromJson(body)
        }

    suspend fun deletePreference(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$PREFERENCES_PATH/$id")

    // --- Conversation agenda ---

    suspend fun listConversationAgenda(
        entityId: String? = null,
        cursor: String? = null,
        limit: Int? = null
    ): Result<ConversationAgendaPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$CONVERSATION_AGENDA_PATH".toHttpUrl().newBuilder()
        entityId?.let { urlBuilder.addQueryParameter("entity_id", it) }
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ConversationAgendaPage::class.java).fromJson(body)
        }
    }

    suspend fun createConversationAgenda(
        input: ConversationAgendaInput
    ): Result<ConversationAgenda> = executePost(CONVERSATION_AGENDA_PATH, input) { _, body ->
        moshi.adapter(
            CreateConversationAgendaResponse::class.java
        ).fromJson(body)?.conversationAgenda
    }

    suspend fun updateConversationAgenda(
        id: String,
        input: ConversationAgendaInput
    ): Result<ConversationAgenda> =
        executePut("$PLACEHOLDER_ORIGIN$CONVERSATION_AGENDA_PATH/$id", input) { _, body ->
            moshi.adapter(ConversationAgenda::class.java).fromJson(body)
        }

    suspend fun deleteConversationAgenda(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$CONVERSATION_AGENDA_PATH/$id")

    /**
     * PATCH /api/v1/conversation-agenda/{id}/discuss — marks an item
     * discussed (M18: optionally linked to an existing activity). Sends
     * `{ activity_id }` when [activityId] is set and an empty object
     * otherwise — matching web's MarkDiscussedDialog.
     */
    suspend fun discussConversationAgenda(
        id: String,
        activityId: Int? = null
    ): Result<ConversationAgenda> = executePatch(
        "$PLACEHOLDER_ORIGIN$CONVERSATION_AGENDA_PATH/$id/discuss",
        DiscussConversationAgendaInput(activityId = activityId)
    ) { _, body ->
        moshi.adapter(ConversationAgenda::class.java).fromJson(body)
    }

    // --- Contact merge ---

    suspend fun previewMerge(request: ContactMergeRequest): Result<ContactMergePreviewResponse> =
        executePost("$CONTACTS_PATH/merge/preview", request) { _, body ->
            moshi.adapter(ContactMergePreviewResponse::class.java).fromJson(body)
        }

    suspend fun commitMerge(request: ContactMergeRequest): Result<ContactRecordResponse> =
        executePost("$CONTACTS_PATH/merge", request) { _, body ->
            moshi.adapter(ContactMergeCommitResponse::class.java).fromJson(body)?.contact
        }

    // --- Bulk operations ---

    suspend fun bulkOperation(input: BulkContactOperationInput): Result<BulkOperationResult> =
        executePost("$CONTACTS_PATH/bulk", input) { _, body ->
            moshi.adapter(BulkOperationResult::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/contacts/duplicates (T93) — the duplicate-scan review
     * surface. Re-derives candidate pairs server-side on every call (three
     * tiers: email, exact name, phone), strongest-first, offset-paginated;
     * already-dismissed pairs are filtered out. Read-only and idempotent.
     */
    suspend fun listDuplicatePairs(
        page: Int = 1,
        limit: Int? = null
    ): Result<DuplicatePairsResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/duplicates".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("page", page.toString())
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(DuplicatePairsResponse::class.java).fromJson(body)
        }
    }

    /**
     * POST /api/v1/contacts/duplicates/dismiss (T93) — records a permanent
     * "not a duplicate" verdict for the pair, so the scanner never offers it
     * again. Idempotent server-side (the two UIDs are ordered into a
     * (user_id, uid_low, uid_high) row, so (A,B) and (B,A) are the same
     * dismissal).
     */
    suspend fun dismissDuplicatePair(uidA: String, uidB: String): Result<Unit> = executePost(
        "$CONTACTS_PATH/duplicates/dismiss",
        DuplicateDismissalInput(uidA = uidA, uidB = uidB)
    ) { _, _ ->
        Unit
    }

    // --- Import (CSV / VCF / JSContact) ---

    suspend fun uploadCsvImport(
        fileBytes: ByteArray,
        fileName: String
    ): Result<ImportUploadResponse> = executeMultipartUpload(
        "$CONTACTS_PATH/import/upload",
        fieldName = "file",
        fileName = fileName,
        mediaType = "application/octet-stream",
        fileBytes = fileBytes
    ) { _, body ->
        moshi.adapter(ImportUploadResponse::class.java).fromJson(body)
    }

    suspend fun uploadVcfImport(
        fileBytes: ByteArray,
        fileName: String
    ): Result<ImportPreviewResponse> = executeMultipartUpload(
        "$CONTACTS_PATH/import/vcf/upload",
        fieldName = "file",
        fileName = fileName,
        mediaType = "application/octet-stream",
        fileBytes = fileBytes
    ) { _, body ->
        moshi.adapter(ImportPreviewResponse::class.java).fromJson(body)
    }

    suspend fun previewCsvImport(request: ImportPreviewRequest): Result<ImportPreviewResponse> =
        executePost("$CONTACTS_PATH/import/preview", request) { _, body ->
            moshi.adapter(ImportPreviewResponse::class.java).fromJson(body)
        }

    suspend fun confirmImport(request: ImportConfirmRequest): Result<ImportResult> =
        executePost("$CONTACTS_PATH/import/confirm", request) { _, body ->
            moshi.adapter(ImportResult::class.java).fromJson(body)
        }

    /** M9 item 4: confirms a VCF import session — same request/response shape as [confirmImport]. */
    suspend fun confirmVcfImport(request: ImportConfirmRequest): Result<ImportResult> =
        executePost("$CONTACTS_PATH/import/vcf/confirm", request) { _, body ->
            moshi.adapter(ImportResult::class.java).fromJson(body)
        }

    /**
     * T96: starts a records-based import session from a batch of neutral
     * Card/CRM records (the device-contacts import path produces these via
     * DeviceContactMapper.toInput). Runs the same preview pipeline as a VCF
     * upload — validation, server-side duplicate detection with a merge diff,
     * within-batch duplicate detection — and is confirmed via
     * [confirmVcfImport].
     */
    suspend fun uploadImportRecords(
        records: List<ContactRecordInput>
    ): Result<ImportPreviewResponse> =
        executePost("$CONTACTS_PATH/import/records", ImportRecordsRequest(records)) { _, body ->
            moshi.adapter(ImportPreviewResponse::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/contacts/import/cancel (issue #2664) — discards an unconfirmed CSV / VCF /
     * JSContact / records import session. Idempotent: an unknown, expired, consumed or foreign id
     * answers the same 200, so callers fire it on every exit without tracking state.
     */
    suspend fun cancelImportSession(sessionId: String): Result<Unit> = executePost(
        "$CONTACTS_PATH/import/cancel",
        ImportCancelRequest(sessionId)
    ) { _, _ -> Unit }

    // --- Account bundle (issues #1259/#1260/#1264, ADR 0028 Decision 3) ---

    /**
     * GET /api/v1/export/account — the full-fidelity, re-importable account
     * bundle (every sensitivity level, no opt-in). Returns the raw JSON bytes,
     * written verbatim to the user's chosen file.
     */
    suspend fun exportAccountBundle(): Result<AccountBundleExport> =
        executeGetBytesWithHeaders("$PLACEHOLDER_ORIGIN$EXPORT_PATH/account").map { (bytes, headers) ->
            AccountBundleExport(
                bytes,
                LeftBehind(
                    attachments = headers.omittedCount("Attachments"),
                    photos = headers.omittedCount("Photos"),
                    images = headers.omittedCount("Images")
                )
            )
        }

    // A missing or unreadable header stays null: "not said" must never read as "nothing left out".
    private fun okhttp3.Headers.omittedCount(kind: String): Int? =
        get("X-Mycorrhizal-Bundle-$kind-Omitted")?.toIntOrNull()?.takeIf { it >= 0 }

    /** POST /api/v1/import/mycorrhizal/upload — stages a bundle and opens an import session. */
    suspend fun uploadMycorrhizalBundle(
        fileBytes: ByteArray,
        fileName: String
    ): Result<MycorrhizalUploadResponse> =
        uploadMycorrhizalBundleInternal(fileBytes, fileName, null)

    /**
     * Same upload, keyed (the attach wizard, issue #1265): [idempotencyKey] (the attach wizard, issue #1265) makes a retry after an ambiguous
     * failure replay the first response instead of opening a second session.
     */
    suspend fun uploadMycorrhizalBundle(
        fileBytes: ByteArray,
        fileName: String,
        idempotencyKey: String
    ): Result<MycorrhizalUploadResponse> =
        uploadMycorrhizalBundleInternal(fileBytes, fileName, idempotencyKey)

    private suspend fun uploadMycorrhizalBundleInternal(
        fileBytes: ByteArray,
        fileName: String,
        idempotencyKey: String?
    ): Result<MycorrhizalUploadResponse> = executeMultipartUpload(
        "$IMPORT_MYCORRHIZAL_PATH/upload",
        fieldName = "file",
        fileName = fileName,
        mediaType = "application/json",
        fileBytes = fileBytes,
        idempotencyKey = idempotencyKey
    ) { _, body ->
        moshi.adapter(MycorrhizalUploadResponse::class.java).fromJson(body)
    }

    /** POST /api/v1/import/mycorrhizal/fetch — starts the background map + preview build (202). */
    suspend fun startMycorrhizalFetch(sessionId: String): Result<Unit> = executePost(
        "$IMPORT_MYCORRHIZAL_PATH/fetch",
        MycorrhizalFetchRequest(sessionId)
    ) { _, _ -> Unit }

    /** GET /api/v1/import/mycorrhizal/status — the session's phase and progress. */
    suspend fun getMycorrhizalImportStatus(sessionId: String): Result<SourceImportStatus> =
        executeGet(mycorrhizalSessionUrl("status", sessionId)) { _, body ->
            moshi.adapter(SourceImportStatus::class.java).fromJson(body)
        }

    /** GET /api/v1/import/mycorrhizal/preview — review rows + loss report for a prepared bundle. */
    suspend fun getMycorrhizalImportPreview(
        sessionId: String
    ): Result<SourceImportPreviewResponse> =
        executeGet(mycorrhizalSessionUrl("preview", sessionId)) { _, body ->
            moshi.adapter(SourceImportPreviewResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/import/mycorrhizal/confirm — starts the import with per-row actions (202). */
    suspend fun confirmMycorrhizalImport(request: ImportConfirmRequest): Result<Unit> =
        executePost("$IMPORT_MYCORRHIZAL_PATH/confirm", request) { _, _ -> Unit }

    /** POST /api/v1/import/mycorrhizal/cancel — cancels an in-flight import or drops the session. */
    suspend fun cancelMycorrhizalImport(sessionId: String): Result<Unit> = executePostEmpty(
        mycorrhizalSessionUrl("cancel", sessionId).removePrefix(PLACEHOLDER_ORIGIN)
    ) { _, _ -> Unit }

    private fun mycorrhizalSessionUrl(action: String, sessionId: String): String =
        "$PLACEHOLDER_ORIGIN$IMPORT_MYCORRHIZAL_PATH/$action".toHttpUrl().newBuilder()
            .addQueryParameter("session_id", sessionId)
            .build()
            .toString()

    // --- Meerkat live-API import (issue #2013) ---

    /**
     * POST /api/v1/contacts/import/meerkat/connect — validates the address and
     * credentials, detects the Meerkat version and opens an import session.
     */
    suspend fun connectMeerkat(request: MeerkatConnectRequest): Result<MeerkatConnectResponse> =
        executePost("$IMPORT_MEERKAT_PATH/connect", request) { _, body ->
            moshi.adapter(MeerkatConnectResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/contacts/import/meerkat/fetch — starts the background read + preview build (202). */
    suspend fun startMeerkatFetch(sessionId: String, acceptUntested: Boolean): Result<Unit> =
        executePost(
            "$IMPORT_MEERKAT_PATH/fetch",
            MeerkatFetchRequest(sessionId, acceptUntested)
        ) { _, _ -> Unit }

    /** GET /api/v1/contacts/import/meerkat/status — the session's phase and progress. */
    suspend fun getMeerkatImportStatus(sessionId: String): Result<SourceImportStatus> =
        executeGet(meerkatSessionUrl("status", sessionId)) { _, body ->
            moshi.adapter(SourceImportStatus::class.java).fromJson(body)
        }

    /** GET /api/v1/contacts/import/meerkat/preview — review rows + loss report. */
    suspend fun getMeerkatImportPreview(sessionId: String): Result<SourceImportPreviewResponse> =
        executeGet(meerkatSessionUrl("preview", sessionId)) { _, body ->
            moshi.adapter(SourceImportPreviewResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/contacts/import/meerkat/confirm — starts the import with per-row actions (202). */
    suspend fun confirmMeerkatImport(request: ImportConfirmRequest): Result<Unit> =
        executePost("$IMPORT_MEERKAT_PATH/confirm", request) { _, _ -> Unit }

    /** POST /api/v1/contacts/import/meerkat/cancel — cancels an in-flight import or drops the session. */
    suspend fun cancelMeerkatImport(sessionId: String): Result<Unit> = executePostEmpty(
        meerkatSessionUrl("cancel", sessionId).removePrefix(PLACEHOLDER_ORIGIN)
    ) { _, _ -> Unit }

    private fun meerkatSessionUrl(action: String, sessionId: String): String =
        "$PLACEHOLDER_ORIGIN$IMPORT_MEERKAT_PATH/$action".toHttpUrl().newBuilder()
            .addQueryParameter("session_id", sessionId)
            .build()
            .toString()

    // --- Monica live-API import (issues #549, #2525) ---

    /**
     * POST /api/v1/contacts/import/monica/connect — validates the Monica address and API
     * token (the server makes an outbound fetch) and opens an import session. The server
     * probes Monica serially at about one request per second and bounds that at 150 s, so
     * this call gets [MONICA_CONNECT_TIMEOUT_SECONDS]: giving up earlier would strand a
     * live session that holds the token. The token is never logged (the HTTP logger runs
     * at BASIC level, which records no bodies).
     */
    suspend fun connectMonica(request: MonicaConnectRequest): Result<MonicaConnectResponse> =
        executePost(
            "$IMPORT_MONICA_PATH/connect",
            request,
            readTimeoutSeconds = MONICA_CONNECT_TIMEOUT_SECONDS
        ) { _, body -> moshi.adapter(MonicaConnectResponse::class.java).fromJson(body) }

    /** POST /api/v1/contacts/import/monica/fetch — starts the background snapshot fetch (202). */
    suspend fun startMonicaFetch(
        sessionId: String,
        includeRelationships: Boolean,
        includeExtras: Boolean
    ): Result<Unit> = executePost(
        "$IMPORT_MONICA_PATH/fetch",
        MonicaFetchRequest(sessionId, includeRelationships, includeExtras)
    ) { _, _ -> Unit }

    /** GET /api/v1/contacts/import/monica/status — the session's phase and progress. */
    suspend fun getMonicaImportStatus(sessionId: String): Result<SourceImportStatus> =
        executeGet(monicaSessionUrl("status", sessionId)) { _, body ->
            moshi.adapter(SourceImportStatus::class.java).fromJson(body)
        }

    /** GET /api/v1/contacts/import/monica/preview — review rows + loss report. */
    suspend fun getMonicaImportPreview(sessionId: String): Result<SourceImportPreviewResponse> =
        executeGet(monicaSessionUrl("preview", sessionId)) { _, body ->
            moshi.adapter(SourceImportPreviewResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/contacts/import/monica/confirm — starts the import with per-row actions (202). */
    suspend fun confirmMonicaImport(request: ImportConfirmRequest): Result<Unit> =
        executePost("$IMPORT_MONICA_PATH/confirm", request) { _, _ -> Unit }

    /** POST /api/v1/contacts/import/monica/cancel — cancels an in-flight import or drops the session. */
    suspend fun cancelMonicaImport(sessionId: String): Result<Unit> = executePostEmpty(
        monicaSessionUrl("cancel", sessionId).removePrefix(PLACEHOLDER_ORIGIN)
    ) { _, _ -> Unit }

    private fun monicaSessionUrl(action: String, sessionId: String): String =
        "$PLACEHOLDER_ORIGIN$IMPORT_MONICA_PATH/$action".toHttpUrl().newBuilder()
            .addQueryParameter("session_id", sessionId)
            .build()
            .toString()

    /**
     * GET /api/v1/contacts/import/history (issue #651) — the caller's recent
     * import outcomes, newest first, as a bare JSON array (never null, even
     * when empty). Issue #834's first Android caller.
     */
    suspend fun getImportHistory(): Result<List<ImportRun>> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/import/history") { _, body ->
            moshi.adapter<List<ImportRun>>(
                com.squareup.moshi.Types.newParameterizedType(
                    List::class.java,
                    ImportRun::class.java
                )
            ).fromJson(body)
        }

    /**
     * GET /api/v1/contacts/import/history/{id} (issue #2463/#2464) — one run with its stored
     * per-row issues (skipped or failed rows and their reasons). A missing or foreign id is a 404.
     */
    suspend fun getImportRun(id: Long): Result<ImportRunDetail> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/import/history/$id") { _, body ->
            moshi.adapter(ImportRunDetail::class.java).fromJson(body)
        }

    // M15: contact sharing (P1) — the backend endpoints have served web since
    // P1 shipped; this closes the missing Android client surface (the ticket's
    // 7-endpoint diff against ApiClient).

    /** GET /api/v1/contact-shares/incoming — shares offered TO the current user, cursor-paginated. */
    suspend fun listIncomingContactShares(
        cursor: String? = null,
        limit: Int? = null
    ): Result<ContactSharesPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$CONTACT_SHARES_PATH/incoming".toHttpUrl().newBuilder()
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ContactSharesPage::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/contact-shares/outgoing — shares the current user has sent, cursor-paginated. */
    suspend fun listOutgoingContactShares(
        cursor: String? = null,
        limit: Int? = null
    ): Result<ContactSharesPage> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$CONTACT_SHARES_PATH/outgoing".toHttpUrl().newBuilder()
        cursor?.let { urlBuilder.addQueryParameter("cursor", it) }
        limit?.let { urlBuilder.addQueryParameter("limit", it.toString()) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(ContactSharesPage::class.java).fromJson(body)
        }
    }

    /** POST /api/v1/contact-shares — offers a filtered one-time copy; wrapped `{ message, contact_share }`. */
    suspend fun createContactShare(input: ContactShareInput): Result<ContactShare> =
        executePost(CONTACT_SHARES_PATH, input) { _, body ->
            moshi.adapter(CreateContactShareResponse::class.java).fromJson(body)?.contactShare
        }

    /**
     * POST /api/v1/contact-shares/{id}/accept — PREVIEW-ONLY: runs the share's
     * payload through the import pipeline and returns an ImportPreviewResponse
     * with duplicate matches. Does NOT change the share's status (that is
     * [confirmContactShare]'s job). The recipient picks add/update/skip per
     * row from this preview, then confirms.
     */
    suspend fun acceptContactShare(id: String): Result<ImportPreviewResponse> =
        executePostEmpty("$CONTACT_SHARES_PATH/$id/accept") { _, body ->
            moshi.adapter(ImportPreviewResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/contact-shares/{id}/confirm — finalizes an accepted share with the chosen per-row actions. */
    suspend fun confirmContactShare(
        id: String,
        request: ImportConfirmRequest
    ): Result<ImportResult> = executePost("$CONTACT_SHARES_PATH/$id/confirm", request) { _, body ->
        moshi.adapter(ImportResult::class.java).fromJson(body)
    }

    /** POST /api/v1/contact-shares/{id}/decline — flips a pending share to declined. */
    suspend fun declineContactShare(id: String): Result<Unit> =
        executePostEmpty("$CONTACT_SHARES_PATH/$id/decline") { _, _ -> Unit }

    // --- Standing shares (ADR 0042 decision 12, issue #2293). The server marks every response
    // `Cache-Control: no-store` with no ETag and this client configures no HTTP cache, so a grant
    // read is never replayed from disk; nothing here is mirrored into Room.

    /** GET /api/v1/share-grants/incoming — pending and active grants offered TO the caller. */
    suspend fun listIncomingShareGrants(
        cursor: String? = null,
        limit: Int? = null
    ): Result<IncomingShareGrantsPage> =
        executeGet(shareGrantListUrl("incoming", cursor, limit)) { _, body ->
            moshi.adapter(IncomingShareGrantsPage::class.java).fromJson(body)
        }

    /** GET /api/v1/share-grants/outgoing — grants the caller has issued, any status. */
    suspend fun listOutgoingShareGrants(
        cursor: String? = null,
        limit: Int? = null
    ): Result<OutgoingShareGrantsPage> =
        executeGet(shareGrantListUrl("outgoing", cursor, limit)) { _, body ->
            moshi.adapter(OutgoingShareGrantsPage::class.java).fromJson(body)
        }

    private fun shareGrantListUrl(role: String, cursor: String?, limit: Int?): String {
        val builder = "$PLACEHOLDER_ORIGIN$SHARE_GRANTS_PATH/$role".toHttpUrl().newBuilder()
        cursor?.let { builder.addQueryParameter("cursor", it) }
        limit?.let { builder.addQueryParameter("limit", it.toString()) }
        return builder.build().toString()
    }

    /** POST /api/v1/share-grants — issue a standing grant (starts `pending`). */
    suspend fun createShareGrant(input: ShareGrantInput): Result<OutgoingShareGrant> =
        executePost(SHARE_GRANTS_PATH, input) { _, body ->
            moshi.adapter(OutgoingShareGrantResponse::class.java).fromJson(body)?.shareGrant
        }

    /**
     * PATCH /api/v1/share-grants/{id} — only `expires_at` and a narrowing `sections` list; the
     * server answers 409 `share_grant_widening_refused` for a wider list. [revision] rides in
     * `If-Match` (ADR 0008).
     */
    suspend fun updateShareGrant(
        id: String,
        patch: ShareGrantPatch,
        revision: Int?
    ): Result<OutgoingShareGrant> {
        // An absent field and an explicit null differ (null clears the expiry), so the body is
        // built field by field rather than from a nullable data class.
        val fields = linkedMapOf<String, Any?>()
        if (patch.clearExpiry) {
            fields["expires_at"] = null
        } else if (patch.expiresAt != null) {
            fields["expires_at"] = patch.expiresAt
        }
        patch.sections?.let { fields["sections"] = it }
        val json = moshi.adapter<Map<String, Any?>>(
            Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        ).serializeNulls().toJson(fields)
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$SHARE_GRANTS_PATH/$id".toHttpUrl())
            .patch(json.toRequestBody(jsonMediaType))
            .withIfMatch(revision)
            .build()
        return execute(request) { _, body ->
            moshi.adapter(OutgoingShareGrantResponse::class.java).fromJson(body)?.shareGrant
        }
    }

    /** POST /api/v1/share-grants/{id}/accept — pending to active (recipient). */
    suspend fun acceptShareGrant(id: String): Result<IncomingShareGrant> =
        recipientShareGrantAction(id, "accept")

    /** POST /api/v1/share-grants/{id}/leave — stop receiving an active or pending grant. */
    suspend fun leaveShareGrant(id: String): Result<IncomingShareGrant> =
        recipientShareGrantAction(id, "leave")

    /** POST /api/v1/share-grants/{id}/decline — [block] also blocks the sender (ADR 0042 decision 8). */
    suspend fun declineShareGrant(id: String, block: Boolean): Result<IncomingShareGrant> =
        if (block) {
            executePost(
                "$SHARE_GRANTS_PATH/$id/decline",
                ShareGrantDeclineInput(block = true)
            ) { _, body ->
                moshi.adapter(IncomingShareGrantResponse::class.java).fromJson(body)?.shareGrant
            }
        } else {
            recipientShareGrantAction(id, "decline")
        }

    private suspend fun recipientShareGrantAction(
        id: String,
        action: String
    ): Result<IncomingShareGrant> = executePostEmpty("$SHARE_GRANTS_PATH/$id/$action") { _, body ->
        moshi.adapter(IncomingShareGrantResponse::class.java).fromJson(body)?.shareGrant
    }

    /** POST /api/v1/share-grants/{id}/revoke — end a grant (owner). Already-seen data cannot be recalled. */
    suspend fun revokeShareGrant(id: String): Result<OutgoingShareGrant> =
        ownerShareGrantAction(id, "revoke")

    /** POST /api/v1/share-grants/{id}/reconfirm — release sections withheld after a sensitivity change. */
    suspend fun reconfirmShareGrant(id: String): Result<OutgoingShareGrant> =
        ownerShareGrantAction(id, "reconfirm")

    private suspend fun ownerShareGrantAction(
        id: String,
        action: String
    ): Result<OutgoingShareGrant> = executePostEmpty("$SHARE_GRANTS_PATH/$id/$action") { _, body ->
        moshi.adapter(OutgoingShareGrantResponse::class.java).fromJson(body)?.shareGrant
    }

    /**
     * DELETE /api/v1/share-grants/{id} — owner-only dismiss of an ended (declined, expired or
     * revoked) grant from Shared by me (issue #2742). 204 on success; 409 `share_grant_not_ended`
     * for a live grant; the identical 404 for an unknown, someone else's or already removed id
     * (a caller treats that 404 after Remove as already done).
     */
    suspend fun deleteShareGrant(id: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$SHARE_GRANTS_PATH/$id")

    /** GET /api/v1/share-grants/{id}/content — the one recipient read route, resolved per request. */
    suspend fun getShareGrantContent(id: String): Result<ShareGrantContent> =
        executeGet("$PLACEHOLDER_ORIGIN$SHARE_GRANTS_PATH/$id/content") { _, body ->
            moshi.adapter(ShareGrantContentResponse::class.java).fromJson(body)?.content
        }

    /**
     * GET /api/v1/export/jscontact for one contact and the chosen [sections] (issue #2519): what a
     * standing share of those sections would expose today, as the preview on the Share screen.
     * `include_sensitive` is never sent, so the server leaves private and secret items out, exactly
     * as it does for a standing grant read. The card is a generic map (see [ShareGrantContent]); an
     * unknown contact yields an empty map.
     */
    suspend fun previewContactJsContact(
        vcardUid: String,
        sections: List<String>
    ): Result<Map<String, Any?>> {
        val url = "$PLACEHOLDER_ORIGIN$EXPORT_JSCONTACT_PATH".toHttpUrl().newBuilder()
            .addQueryParameter("vcard_uid", vcardUid)
            .addQueryParameter("sections", sections.joinToString(","))
            .build()
            .toString()
        return executeGet(url) { _, body ->
            val cards = moshi.adapter<List<Map<String, Any?>>>(
                Types.newParameterizedType(
                    List::class.java,
                    Types.newParameterizedType(
                        Map::class.java,
                        String::class.java,
                        Any::class.java
                    )
                )
            ).fromJson(body)
            cards?.firstOrNull() ?: emptyMap()
        }
    }

    /** GET /api/v1/share-grants/blocks — senders the caller has blocked. */
    suspend fun listShareBlocks(): Result<List<ShareBlock>> =
        executeGet("$PLACEHOLDER_ORIGIN$SHARE_GRANTS_PATH/blocks") { _, body ->
            moshi.adapter(ShareBlocksResponse::class.java).fromJson(body)?.blocks
        }

    /** POST /api/v1/share-grants/blocks — block a sender after accepting; idempotent (issue #2745). */
    suspend fun blockShareSender(userId: Long): Result<ShareBlock> =
        executePost("$SHARE_GRANTS_PATH/blocks", ShareBlockInput(userId)) { _, body ->
            moshi.adapter(ShareBlockResponse::class.java).fromJson(body)?.block
        }

    /** DELETE /api/v1/share-grants/blocks/{user_id} — unblock a sender. */
    suspend fun deleteShareBlock(userId: Long): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$SHARE_GRANTS_PATH/blocks/$userId")

    /** GET /api/v1/share-grants/notifications — the in-app pending badge and unread notices. */
    suspend fun getShareGrantNotifications(): Result<ShareGrantNotifications> =
        executeGet("$PLACEHOLDER_ORIGIN$SHARE_GRANTS_PATH/notifications") { _, body ->
            moshi.adapter(ShareGrantNotifications::class.java).fromJson(body)
        }

    /** POST /api/v1/share-grants/notifications/read — mark the caller's notices read. */
    suspend fun markShareGrantNotificationsRead(): Result<Unit> =
        executePostEmpty("$SHARE_GRANTS_PATH/notifications/read") { _, _ -> Unit }

    /**
     * GET /api/v1/users/directory[?q=] — id + username of the other users, for the recipient
     * picker. [query] is the typed username prefix: a server running SHARE_DIRECTORY_MODE=search
     * needs 3+ characters of it, while one in the default `all` mode (and any older server,
     * which never reads `q`) ignores it and lists everyone. A blank query sends no parameter.
     */
    suspend fun getUserDirectory(query: String = ""): Result<List<UserDirectoryEntry>> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$USERS_PATH/directory".toHttpUrl().newBuilder()
        query.trim().takeIf { it.isNotEmpty() }?.let { urlBuilder.addQueryParameter("q", it) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(UserDirectoryResponse::class.java).fromJson(body)?.users
        }
    }

    // --- Admin user management (issue #348) — the five admin-group routes in
    // backend/routes/routes.go; the caller must be an admin or every one of
    // these 403s server-side.

    /** GET /api/v1/admin/users?page=&limit= — paginated, id-ASC user list. */
    suspend fun listUsers(page: Int = 1, limit: Int = 100): Result<AdminUsersListResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$ADMIN_USERS_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("page", page.toString())
        urlBuilder.addQueryParameter("limit", limit.toString())
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(AdminUsersListResponse::class.java).fromJson(body)
        }
    }

    /** POST /api/v1/admin/users — 201 with the bare AdminUser. */
    suspend fun createUser(input: AdminUserCreateInput): Result<AdminUser> =
        executePost(ADMIN_USERS_PATH, input) { _, body ->
            moshi.adapter(AdminUser::class.java).fromJson(body)
        }

    /** GET /api/v1/admin/users/{id} — a single user. */
    suspend fun getUser(id: Int): Result<AdminUser> =
        executeGet("$PLACEHOLDER_ORIGIN$ADMIN_USERS_PATH/$id") { _, body ->
            moshi.adapter(AdminUser::class.java).fromJson(body)
        }

    /** PATCH /api/v1/admin/users/{id} — the bare updated AdminUser. */
    suspend fun updateUser(id: Int, input: AdminUserUpdateInput): Result<AdminUser> =
        executePatch("$PLACEHOLDER_ORIGIN$ADMIN_USERS_PATH/$id", input) { _, body ->
            moshi.adapter(AdminUser::class.java).fromJson(body)
        }

    /** DELETE /api/v1/admin/users/{id} — removes the account and all its data (hard, T26). */
    suspend fun deleteUser(id: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$ADMIN_USERS_PATH/$id")

    /**
     * POST /api/v1/admin/users/{id}/reset-2fa — operator-side recovery for a locked-out
     * user (issue #596, backend #592/#593): disables TOTP, removes passkeys, deletes
     * recovery codes and ends the target's sessions. Idempotent; 200 with the bare AdminUser.
     */
    suspend fun resetUserTwoFactor(id: Int): Result<AdminUser> =
        executePostEmpty("$ADMIN_USERS_PATH/$id/reset-2fa") { _, body ->
            moshi.adapter(AdminUser::class.java).fromJson(body)
        }

    // --- Audit trail (M16, mirroring web's AuditPage over T18/T60's backend) ---

    /**
     * GET /audit — the caller's immutable event log, newest first, with
     * server-side entity_type/entity_id filters (the backend does all the
     * IDOR gating). [limit] is the window (default 100, max 500); the API has
     * no cursor, so "load more" re-fetches with a larger limit.
     */
    suspend fun getAuditEvents(
        entityType: String? = null,
        entityId: String? = null,
        limit: Int = 100
    ): Result<AuditEventsResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$AUDIT_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("limit", limit.toString())
        entityType?.takeIf { it.isNotBlank() }?.let {
            urlBuilder.addQueryParameter(
                "entity_type",
                it
            )
        }
        entityId?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("entity_id", it) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(AuditEventsResponse::class.java).fromJson(body)
        }
    }

    /**
     * POST /audit/:id/undo — reverts a contact-update event from its before
     * snapshot. Backend rejects every other entity / a delete event with 400,
     * and 410 once the event has aged past AUDIT_RETENTION_DAYS.
     */
    suspend fun undoAuditEvent(id: Long): Result<AuditUndoResponse> =
        executePostEmpty("$AUDIT_PATH/$id/undo") { _, body ->
            moshi.adapter(AuditUndoResponse::class.java).fromJson(body)
        }

    // --- Contact trash (issue #2002, ADR 0037) ---

    /** GET /trash/contacts — the caller's restorable deleted contacts, newest deletion first. */
    suspend fun getTrashedContacts(page: Int = 1, limit: Int = 25): Result<TrashListResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$TRASH_CONTACTS_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("page", page.toString())
        urlBuilder.addQueryParameter("limit", limit.toString())
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(TrashListResponse::class.java).fromJson(body)
        }
    }

    /**
     * GET /trash/entities — the caller's restorable deleted organisations, places and pets (and
     * merge losers), newest deletion first. Restore goes through [restoreEntity]; entities have
     * no purge endpoint.
     */
    suspend fun getTrashedEntities(
        page: Int = 1,
        limit: Int = 25
    ): Result<TrashEntityListResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$TRASH_ENTITIES_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("page", page.toString())
        urlBuilder.addQueryParameter("limit", limit.toString())
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(TrashEntityListResponse::class.java).fromJson(body)
        }
    }

    /**
     * POST /trash/contacts/{id}/restore — a 409 means a live contact already uses the trashed
     * contact's UID (nothing changed); a 404 means it is not in the caller's trash.
     */
    suspend fun restoreTrashedContact(id: Int): Result<TrashRestoreResponse> =
        executePostEmpty("$TRASH_CONTACTS_PATH/$id/restore") { _, body ->
            moshi.adapter(TrashRestoreResponse::class.java).fromJson(body)
        }

    /** DELETE /trash/contacts/{id} — permanently deletes one trashed contact. */
    suspend fun purgeTrashedContact(id: Int): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$TRASH_CONTACTS_PATH/$id")

    /** DELETE /trash/contacts — empties the caller's trash; returns how many were purged. */
    suspend fun emptyTrash(): Result<Int> =
        executeDelete("$PLACEHOLDER_ORIGIN$TRASH_CONTACTS_PATH") { _, body ->
            moshi.adapter(TrashPurgeResponse::class.java).fromJson(body)?.purged
        }

    // --- System events (issue #424 — the operational-event timeline) ---

    /**
     * GET /admin/system-events — the operational-event timeline, newest first,
     * with server-side component / severity / event_type / correlation_id
     * filters. Admin-only and instance-wide (not user-scoped). [limit] is the
     * window (default 100, max 500); the API has no cursor. [ids] is the
     * exact-row drill-down from an error-aggregation bucket (issue #426), sent
     * comma-separated; the backend caps it at 500.
     */
    suspend fun getSystemEvents(
        component: String? = null,
        severity: String? = null,
        eventType: String? = null,
        correlationId: String? = null,
        ids: List<Long>? = null,
        limit: Int = 100
    ): Result<SystemEventsResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$ADMIN_SYSTEM_EVENTS_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("limit", limit.toString())
        component?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("component", it) }
        severity?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("severity", it) }
        eventType?.takeIf { it.isNotBlank() }?.let {
            urlBuilder.addQueryParameter(
                "event_type",
                it
            )
        }
        correlationId?.takeIf { it.isNotBlank() }
            ?.let { urlBuilder.addQueryParameter("correlation_id", it) }
        ids?.takeIf { it.isNotEmpty() }
            ?.let { urlBuilder.addQueryParameter("ids", it.joinToString(",")) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(SystemEventsResponse::class.java).fromJson(body)
        }
    }

    /**
     * GET /admin/error-aggregation — operational failures over a rolling window
     * bucketed by cause (issue #426): one bucket per (component, normalized
     * error) with its count, whether it recurs, first/last seen, a sample raw
     * error, and the exact system_events ids behind it. Admin-only,
     * instance-wide; the server derives it from the operational-event stream.
     */
    suspend fun getErrorAggregation(windowHours: Int = 24): Result<ErrorAggregationResponse> {
        val url = "$PLACEHOLDER_ORIGIN$ADMIN_ERROR_AGGREGATION_PATH".toHttpUrl().newBuilder()
            .addQueryParameter("window_hours", windowHours.toString())
            .build().toString()
        return executeGet(url) { _, body ->
            moshi.adapter(ErrorAggregationResponse::class.java).fromJson(body)
        }
    }

    /**
     * GET /admin/subsystem-health — the per-subsystem last-known-good state
     * (issue #427): for each subsystem its current status, last attempt /
     * success / failure, the first failure of the current incident, and the
     * consecutive-failure count. Admin-only, instance-wide, no parameters; the
     * server derives it from the operational-event stream.
     */
    suspend fun getSubsystemHealth(): Result<SubsystemHealthResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$ADMIN_SUBSYSTEM_HEALTH_PATH") { _, body ->
            moshi.adapter(SubsystemHealthResponse::class.java).fromJson(body)
        }

    /**
     * GET /admin/system-status — the composite operational snapshot (issue #3903): overall
     * health, the per-facet deep-health breakdown, build identity, uptime, migration state,
     * config read-back, SQLite facts, storage sizing/growth and the opt-in update check.
     * Admin-only, instance-wide, read-only.
     */
    suspend fun getSystemStatus(): Result<SystemStatusResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$ADMIN_SYSTEM_STATUS_PATH") { _, body ->
            moshi.adapter(SystemStatusResponse::class.java).fromJson(body)
        }

    /**
     * GET /admin/job-runs — background-job run history (issue #391), newest
     * first, with optional server-side job_name / result / since / until
     * filters. Admin-only, instance-wide. [limit] defaults to 100, max 500.
     */
    suspend fun getJobRuns(
        jobName: String? = null,
        result: String? = null,
        since: String? = null,
        until: String? = null,
        limit: Int = 100
    ): Result<JobRunsResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$ADMIN_JOB_RUNS_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("limit", limit.toString())
        jobName?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("job_name", it) }
        result?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("result", it) }
        since?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("since", it) }
        until?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("until", it) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(JobRunsResponse::class.java).fromJson(body)
        }
    }

    /**
     * GET /admin/job-runs/health — the folded per-job run health (issue #391):
     * for each known background job its status, last run / success / failure,
     * the consecutive-failure run and its first-failure time, and an avg/max
     * duration trend. Admin-only, instance-wide, no parameters; the server
     * derives it from the job_runs history.
     */
    suspend fun getJobRunHealth(): Result<JobRunHealthResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$ADMIN_JOB_RUNS_HEALTH_PATH") { _, body ->
            moshi.adapter(JobRunHealthResponse::class.java).fromJson(body)
        }

    // M14: the ego-centric network graph. `GET /graph/connections` (T10's
    // traversal) returns names already resolved and inverses already applied,
    // so this client needs no name resolution of its own — the design decision
    // that makes the mobile view a list rather than a force-graph.

    /**
     * GET /api/v1/graph/connections — every contact reachable from [from] (a
     * Contact.VCardUID, NOT a numeric id) within [depth] hops, each carrying
     * its resolved relation chain. [relation] accepts a canonical token or a
     * registry synonym (e.g. `"brother"` → `sibling_of`) and is passed through
     * verbatim — the server resolves it, an unresolvable value yields an empty
     * chain set rather than an error.
     */
    suspend fun getConnections(
        from: String,
        depth: Int? = null,
        relation: String? = null
    ): Result<GraphConnectionsResponse> {
        val urlBuilder = "$PLACEHOLDER_ORIGIN$GRAPH_CONNECTIONS_PATH".toHttpUrl().newBuilder()
        urlBuilder.addQueryParameter("from", from)
        depth?.let { urlBuilder.addQueryParameter("depth", it.toString()) }
        relation?.takeIf { it.isNotBlank() }?.let { urlBuilder.addQueryParameter("relation", it) }
        return executeGet(urlBuilder.build().toString()) { _, body ->
            moshi.adapter(GraphConnectionsResponse::class.java).fromJson(body)
        }
    }

    // --- Reusable entities (issue #2302, ADR 0043) ---

    /**
     * GET /api/v1/entities — one page; [cursor] is the previous page's `next_cursor`. [sortByName]
     * sends `sort=name&order=asc` (A to Z; the server's `order` default is desc, issue #2630).
     * The cursor is sort-specific, so a caller pages with one value of [sortByName] throughout; a
     * server that predates the parameters ignores them and keeps its last-modified order.
     */
    suspend fun listEntities(
        kind: String? = null,
        q: String? = null,
        sensitivity: String? = null,
        cursor: String? = null,
        limit: Int? = null,
        sortByName: Boolean = false
    ): Result<EntityListResponse> {
        val builder = "$PLACEHOLDER_ORIGIN$ENTITIES_PATH".toHttpUrl().newBuilder()
        kind?.takeIf { it.isNotBlank() }?.let { builder.addQueryParameter("kind", it) }
        q?.takeIf { it.isNotBlank() }?.let { builder.addQueryParameter("q", it) }
        sensitivity?.takeIf { it.isNotBlank() }?.let {
            builder.addQueryParameter(
                "sensitivity",
                it
            )
        }
        cursor?.takeIf { it.isNotBlank() }?.let { builder.addQueryParameter("cursor", it) }
        limit?.let { builder.addQueryParameter("limit", it.toString()) }
        if (sortByName) {
            builder.addQueryParameter("sort", "name")
            builder.addQueryParameter("order", "asc")
        }
        return executeGet(builder.build().toString()) { _, body ->
            moshi.adapter(EntityListResponse::class.java).fromJson(body)
        }
    }

    /** GET /api/v1/entities/{id} - the entity plus `link_count` / `projection_count`. */
    suspend fun getEntity(id: String): Result<Entity> =
        executeGet("$PLACEHOLDER_ORIGIN$ENTITIES_PATH/$id") { _, body ->
            moshi.adapter(Entity::class.java).fromJson(body)
        }

    /** POST /api/v1/entities - raw (unwrapped) 201 entity. */
    suspend fun createEntity(input: EntityInput): Result<Entity> =
        executePost(ENTITIES_PATH, input) { _, body ->
            moshi.adapter(Entity::class.java).fromJson(body)
        }

    /** PUT /api/v1/entities/{id} - full replace of name/core/sensitivity; `If-Match` per ADR 0008. */
    suspend fun updateEntity(
        id: String,
        input: EntityInput,
        ifMatchRevision: Int? = null
    ): Result<Entity> =
        executePut("$PLACEHOLDER_ORIGIN$ENTITIES_PATH/$id", input, ifMatchRevision) { _, body ->
            moshi.adapter(Entity::class.java).fromJson(body)
        }

    /** DELETE /api/v1/entities/{id} - soft delete cascading to its links; returns the counts. */
    suspend fun deleteEntity(
        id: String,
        ifMatchRevision: Int? = null
    ): Result<EntityDeleteResponse> =
        executeDelete("$PLACEHOLDER_ORIGIN$ENTITIES_PATH/$id", ifMatchRevision) { _, body ->
            moshi.adapter(EntityDeleteResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/entities/{id}/restore - revives the entity and the links of its delete batch. */
    suspend fun restoreEntity(id: String): Result<EntityRestoreResponse> =
        executePostEmpty("$ENTITIES_PATH/$id/restore") { _, body ->
            moshi.adapter(EntityRestoreResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/entities/{loserId}/merge - merges the loser into `input.into`. */
    suspend fun mergeEntity(loserId: String, input: EntityMergeInput): Result<EntityMergeResponse> =
        executePost("$ENTITIES_PATH/$loserId/merge", input) { _, body ->
            moshi.adapter(EntityMergeResponse::class.java).fromJson(body)
        }

    /** GET /api/v1/entities/suggestions?mode=pairs - candidate duplicate pairs of one kind. */
    suspend fun listEntitySuggestions(kind: String? = null): Result<EntitySuggestionsResponse> {
        val builder = "$PLACEHOLDER_ORIGIN$ENTITIES_PATH/suggestions".toHttpUrl().newBuilder()
        kind?.takeIf { it.isNotBlank() }?.let { builder.addQueryParameter("kind", it) }
        builder.addQueryParameter("mode", "pairs")
        return executeGet(builder.build().toString()) { _, body ->
            moshi.adapter(EntitySuggestionsResponse::class.java).fromJson(body)
        }
    }

    /**
     * GET /api/v1/entities/suggestions?mode=contact_values - groups of equal organisation / address
     * values on the contacts, for the create-from-contacts helper (#2299). [kind] is
     * `organisation` or `place`; [cursor] pages on. Read-only and idempotent.
     */
    suspend fun listEntityValueGroups(
        kind: String,
        cursor: String? = null
    ): Result<EntitySuggestionsResponse> {
        val builder = "$PLACEHOLDER_ORIGIN$ENTITIES_PATH/suggestions".toHttpUrl().newBuilder()
        builder.addQueryParameter("kind", kind)
        builder.addQueryParameter("mode", "contact_values")
        cursor?.takeIf { it.isNotBlank() }?.let { builder.addQueryParameter("cursor", it) }
        return executeGet(builder.build().toString()) { _, body ->
            moshi.adapter(EntitySuggestionsResponse::class.java).fromJson(body)
        }
    }

    /**
     * POST /api/v1/entities/from-contacts - creates one entity per confirmed group and links the
     * chosen contacts; groups that went stale come back in `skipped`, not as an error.
     */
    suspend fun createEntitiesFromContacts(
        input: EntityFromContactsInput
    ): Result<EntityFromContactsResponse> = executePost(
        "$ENTITIES_PATH/from-contacts",
        input
    ) { _, body ->
        moshi.adapter(EntityFromContactsResponse::class.java).fromJson(body)
    }

    /** POST /api/v1/entities/suggestions/dismiss - hides the pair for good (merge never needed). */
    suspend fun dismissEntitySuggestion(
        entityA: String,
        entityB: String
    ): Result<EntityDismissResponse> = executePost(
        "$ENTITIES_PATH/suggestions/dismiss",
        EntityDismissInput(entityA, entityB)
    ) { _, body ->
        moshi.adapter(EntityDismissResponse::class.java).fromJson(body)
    }

    /** GET /api/v1/entities/{id}/contacts - the live links with role, period and primary flag. */
    suspend fun listEntityContacts(id: String): Result<List<EntityContactLink>> =
        executeGet("$PLACEHOLDER_ORIGIN$ENTITIES_PATH/$id/contacts") { _, body ->
            moshi.adapter(EntityContactsResponse::class.java).fromJson(body)?.contacts.orEmpty()
        }

    /** GET /api/v1/entities/{id}/field-values. */
    suspend fun listEntityFieldValues(id: String): Result<ContactFieldValuesResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$ENTITIES_PATH/$id/field-values") { _, body ->
            moshi.adapter(ContactFieldValuesResponse::class.java).fromJson(body)
        }

    /** PUT /api/v1/entities/{id}/field-values - full replace, like the contact route. */
    suspend fun replaceEntityFieldValues(
        id: String,
        input: ContactFieldValuesInput
    ): Result<ContactFieldValuesResponse> =
        executePut("$PLACEHOLDER_ORIGIN$ENTITIES_PATH/$id/field-values", input) { _, body ->
            moshi.adapter(ContactFieldValuesResponse::class.java).fromJson(body)
        }

    /** GET /api/v1/contacts/{id}/entity-links. */
    suspend fun listContactEntityLinks(contactId: Int): Result<List<ContactEntityLink>> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/entity-links") { _, body ->
            moshi.adapter(ContactEntityLinksResponse::class.java).fromJson(body)?.links.orEmpty()
        }

    /** POST /api/v1/contacts/{id}/entity-links - raw 201 link. */
    suspend fun createContactEntityLink(
        contactId: Int,
        input: ContactEntityLinkInput
    ): Result<ContactEntityLink> =
        executePost("$CONTACTS_PATH/$contactId/entity-links", input) { _, body ->
            moshi.adapter(ContactEntityLink::class.java).fromJson(body)
        }

    /** PUT /api/v1/contacts/{id}/entity-links/{linkId} - edits role/dates/primary/sensitivity. */
    suspend fun updateContactEntityLink(
        contactId: Int,
        linkId: String,
        input: ContactEntityLinkInput,
        ifMatchRevision: Int? = null
    ): Result<ContactEntityLink> = executePut(
        "$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/entity-links/$linkId",
        input,
        ifMatchRevision
    ) { _, body ->
        moshi.adapter(ContactEntityLink::class.java).fromJson(body)
    }

    /** DELETE /api/v1/contacts/{id}/entity-links/{linkId} - soft delete; the entity is kept. */
    suspend fun deleteContactEntityLink(contactId: Int, linkId: String): Result<Unit> =
        executeDelete("$PLACEHOLDER_ORIGIN$CONTACTS_PATH/$contactId/entity-links/$linkId")

    /** POST /api/v1/contacts/{id}/entity-links/{linkId}/adopt - copies the value into the contact. */
    suspend fun adoptContactEntityLink(
        contactId: Int,
        linkId: String
    ): Result<ContactEntityLinkAdoptResponse> =
        executePostEmpty("$CONTACTS_PATH/$contactId/entity-links/$linkId/adopt") { _, body ->
            moshi.adapter(ContactEntityLinkAdoptResponse::class.java).fromJson(body)
        }

    /** POST /api/v1/contacts/{id}/entity-links/from-existing - links one of the contact's own values. */
    suspend fun linkContactEntityFromExisting(
        contactId: Int,
        input: ContactEntityLinkFromExistingInput
    ): Result<ContactEntityLinkFromExistingResponse> =
        executePost("$CONTACTS_PATH/$contactId/entity-links/from-existing", input) { _, body ->
            moshi.adapter(ContactEntityLinkFromExistingResponse::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/graph?from=&depth=&include_entities=true - the display-only entity overlay
     * (ADR 0043 decision 2). Never fed to traversal; the default `/graph` response is untouched
     * because this is the only caller that sets `include_entities`.
     */
    suspend fun getGraphWithEntities(
        from: String,
        depth: Int? = null
    ): Result<GraphEntitiesResponse> {
        val builder = "$PLACEHOLDER_ORIGIN$GRAPH_PATH".toHttpUrl().newBuilder()
        builder.addQueryParameter("from", from)
        depth?.let { builder.addQueryParameter("depth", it.toString()) }
        builder.addQueryParameter("include_entities", "true")
        return executeGet(builder.build().toString()) { _, body ->
            moshi.adapter(GraphEntitiesResponse::class.java).fromJson(body)
        }
    }

    // ADR 0031 / issue #1287: the contact map.

    /**
     * GET /api/v1/config/map — public, unauthenticated: the MapLibre style JSON
     * URL (`MAP_TILE_STYLE_URL`, defaulting to OpenFreeMap).
     */
    suspend fun getMapConfig(): Result<MapConfig> =
        executeGet("$PLACEHOLDER_ORIGIN$MAP_CONFIG_PATH") { _, body ->
            moshi.adapter(MapConfig::class.java).fromJson(body)
        }

    /**
     * GET /api/v1/contacts/map — every plottable address of the caller's own
     * non-archived contacts. Not sensitivity-gated (ADR 0031 section 3).
     */
    suspend fun getContactMap(): Result<ContactMapResponse> =
        executeGet("$PLACEHOLDER_ORIGIN$CONTACT_MAP_PATH") { _, body ->
            moshi.adapter(ContactMapResponse::class.java).fromJson(body)
        }

    /**
     * POST /api/v1/contacts/{id}/addresses/geocode — one explicit, stateless
     * lookup for an address draft (never bulk). The server returns the
     * coordinate without storing it, so an unsaved or edited address can be
     * geocoded and Discard leaves the server untouched. A private/secret address
     * is refused with 400 by the server (we never send `include_sensitive`); the
     * UI blocks it before it gets here. 404 when the instance has no geocoder
     * (e.g. embedded).
     */
    suspend fun geocodeAddressDraft(
        contactId: Int,
        draft: GeocodeDraftRequest
    ): Result<GeocodeDraftResponse> =
        executePost("$API_V1/contacts/$contactId/addresses/geocode", draft) { _, body ->
            moshi.adapter(GeocodeDraftResponse::class.java).fromJson(body)
        }

    private suspend fun <T> executeGet(
        url: String,
        callTimeoutSeconds: Long? = null,
        mapper: (okhttp3.Response, String) -> T?
    ): Result<T> {
        val request = Request.Builder().url(url).get().build()
        return execute(request, callTimeoutSeconds = callTimeoutSeconds, mapper = mapper)
    }

    private suspend fun <T> executePost(
        path: String,
        body: Any,
        idempotencyKey: String? = null,
        readTimeoutSeconds: Long? = null,
        oneShot: Boolean = false,
        mapper: (okhttp3.Response, String) -> T?
    ): Result<T> {
        val json = body.toJsonBody()
        val requestBuilder = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$path".toHttpUrl())
            .post(if (oneShot) OneShotBody(json) else json)
        // CON-04/ADR-0010 (issue #479): an outbox-sync retry must be recognized as one by the
        // server. The key is per logical operation, generated once when the row is recorded.
        if (idempotencyKey != null) {
            requestBuilder.addHeader(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
        }
        return execute(requestBuilder.build(), readTimeoutSeconds, mapper = mapper)
    }

    private suspend fun <T> executePostEmpty(
        path: String,
        readTimeoutSeconds: Long? = null,
        oneShot: Boolean = false,
        mapper: (okhttp3.Response, String) -> T?
    ): Result<T> {
        val empty = ByteArray(0).toRequestBody(null)
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$path".toHttpUrl())
            .post(if (oneShot) OneShotBody(empty) else empty)
            .build()
        return execute(request, readTimeoutSeconds, mapper = mapper)
    }

    private suspend fun <T> executePut(
        url: String,
        body: Any,
        ifMatchRevision: Int? = null,
        mapper: (okhttp3.Response, String) -> T?
    ): Result<T> {
        val request = Request.Builder()
            .url(url.toHttpUrl())
            .put(body.toJsonBody())
            .withIfMatch(ifMatchRevision)
            .build()
        return execute(request, mapper = mapper)
    }

    private suspend fun <T> executePatch(
        url: String,
        body: Any,
        // A Unit result for callers that ignore the body; T is Unit there.
        @Suppress("UNCHECKED_CAST")
        mapper: (okhttp3.Response, String) -> T? = { _, _ -> Unit as T }
    ): Result<T> {
        val request = Request.Builder()
            .url(url.toHttpUrl())
            .patch(body.toJsonBody())
            .build()
        return execute(request, mapper = mapper)
    }

    private suspend fun <T> executePatchEmpty(
        url: String,
        mapper: (okhttp3.Response, String) -> T?
    ): Result<T> {
        val request = Request.Builder()
            .url(url.toHttpUrl())
            .patch(ByteArray(0).toRequestBody(null))
            .build()
        return execute(request, mapper = mapper)
    }

    private suspend fun <T> executeMultipartUpload(
        path: String,
        fieldName: String,
        fileName: String,
        mediaType: String,
        fileBytes: ByteArray,
        idempotencyKey: String? = null,
        mapper: (okhttp3.Response, String) -> T?
    ): Result<T> {
        // The server fingerprints a keyed request by its raw body (ADR 0010), and
        // OkHttp picks a random multipart boundary per builder — so a retry of the
        // "same" upload would hash differently and be refused as key reuse. A
        // boundary derived from the key makes every retry byte-identical.
        val body = (
            if (idempotencyKey != null) {
                MultipartBody.Builder(
                    boundaryFor(idempotencyKey)
                )
            } else {
                MultipartBody.Builder()
            }
            )
            .setType(MultipartBody.FORM)
            .addFormDataPart(fieldName, fileName, fileBytes.toRequestBody(mediaType.toMediaType()))
            .build()
        val request = Request.Builder()
            .url("$PLACEHOLDER_ORIGIN$path".toHttpUrl())
            .post(body)
        if (idempotencyKey != null) request.addHeader(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
        return execute(request.build(), mapper = mapper)
    }

    /** A valid (<= 70 chars, token-safe) multipart boundary determined by [idempotencyKey]. */
    private fun boundaryFor(idempotencyKey: String): String =
        "mycorrhizal-" + idempotencyKey.filter { it.isLetterOrDigit() || it == '-' }.take(
            MAX_BOUNDARY_KEY_CHARS
        )

    /**
     * ADR 0008 / issue #1665: attach `If-Match: "<revision>"` (a quoted integer, the `revision`
     * the record carried when the edit began) so the server rejects a stale write with 412
     * instead of silently overwriting. A null revision omits the header — the check is opt-in
     * server-side, and a record from a server that predates the field has nothing to send.
     */
    private fun Request.Builder.withIfMatch(revision: Int?): Request.Builder =
        if (revision == null) this else header(IF_MATCH_HEADER, "\"$revision\"")

    private fun Any.toJsonBody(): okhttp3.RequestBody = if (this is PreSerializedJson) {
        json.toRequestBody(jsonMediaType)
    } else {
        moshi.adapter<Any>(javaClass).toJson(this).toRequestBody(jsonMediaType)
    }

    private suspend fun <T> executeDelete(
        url: String,
        ifMatchRevision: Int? = null,
        callTimeoutSeconds: Long? = null,
        // A Unit result for callers that ignore the body; T is Unit there.
        @Suppress("UNCHECKED_CAST")
        mapper: (okhttp3.Response, String) -> T? = { _, _ -> Unit as T }
    ): Result<T> {
        val request = Request.Builder()
            .url(url.toHttpUrl())
            .delete()
            .withIfMatch(ifMatchRevision)
            .build()
        return execute(request, callTimeoutSeconds = callTimeoutSeconds, mapper = mapper)
    }

    /**
     * GET for a binary/download response: reads the body as raw bytes rather
     * than a decoded string (a VCF export is a file, not JSON). Non-2xx still
     * parses the JSON error body via the normal path.
     */
    // detekt(TooGenericExceptionCaught): a request boundary must map every
    // failure to Result; IOException (network), Moshi (serialization) and any
    // other runtime error all funnel through toApiError(). Narrowing the catch
    // would drop failure modes.
    private suspend fun executeGetBytes(url: String): Result<ByteArray> =
        executeGetBytesWithHeaders(url).map { it.first }

    /** [executeGetBytes] plus the response headers (issue #3358 reads `Content-Disposition`). */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun executeGetBytesWithHeaders(
        url: String
    ): Result<Pair<ByteArray, okhttp3.Headers>> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(url.toHttpUrl()).get().build()
            val response = okHttpClient.newCall(request).execute()
            response.use {
                val body = it.body
                if (!it.isSuccessful) {
                    val errorBody = body.string()
                    return@withContext Result.failure(parseError(it.code, errorBody))
                }
                val bytes = body.bytes()
                if (bytes.isEmpty()) {
                    Result.failure(ApiError.Parse("Empty response body"))
                } else {
                    Result.success(bytes to it.headers)
                }
            }
        } catch (e: Exception) {
            Result.failure(e.toApiError())
        }
    }

    /**
     * Extracts `ceremony_token` and the raw `publicKey` object from the
     * passwordless begin response. The publicKey member is kept verbatim for
     * Credential Manager; a missing/blank token or options object fails closed.
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun parsePasswordlessLoginBegin(body: String): PasswordlessLoginBegin? = try {
        val reader = JsonReader.of(Buffer().writeUtf8(body))
        var token: String? = null
        var publicKey: String? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "ceremony_token" -> token = reader.nextString()
                "publicKey" -> publicKey = reader.nextSource().readUtf8()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        val ceremonyToken = token
        val optionsJson = publicKey
        if (ceremonyToken.isNullOrBlank() || optionsJson.isNullOrBlank()) {
            null
        } else {
            PasswordlessLoginBegin(ceremonyToken, optionsJson)
        }
    } catch (e: Exception) {
        null
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> execute(
        request: Request,
        // A longer read timeout for the one call that legitimately outlasts the default.
        readTimeoutSeconds: Long? = null,
        // A deadline for the whole call, retries included (none by default).
        callTimeoutSeconds: Long? = null,
        mapper: (okhttp3.Response, String) -> T?
    ): Result<T> = withContext(Dispatchers.IO) {
        try {
            val callClient = if (readTimeoutSeconds == null) {
                okHttpClient
            } else {
                okHttpClient.newBuilder().readTimeout(readTimeoutSeconds, TimeUnit.SECONDS).build()
            }
            val call = callClient.newCall(request)
            if (callTimeoutSeconds != null) {
                call.timeout().timeout(callTimeoutSeconds, TimeUnit.SECONDS)
            }
            val response = call.execute()
            response.use {
                val body = it.body.string()
                if (!it.isSuccessful) {
                    return@withContext Result.failure(parseError(it.code, body))
                }
                val mapped = mapper(it, body)
                if (mapped == null) {
                    Result.failure(ApiError.Parse("Empty response body"))
                } else {
                    Result.success(mapped)
                }
            }
        } catch (e: Exception) {
            Result.failure(e.toApiError())
        }
    }

    private fun parseError(code: Int, body: String): ApiError {
        val parsed = parseErrorDisplayMessage(body)
        val message = parsed?.takeIf { it.isNotBlank() } ?: body.ifBlank { "HTTP $code" }
        val envelope = parseErrorEnvelope(body)
        val error = envelope?.error
        val reasonCode = error?.reasonCode?.takeIf { it.isNotBlank() }
        val reason = if (error != null && reasonCode != null) {
            ErrorReason(
                reasonCode,
                withLockoutRetryAfter(
                    reasonCode,
                    error.reasonParams.orEmpty(),
                    error.details?.get(RETRY_AFTER_KEY)
                )
            )
        } else {
            parseFlatReason(body)
        }
        val requestId = envelope?.requestId
        val fieldReasons = error?.fieldReasons?.mapNotNull { (field, reasonBody) ->
            val fieldCode = reasonBody.reasonCode?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            field to ErrorReason(fieldCode, reasonBody.reasonParams.orEmpty())
        }?.toMap()?.takeIf { it.isNotEmpty() }
        // ADR 0008/0010: a stale If-Match is a typed conflict, never a generic 4xx, so a caller
        // can offer "load latest" instead of a bare error toast.
        if (code == HTTP_PRECONDITION_FAILED) {
            return ApiError.PreconditionFailed(message, reason, requestId)
        }
        return if (code in 400..499) {
            ApiError.Client(
                code,
                message,
                reason = reason,
                requestId = requestId,
                fieldReasons = fieldReasons,
                details = error?.details,
                errorCode = error?.code
            )
        } else {
            ApiError.Server(
                code,
                message,
                error?.code,
                reason = reason,
                requestId = requestId,
                fieldReasons = fieldReasons,
                details = error?.details
            )
        }
    }

    /**
     * Best-effort human-readable message from an error body. Prefers the
     * standard `{ error: { code, message, ... } }` envelope, then falls back to
     * the flat `{ message }` shape the account-lockout responses use
     * (`{ error, message, retry_after, retry_after_at }` — no envelope), so a
     * 429's lockout text is shown verbatim instead of the raw JSON (the web's
     * auth.ts 429 branch does the same). Each parse is independent — a flat
     * body's `error` is a String, which the envelope model can't decode, and
     * that must not mask the `message` fallback.
     */
    private fun parseErrorEnvelope(body: String): BackendError? = runCatching {
        moshi.adapter(BackendError::class.java).fromJson(body)
    }.getOrNull()

    /**
     * The reason on a flat (non-envelope) body: the account-lockout 429 carries
     * `reason_code` / `reason_params` at the top level (issue #2101, ADR 0038).
     */
    private fun parseFlatReason(body: String): ErrorReason? {
        val flat = runCatching {
            moshi.adapter(MessageResponse::class.java).fromJson(body)
        }.getOrNull() ?: return null
        val code = flat.reasonCode?.takeIf { it.isNotBlank() } ?: return null
        return ErrorReason(
            code,
            withLockoutRetryAfter(code, flat.reasonParams.orEmpty(), flat.retryAfter)
        )
    }

    /**
     * The lockout's `retry_after` lives in `reason_params` today, but the flat body (top-level
     * `retry_after`) is deprecated for the v2.0.0 envelope (`error.details.retry_after`; issues
     * #2107, #2108). Fill the param from whichever shape carries it so the lockout text
     * renders on either; other reasons are untouched.
     */
    private fun withLockoutRetryAfter(
        code: String,
        params: Map<String, Any?>,
        retryAfter: Any?
    ): Map<String, Any?> {
        if (code != ErrorReasonCode.AUTH_ACCOUNT_LOCKED ||
            params[RETRY_AFTER_KEY] != null
        ) {
            return params
        }
        return if (retryAfter is Number) params + (RETRY_AFTER_KEY to retryAfter.toDouble()) else params
    }

    private fun parseErrorDisplayMessage(body: String): String? {
        val envelopeMessage = runCatching {
            moshi.adapter(BackendError::class.java).fromJson(body)?.error?.displayMessage
        }.getOrNull()
        envelopeMessage?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            moshi.adapter(MessageResponse::class.java).fromJson(body)?.message
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun extractCookie(setCookieHeaders: List<String>, name: String): String? {
        for (header in setCookieHeaders) {
            val cookie = header.substringBefore(';').trim()
            val eq = cookie.indexOf('=')
            if (eq > 0 && cookie.substring(0, eq) == name) {
                return cookie.substring(eq + 1)
            }
        }
        return null
    }

    companion object {
        /**
         * Issue #4029: the deadline for each best-effort sign-out request. Sign-out clears the
         * local session only after they return, so a silent server must not hold it for the
         * 30 s read timeout times every retry.
         */
        const val TEARDOWN_CALL_TIMEOUT_SECONDS = 3L

        /**
         * CON-04/ADR-0010 (issue #459/#479): the client-supplied idempotency header. The outbox
         * sync worker sends each pending row's key on every attempt; the server replays the
         * stored outcome for a repeated (user, key) instead of running the handler twice.
         */
        const val IDEMPOTENCY_KEY_HEADER = "Idempotency-Key"

        /** ADR 0008 (issue #1665): the optimistic-concurrency precondition header. */
        const val IF_MATCH_HEADER = "If-Match"
        private const val QUEUED_CREATE_TIMEOUT_MILLIS = 30_000L
        private const val HTTP_PRECONDITION_FAILED = 412
        private const val HTTP_CONFLICT = 409
        private const val MAX_BOUNDARY_KEY_CHARS = 48
        private const val RETRY_AFTER_KEY = "retry_after"

        /**
         * Every request is built against this placeholder origin and rewritten
         * onto the configured server by [BaseUrlInterceptor]. Public so Coil
         * (M5 §3.1) can build absolute URLs for the relative profile-photo
         * paths the backend returns — the same interceptors then rewrite the
         * host AND attach the auth header, since BaseUrl runs before Auth.
         */
        const val PLACEHOLDER_ORIGIN = "http://mycorrhizal.invalid"
        private const val API_V1 = "/api/v1"
        private const val ACCOUNT_PATH = "$API_V1/account"
        private const val OIDC_REAUTH_PATH = "$ACCOUNT_PATH/reauth/oidc"
        private const val LOGIN_PATH = "$API_V1/login"
        private const val LOGIN_2FA_PATH = "$API_V1/login/2fa"
        private const val TWO_FACTOR_PATH = "$API_V1/users/2fa"
        private const val WEBAUTHN_PATH = "$API_V1/webauthn"
        private const val AUTH_CONFIG_PATH = "$API_V1/auth/oidc/config"

        /** Unversioned public health surface (issue #528) — /health is NOT under /api/v1. */
        private const val HEALTH_PATH = "/health"
        private const val ME_PATH = "$API_V1/users/me"
        private const val REGISTER_PATH = "$API_V1/register"
        private const val CHECK_PASSWORD_STRENGTH_PATH = "$API_V1/check-password-strength"
        private const val PASSWORD_RESET_REQUEST_PATH = "$API_V1/password-reset/request"
        private const val PASSWORD_RESET_CONFIRM_PATH = "$API_V1/password-reset/confirm"
        private const val USERS_PATH = "$API_V1/users"
        private const val BIRTHDAY_FILTER_PATH = "$USERS_PATH/me/birthday-filter"
        private const val CARDDAV_SYNC_SCOPE_PATH = "$USERS_PATH/me/carddav-sync-scope"
        private const val DAV_PASSWORD_POLICY_PATH = "$USERS_PATH/dav-password-policy"
        private const val ADMIN_USERS_PATH = "$API_V1/admin/users"
        private const val WEBHOOKS_PATH = "$API_V1/webhooks"
        private const val API_TOKENS_PATH = "$API_V1/api-tokens"
        private const val MCP_CALLS_PATH = "$API_V1/mcp-calls"
        private const val CALENDARS_PATH = "$API_V1/calendars"
        private const val CONTACT_SUBSCRIPTIONS_PATH = "$API_V1/contact-subscriptions"
        private const val FEEDS_PATH = "$API_V1/feeds"

        /** A sync pulls the whole collection, so it gets a longer read timeout. */
        private const val SUBSCRIPTION_SYNC_TIMEOUT_SECONDS = 120L
        private const val DEVICE_GRANTS_PATH = "$API_V1/auth/device/grants"
        private const val DEVICE_SESSION_PATH = "$API_V1/auth/device/session"
        private const val SESSIONS_PATH = "$API_V1/sessions"
        private const val OIDC_NATIVE_EXCHANGE_PATH = "$API_V1/auth/oidc/native/exchange"
        private const val NOTIFICATIONS_CONFIG_PATH = "$API_V1/notifications/config"
        private const val NOTIFICATIONS_HEALTH_PATH = "$API_V1/notifications/health"
        private const val NOTIFICATIONS_DEVICES_PATH = "$API_V1/notifications/devices"
        private const val CONTACTS_PATH = "$API_V1/contacts"
        private const val SEARCH_PATH = "$API_V1/search"
        private const val FIELD_DEFINITIONS_PATH = "$API_V1/field-definitions"
        private const val ACTIVITIES_PATH = "$API_V1/activities"
        private const val NOTES_PATH = "$API_V1/notes"
        private const val REMINDERS_PATH = "$API_V1/reminders"
        private const val REMINDER_COMPLETIONS_PATH = "$API_V1/reminder-completions"
        private const val CIRCLES_PATH = "$API_V1/circles"
        private const val TAGS_PATH = "$API_V1/tags"
        private const val HOUSEHOLDS_PATH = "$API_V1/households"
        private const val RELATIONSHIP_EDGES_PATH = "$API_V1/relationship-edges"
        private const val LIFE_EVENTS_PATH = "$API_V1/life-events"
        private const val GIFTS_PATH = "$API_V1/gifts"
        private const val PREFERENCES_PATH = "$API_V1/preferences"
        private const val CONVERSATION_AGENDA_PATH = "$API_V1/conversation-agenda"
        private const val CADENCE_POLICIES_PATH = "$API_V1/cadence-policies"
        private const val LINK_FIELD_TYPES_PATH = "$API_V1/link-field-types"
        private const val DATA_DECAY_POLICIES_PATH = "$API_V1/data-decay-policies"
        private const val OCCASION_EVENTS_PATH = "$API_V1/occasion-events"
        private const val OCCASION_OBLIGATIONS_PATH = "$API_V1/occasion-obligations"
        private const val DASHBOARD_PATH = "$API_V1/dashboard"
        private const val REACH_OUT_SUGGESTIONS_PATH = "$API_V1/reach-out-suggestions"
        private const val EXPORT_VCF_PATH = "$API_V1/export/vcf"
        private const val EXPORT_PATH = "$API_V1/export"
        private const val IMPORT_MYCORRHIZAL_PATH = "$API_V1/import/mycorrhizal"
        private const val IMPORT_MEERKAT_PATH = "$API_V1/contacts/import/meerkat"
        private const val IMPORT_MONICA_PATH = "$API_V1/contacts/import/monica"

        // The server bounds Monica's connect probe at 150 s (backend monicaConnectTimeout);
        // keep this above it so the response is never abandoned while the session exists.
        private const val MONICA_CONNECT_TIMEOUT_SECONDS = 160L
        private const val EXPORT_JSCONTACT_PATH = "$API_V1/export/jscontact"
        private const val EXPORT_PREFLIGHT_PATH = "$API_V1/export/preflight"
        private const val ATTACHMENTS_PATH = "$API_V1/attachments"
        private const val CONTACT_SHARES_PATH = "$API_V1/contact-shares"
        private const val SHARE_GRANTS_PATH = "$API_V1/share-grants"
        private const val AUDIT_PATH = "$API_V1/audit"
        private const val TRASH_CONTACTS_PATH = "$API_V1/trash/contacts"
        private const val TRASH_ENTITIES_PATH = "$API_V1/trash/entities"
        private const val AUDIT_EXPORT_PATH = "$AUDIT_PATH/export"
        private const val ADMIN_SYSTEM_EVENTS_PATH = "$API_V1/admin/system-events"
        private const val ADMIN_SUBSYSTEM_HEALTH_PATH = "$API_V1/admin/subsystem-health"
        private const val ADMIN_SYSTEM_STATUS_PATH = "$API_V1/admin/system-status"
        private const val ADMIN_ERROR_AGGREGATION_PATH = "$API_V1/admin/error-aggregation"
        private const val ADMIN_JOB_RUNS_PATH = "$API_V1/admin/job-runs"
        private const val ADMIN_JOB_RUNS_HEALTH_PATH = "$API_V1/admin/job-runs/health"
        private const val GRAPH_CONNECTIONS_PATH = "$API_V1/graph/connections"
        private const val GRAPH_PATH = "$API_V1/graph"
        private const val ENTITIES_PATH = "$API_V1/entities"
        private const val MAP_CONFIG_PATH = "$API_V1/config/map"
        private const val CONTACT_MAP_PATH = "$API_V1/contacts/map"
        private const val EXTERNAL_IDENTITIES_PATH = "$API_V1/external-identities"
        private const val EXTERNAL_ACTIVITIES_PATH = "$API_V1/external-activities"
        private const val IMMICH_PATH = "$API_V1/immich"
        private const val GEOPULSE_PATH = "$API_V1/geopulse"
        private const val PAPERLESS_PATH = "$API_V1/paperless"
        private const val SEAFILE_PATH = "$API_V1/seafile"
        private const val NEXTCLOUD_PATH = "$API_V1/nextcloud"
        private const val AUTH_COOKIE = "auth_token"

        /** The short-lived 2FA login challenge cookie (600s, httpOnly) — captured, never stored. */
        private const val TWO_FACTOR_COOKIE = "2fa_pending"
        private const val ASSERTION_NOT_OBJECT = "assertion is not a JSON object"
    }
}

/**
 * Successful login: the bearer JWT (captured from the httpOnly cookie) plus
 * profile prefs. For a 2FA account there is NO token yet:
 * [twoFactorRequired] is true and [pending2faCookie] holds the transient
 * `2fa_pending` challenge value that [ApiClient.complete2faLogin] must send
 * back. [pending2faCookie] must never be persisted.
 */
data class LoginResult(
    val token: String?,
    val language: String?,
    val dateFormat: String?,
    val twoFactorRequired: Boolean = false,
    val pending2faCookie: String? = null,
    /** Issue #1293: enrolled second-factor tokens (see `SecondFactorMethod`); null from an older server. */
    val methods: List<String>? = null
)

/**
 * Passwordless discoverable-passkey challenge: the one-use server ceremony
 * token plus the raw PublicKeyCredentialRequestOptions JSON Credential Manager
 * consumes. Neither value is persisted.
 */
data class PasswordlessLoginBegin(val ceremonyToken: String, val optionsJson: String)

/**
 * A 2FA-management mutation whose success re-issued the caller's session
 * cookie: confirm/disable bump token_version server-side, which invalidates
 * the old JWT and mints a fresh `auth_token`. [value] is the parsed body and
 * [reissuedToken] the new bearer token (null when the server did not re-issue
 * one) — the data layer refreshes the stored token so the session survives.
 */
data class ReissuedTokenResult<T>(val value: T, val reissuedToken: String?)
