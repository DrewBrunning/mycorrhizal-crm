// Compile-time frontend↔backend contract conformance.
//
// The web client's API types in this directory are hand-written. The
// backend is validated against backend/openapi.yaml (TestOpenAPIRouteCoverage,
// TestOpenAPIResponseSpotCheck, Schemathesis), and ../generated/openapi.ts is
// generated from that same spec (`cd backend && go run ./cmd/gentsapi`). This
// file pins the hand-written types to the generated ones, so `tsc --noEmit`
// fails when they drift. It is types-only and imported by nothing — it adds
// zero bytes to the production bundle.
//
// What a response check (`NoDrift<ResponseDrift<Hand, Spec>>`) enforces:
//   - unknownFields: every field the TS type declares exists in the spec (a
//     renamed or invented field reads as `undefined` forever).
//   - typeMismatch: for every shared field, the spec's value type is
//     assignable to the TS field type — enum values, nullability (`| null`)
//     and nested object shapes included.
//   - requiredButOptionalInSpec: a field the TS type marks required must be
//     `required:` in the spec. This is CLAUDE.md frontend trap #8 (a Go
//     `omitempty` field typed as required in TS). Fix by making the TS field
//     optional, or — only when the Go struct really always emits it (no
//     `omitempty`) — by adding it to the schema's `required:` list.
//   The TS type may OMIT spec fields it does not use; that is not drift.
//
// Enum lists (trap #4, hand-mirrored `oneof` validators) use `SameMembers`,
// which is exact in both directions.
//
// A mismatch shows up as a tsc error on the offending line naming the keys,
// e.g. `Type '"ID"' does not satisfy the constraint 'never'`. Deliberate
// differences are written as an explicit `Omit<>`/`DeliberateException`
// with a comment saying why.

import type { ContactFieldKey } from '../contactFields';
import type * as S from '../generated/openapi';
import type { GraphEdge, GraphNode, GraphResponse } from '../types/graph';
import type { Activity, ActivityContact } from './activities';
import type {
  ApiToken,
  ApiTokenAccessScope,
  ApiTokenCreateResponse,
  ApiTokenScope,
  ApiTokensListResponse,
  RevokeAllApiTokensResponse,
} from './apiTokens';
import type { AuditEntityType, AuditEvent, AuditEventsResponse, AuditOperation } from './audit';
import type { BriefingRelationship } from './briefings';
import type { CadenceHealth, CadencePolicy, OverdueCadence } from './cadencePolicies';
import type { Circle, CircleMember } from './circles';
import type { BackendErrorResponse } from './client';
import type {
  ContactDetailImmich,
  ContactDetailLifeEvent,
  ContactDetailResponse,
  ContactDetailUser,
  ImmichPersonSummary,
} from './contactDetail';
import type { ContactFieldVisibility } from './contactFieldVisibility';
import type { ContactImage, ContactPhoto, MainImageResponse } from './contactImages';
import type {
  ContactMergeAssociationCounts,
  ContactMergeFieldConflict,
  ContactMergePreviewResponse,
  ContactMergeResolution,
} from './contactMerge';
import type { ContactScoreFacet, ContactScoreTarget, SCORE_REASON_CODES } from './contactScore';
import type {
  ContactShare,
  ContactShareInput,
  ContactShareListResponse,
  UserDirectoryEntry,
} from './contactShares';
import type { ContactSyncConflict } from './contactSyncConflicts';
import type {
  Birthday,
  Card,
  CardAddress,
  CardAnniversary,
  CardName,
  ContactAddress,
  ContactCounts,
  ContactRecordResponse,
  ContactSummaryDTO,
  ContactValue,
  CRMEnvelope,
} from './contacts';
import type { ConversationAgenda } from './conversationAgenda';
import type {
  DashboardContactRelationship,
  DashboardReminder,
  DashboardResponse,
} from './dashboard';
import type { DataDecayHealth, DataDecayPolicy, OverdueDataDecayPolicy } from './dataDecayPolicies';
import type { DeviceGrant } from './deviceGrants';
import type { DuplicatePair, DuplicatePairsResponse, DuplicateReason } from './duplicates';
import type {
  ContactEntityLink,
  ContactEntityLinkAdoptResponse,
  ContactEntityLinkFromExistingResponse,
  ENTITY_KINDS,
  ENTITY_SENSITIVITIES,
  Entity,
  EntityContactLink,
  EntityDeleteResponse,
  EntityFromContactsResponse,
  EntityListResponse,
  EntityMergeResponse,
  EntityRestoreResponse,
  EntitySuggestionsResponse,
  EntityValueGroup,
} from './entities';
import type { ExternalActivity, ExternalIdentity } from './externalLinks';
import type { FEED_DETAILS, FEED_KINDS, Feed, FeedCreateResponse } from './feeds';
import type { FieldDefinition, FieldValue } from './fieldDefinitions';
import type {
  GeoPulseConfigResponse,
  GeoPulseConnectionTestResult,
  GeoPulsePhotoSuggestion,
  GeoPulseStaySuggestion,
  GeoPulseSuggestionsResponse,
} from './geopulse';
import type { GIFT_STATUSES, Gift } from './gifts';
import type { GraphChain, GraphChainStep, GraphConnectionsResponse } from './graph';
import type { HOUSEHOLD_TYPES, Household, HouseholdMember } from './households';
import type {
  ColumnMapping,
  DiscoveredCustomProperty,
  DuplicateMatch,
  FixedAssignmentIds,
  ImportAddedValue,
  ImportDiagnostic,
  ImportFieldMapping,
  ImportFixedAssignment,
  ImportMergeDiff,
  ImportPreviewResponse,
  ImportResult,
  ImportRowEdit,
  ImportRowIssue,
  ImportRowPreview,
  ImportRun,
  ImportRunDetail,
  ImportScalarChange,
  ImportUploadResponse,
  RowImportAction,
} from './import';
import type {
  JobRun,
  JobRunHealth,
  JobRunHealthResponse,
  JobRunResult,
  JobRunStatus,
  JobRunsResponse,
  JobRunTrigger,
} from './jobRuns';
import type { LIFE_EVENT_CATEGORIES, LifeEvent, LifeEventSuggestion } from './lifeEvents';
import type { LinkFieldType } from './linkFieldTypes';
import type { McpCallDetail, McpCallItem, McpCallList } from './mcpCalls';
import type { Note } from './notes';
import type {
  NotificationChannelHealth,
  NotificationChannelHealthResponse,
  NotificationChannelName,
  NotificationChannelStatus,
} from './notificationHealth';
import type { ChannelHealth, DeviceHealth, NotificationHealth } from './notifications';
import type {
  InviteeSuggestion,
  OccasionEvent,
  OccasionEventAttendee,
  OccasionEventAttendeeView,
  OccasionEventRSVP,
} from './occasionEvents';
import type {
  GiftShoppingItem,
  OccasionCardListSummary,
  OccasionObligation,
  OccasionSensitivity,
  UpcomingOccasion,
} from './occasionObligations';
import type { Preference, PreferenceLevel, PreferenceSource } from './preferences';
import type { ReachOutSuggestion } from './reachOutSuggestions';
import type {
  RelationshipEdge,
  RelationshipEdgeSensitivity,
  RelationshipEdgeSource,
  RelationshipEdgeStatus,
} from './relationshipEdges';
import type { Reminder, ReminderCompletion } from './reminders';
import type {
  SearchActivityHit,
  SearchContactHit,
  SearchEntityHit,
  SearchNoteHit,
  SearchResult,
} from './search';
import type { RevokeOtherSessionsResponse, Session, SessionsListResponse } from './sessions';
import type {
  SHARE_GRANT_ENTITY_TYPES,
  ShareBlock,
  ShareGrantContent,
  ShareGrantNotification,
  ShareGrantOwnerView,
  ShareGrantRecipientView,
  ShareGrantRevokedReason,
  ShareGrantStatus,
} from './shareGrants';
import type {
  RowSourceAction,
  SourceImportIssue,
  SourceImportIssueCategory,
  SourceImportPhase,
  SourceImportPreviewResponse,
  SourceImportResult,
  SourceImportRowPreview,
  SourceImportStatus,
  SourceRelatedCounts,
} from './sourceImport';
import type {
  SystemEvent,
  SystemEventResult,
  SystemEventSeverity,
  SystemEventsResponse,
  SystemEventType,
} from './systemEvents';
import type { ContactTag, Tag } from './tags';
import type { ContactTargetClosenessResponse } from './targetCloseness';
import type { TIMELINE_TYPES } from './timeline';
import type {
  TrashEntityList,
  TrashedContact,
  TrashedEntity,
  TrashList,
  TrashRestoreResult,
  TrashRestoreSkip,
} from './trash';
import type { RecoveryCodesResult, TwoFactorSetupResult, TwoFactorStatus } from './users';
import type { Passkey, PasskeyEnrollment } from './webauthn';
import type {
  Webhook,
  WebhookCreateResponse,
  WebhookDelivery,
  WebhookDeliveryHealth,
} from './webhooks';

// ---------------------------------------------------------------- helpers

type Defined<T> = Exclude<T, undefined>;

// Keys of T that are not optional.
type RequiredKeys<T> = {
  [K in keyof T]-?: object extends Pick<T, K> ? never : K;
}[keyof T];

type MismatchedKeys<Hand, Spec> = {
  [K in keyof Hand & keyof Spec]-?: [Defined<Spec[K]>] extends [Defined<Hand[K]>] ? never : K;
}[keyof Hand & keyof Spec];

/** The three drift classes a hand-written response type can have vs the spec. */
export type ResponseDrift<Hand, Spec> = {
  unknownFields: Exclude<keyof Hand, keyof Spec>;
  typeMismatch: MismatchedKeys<Hand, Spec>;
  requiredButOptionalInSpec: Exclude<RequiredKeys<Hand>, RequiredKeys<Spec>>;
};

/** Compiles only when every drift class is `never`. */
export type NoDrift<
  T extends {
    unknownFields: never;
    typeMismatch: never;
    requiredButOptionalInSpec: never;
  },
> = T;

/**
 * A documented, deliberate difference: the listed keys are excluded from the
 * check. Every use must appear in the register below with its reason.
 *
 * Register:
 *  - LifeEvent.type / ContactDetailLifeEvent.type — Go `json:"type,omitempty"`
 *    and unvalidated, so the spec correctly calls it optional; the TS type
 *    keeps it required because ~8 components build `lifeEvent.types.${type}`
 *    i18n keys from it. Known trap-#8 exposure (an event with an empty type
 *    would render the raw key), left as a follow-up rather than a component
 *    refactor in the contract-check change.
 *  - DashboardResponse.random_contacts / favorites — typed as the flat list
 *    `Contact`, which is a different (post-adapter) shape from the wire's
 *    ContactResponse (legacy gorm serialization: PascalCase ID, collection
 *    fields `null` when empty, no `kind`/`uid`). The dashboard reads only
 *    name/photo/ID-ish fields from these rows.
 *  - ContactSyncConflict.field — the TS type narrows the Go free-form string
 *    to the known flat-field tokens for display; the spec has no enum for it.
 *  - DashboardResponse.contact_sync_conflicts / ContactDetailResponse.life_events
 *    — excepted only because their element types carry one of the exceptions
 *    above; the element types themselves are checked on their own lines.
 *  - GraphNode.entity_kind / x / y / vx / vy — the TS type is the client render
 *    model, not the raw wire shape. force-graph adds x/y/vx/vy to every node at
 *    runtime, and the client flattens an entity node's `kind` onto entity_kind
 *    whereas the spec separates entity nodes into GraphEntityNode. The wire
 *    fields that remain are pinned.
 *  - GraphChain.target_id / GraphChainStep.contact_id — the backend emits the
 *    numeric row ids in graph traversal responses but the spec does not declare
 *    them. The client uses them for React keys, so they stay required; the
 *    spec fix is a follow-up under #3466.
 *  - AuditEvent.entity_type / operation — the spec grew newer tokens the web UI
 *    does not render yet (share_grant, two_factor_admin_reset, webauthn_*,
 *    accept/decline/expire/reconfirm). The EnumConformance entries below pin
 *    every other token exactly, so a further addition still fails.
 *  - ContactShare.responded_at — the spec (and the server) can emit null before
 *    the recipient responds; the hand type narrows it to string. The wire shape
 *    below adds `| null` explicitly so the nullability is still visible here.
 *  - ApiToken.scope / ApiTokenCreateResponse.scope — the spec types the
 *    deprecated legacy `scope` response field as a free-form string and only
 *    constrains the input token enum; the hand union is pinned as the input
 *    subset plus the legacy `custom` value (see EnumConformance).
 *  - DuplicatePair.a / DuplicatePair.b — the hand type is the post-adapter flat
 *    `Contact` (summaryToLegacyContact), not the wire `ContactSummary`. The
 *    adapter source is pinned by the ContactSummaryDTO line above.
 *  - ContactValue.pref/label/contexts/features and ContactAddress
 *    periodStartYear/periodEndYear/countryCode/passthrough/timeZone/pref/full
 *    — rich editing passthrough the merge dialog round-trips; the spec's
 *    ContactEmail/ContactPhone/ContactURL/ContactIMPP/ContactAddress omit
 *    them. Spec gap tracked with #3456.
 *  - ImportRowPreview.parsed_contact — the spec types the bag as
 *    `Record<string, unknown>`; the CSV/VCF/records parsers only ever put
 *    strings in it, and the preview UI assumes that. Spec gap with #3456.
 *  - SourceImportStatus.error_reason_params — the spec types the values as
 *    `unknown`; the web client reads/forwards only string|number reason
 *    params. Spec gap with #3456.
 */
export type DeliberateException<T, K extends keyof T> = Omit<T, K>;

/** Compiles only when A and B have exactly the same members. */
export type SameMembers<A, B> = [A] extends [B] ? ([B] extends [A] ? true : false) : false;
export type Assert<T extends true> = T;

// ------------------------------------------ first batch wire shapes (#3506)
//
// The schemas below have no `required:` list in openapi.yaml (the backend
// response structs still always emit the fields the hand types mark required),
// so — exactly like the standing-share pins above — the pins use `Partial<>`
// and widen nested element types the same way. Unknown fields, enum drift and
// nullability are still checked.

type SearchResultWire = Omit<SearchResult, 'contacts' | 'notes' | 'activities' | 'entities'> & {
  contacts: Partial<SearchContactHit>[];
  notes: Partial<SearchNoteHit>[];
  activities: Partial<SearchActivityHit>[];
  entities: Partial<SearchEntityHit>[];
};

/** The graph render model minus force-graph's runtime props (see register). */
type GraphNodeWire = Partial<
  DeliberateException<GraphNode, 'entity_kind' | 'x' | 'y' | 'vx' | 'vy'>
>;
/** Graph edges arrive with string ids; the client resolves them after render. */
type GraphEdgeWire = Omit<Partial<GraphEdge>, 'source' | 'target'> & {
  source?: string;
  target?: string;
};
type GraphChainStepWire = Partial<DeliberateException<GraphChainStep, 'contact_id'>>;
type GraphChainWire = Partial<DeliberateException<GraphChain, 'target_id' | 'steps'>> & {
  steps?: GraphChainStepWire[];
};
type GraphResponseWire = Omit<GraphResponse, 'nodes' | 'edges'> & {
  nodes: GraphNodeWire[];
  edges: GraphEdgeWire[];
};
type GraphConnectionsResponseWire = Omit<GraphConnectionsResponse, 'chains'> & {
  chains: GraphChainWire[];
};

// The server serializes responded_at as null until the recipient responds;
// the hand type narrows it to string.
type ContactShareWire = Partial<DeliberateException<ContactShare, 'responded_at'>> & {
  responded_at?: string | null;
};
type ContactShareListResponseWire = Omit<ContactShareListResponse, 'contact_shares'> & {
  contact_shares: ContactShareWire[];
};

// GET /users/directory's element schema is inline in openapi.yaml, so
// gentsapi emits no component for it. Transcribed here until it moves into
// components.schemas (#3466); the request pin in the coverage test exercises
// the actual response shape.
type SpecUserDirectoryEntry = { id?: number; username?: string };

// user_id and duration_ms are nullable columns (null once known, and for
// instantaneous events) though the hand type omits `| null`.
type SystemEventWire = Partial<Omit<SystemEvent, 'user_id' | 'duration_ms'>> & {
  user_id?: number | null;
  duration_ms?: number | null;
};
type SystemEventsResponseWire = Omit<SystemEventsResponse, 'system_events'> & {
  system_events: SystemEventWire[];
};
// GET /admin/system-events' 200 envelope is inline in the spec; build its
// spec side from the generated element schema.
type SpecSystemEventsResponse = {
  system_events?: S.SystemEvent[];
  total?: number;
};

type AuditEventWire = Partial<DeliberateException<AuditEvent, 'entity_type' | 'operation'>>;
type AuditEventsResponseWire = Omit<AuditEventsResponse, 'audit_events'> & {
  audit_events: AuditEventWire[];
};
// GET /audit's 200 envelope is inline in the spec; build its spec side from
// the generated element schema.
type SpecAuditEventsResponse = {
  audit_events?: S.AuditEvent[];
  total?: number;
};

// ------------------------------------------ second batch wire shapes (#3507)
//
// Same story as the first batch: most response schemas in openapi.yaml carry
// no `required:` list (the Go structs still serialize every field), so the
// hand-written types are pinned with `Partial<>` and nested element types are
// widened the same way. Unknown fields, enum drift and nullability are still
// checked; the omissions are named in the DeliberateException register above.

type ApiTokenWire = Partial<DeliberateException<ApiToken, 'scope'>>;
type ApiTokenCreateResponseWire = Partial<DeliberateException<ApiTokenCreateResponse, 'scope'>>;
type ApiTokensListResponseWire = Omit<ApiTokensListResponse, 'tokens'> & {
  tokens?: ApiTokenWire[];
};
type RevokeAllApiTokensResponseWire = Partial<RevokeAllApiTokensResponse>;

// a/b are the flat adapter shape, not the wire summary (see register).
type DuplicatePairWire = DeliberateException<DuplicatePair, 'a' | 'b'>;
type DuplicatePairsResponseWire = Omit<DuplicatePairsResponse, 'pairs'> & {
  pairs: DuplicatePairWire[];
};

// The merge resolution returns the same rich multi-value editing shapes the
// contact editor uses; the spec only models the type/value subset (#3456).
type ContactValueWire = Partial<
  DeliberateException<ContactValue, 'pref' | 'label' | 'contexts' | 'features'>
>;
type ContactAddressWire = Partial<
  DeliberateException<
    ContactAddress,
    | 'periodStartYear'
    | 'periodEndYear'
    | 'countryCode'
    | 'passthrough'
    | 'timeZone'
    | 'pref'
    | 'full'
  >
>;
type ContactMergeFieldConflictWire = Partial<ContactMergeFieldConflict>;
type ContactMergeAssociationCountsWire = Partial<ContactMergeAssociationCounts>;
type ContactMergeResolutionWire = Partial<
  Omit<
    ContactMergeResolution,
    'emails' | 'phones' | 'addresses' | 'urls' | 'impps' | 'conflicts' | 'field_value_conflicts'
  >
> & {
  emails?: ContactValueWire[];
  phones?: ContactValueWire[];
  addresses?: ContactAddressWire[];
  urls?: ContactValueWire[];
  impps?: ContactValueWire[];
  conflicts?: ContactMergeFieldConflictWire[];
  field_value_conflicts?: ContactMergeFieldConflictWire[];
};
type ContactMergePreviewResponseWire = Partial<
  Omit<ContactMergePreviewResponse, 'resolution' | 'association_counts'>
> & {
  resolution?: ContactMergeResolutionWire;
  association_counts?: ContactMergeAssociationCountsWire;
};

type ColumnMappingWire = Partial<ColumnMapping>;
type DuplicateMatchWire = Partial<DuplicateMatch>;
type DiscoveredCustomPropertyWire = Partial<DiscoveredCustomProperty>;
type ImportDiagnosticWire = Partial<ImportDiagnostic>;
type ImportScalarChangeWire = Partial<ImportScalarChange>;
type ImportAddedValueWire = Partial<ImportAddedValue>;
type ImportMergeDiffWire = Partial<Omit<ImportMergeDiff, 'updated' | 'added'>> & {
  updated?: ImportScalarChangeWire[];
  added?: ImportAddedValueWire[];
};
type ImportRowIssueWire = Partial<ImportRowIssue>;
type ImportRowPreviewWire = Partial<
  Omit<
    ImportRowPreview,
    'parsed_contact' | 'duplicate_match' | 'merge_diff' | 'custom_field_candidates' | 'diagnostics'
  >
> & {
  duplicate_match?: DuplicateMatchWire | null;
  merge_diff?: ImportMergeDiffWire | null;
  custom_field_candidates?: DiscoveredCustomPropertyWire[];
  diagnostics?: ImportDiagnosticWire[];
};
type ImportUploadResponseWire = Partial<
  Omit<ImportUploadResponse, 'suggested_mappings' | 'file_diagnostics'>
> & {
  suggested_mappings?: ColumnMappingWire[];
  file_diagnostics?: ImportDiagnosticWire[];
};
type ImportPreviewResponseWire = Partial<
  Omit<ImportPreviewResponse, 'rows' | 'fixed_assignment' | 'file_diagnostics'>
> & {
  rows?: ImportRowPreviewWire[];
  fixed_assignment?: Partial<ImportFixedAssignment>;
  file_diagnostics?: ImportDiagnosticWire[];
};
type ImportResultWire = Partial<Omit<ImportResult, 'issues'>> & {
  issues?: ImportRowIssueWire[];
};
type ImportRunWire = Partial<ImportRun>;
type ImportRunDetailWire = Partial<Omit<ImportRunDetail, 'issues'>> & {
  issues?: ImportRowIssueWire[];
};
// The fixed-assignment ids travel on both the preview and confirm request
// bodies; this local spec shape pins both halves. (ApiTokenPreset and
// ListJobRunsParams are request/preset-only with no response schema; their
// wire names are covered by the request pins.)
type SpecFixedAssignmentIds = {
  assign_circle_ids?: S.ImportPreviewRequest['assign_circle_ids'];
  assign_tag_ids?: S.ImportPreviewRequest['assign_tag_ids'];
  row_edits?: S.ImportConfirmRequest['row_edits'];
};
type FixedAssignmentIdsWire = Partial<FixedAssignmentIds>;

type JobRunWire = Partial<JobRun>;
type JobRunsResponseWire = Partial<Omit<JobRunsResponse, 'job_runs'>> & {
  job_runs?: JobRunWire[];
};
type JobRunHealthWire = Partial<JobRunHealth>;
type JobRunHealthResponseWire = Omit<JobRunHealthResponse, 'jobs'> & {
  jobs?: JobRunHealthWire[];
};

type NotificationChannelHealthWire = Partial<NotificationChannelHealth>;
type NotificationChannelHealthResponseWire = Omit<NotificationChannelHealthResponse, 'channels'> & {
  channels?: NotificationChannelHealthWire[];
};

type SessionWire = Partial<Session>;
type SessionsListResponseWire = Omit<SessionsListResponse, 'sessions'> & {
  sessions?: SessionWire[];
};
type RevokeOtherSessionsResponseWire = Partial<RevokeOtherSessionsResponse>;

type SourceImportIssueWire = Partial<SourceImportIssue>;
type SourceRelatedCountsWire = Partial<SourceRelatedCounts>;
type SourceImportResultWire = Partial<SourceImportResult>;
type SourceImportRowPreviewWire = ImportRowPreviewWire &
  Partial<Pick<SourceImportRowPreview, 'has_photo'>> & {
    related?: SourceRelatedCountsWire;
  };
// error_reason_params is narrower on the client than the spec's unknown map.
type SourceImportStatusWire = Partial<
  DeliberateException<SourceImportStatus, 'error_reason_params' | 'result'>
> & {
  result?: SourceImportResultWire;
};
type SourceImportPreviewResponseWire = Partial<
  Omit<SourceImportPreviewResponse, 'rows' | 'totals' | 'loss_report'>
> & {
  rows?: SourceImportRowPreviewWire[];
  totals?: SourceRelatedCountsWire;
  loss_report?: SourceImportIssueWire[];
};

type WebhookDeliveryHealthWire = Partial<WebhookDeliveryHealth>;
type WebhookWire = Partial<Omit<Webhook, 'delivery_health'>> & {
  delivery_health?: WebhookDeliveryHealthWire;
};
type WebhookCreateResponseWire = WebhookWire & Partial<Pick<WebhookCreateResponse, 'secret'>>;
type WebhookDeliveryWire = Partial<WebhookDelivery>;
type RowImportActionWire = Partial<RowImportAction>;

// ---------------------------------------------------------------- entities

export type Conformance = [
  NoDrift<ResponseDrift<Note, S.Note>>,
  NoDrift<ResponseDrift<NotificationHealth, S.UserNotificationHealth>>,
  NoDrift<ResponseDrift<ChannelHealth, S.NotificationChannelUserHealth>>,
  NoDrift<ResponseDrift<DeviceHealth, S.NotificationDeviceHealth>>,
  NoDrift<ResponseDrift<Activity, S.Activity>>,
  NoDrift<ResponseDrift<Reminder, S.Reminder>>,
  NoDrift<ResponseDrift<Passkey, S.WebAuthnCredential>>,
  NoDrift<ResponseDrift<PasskeyEnrollment, S.WebAuthnRegisterResponse>>,
  NoDrift<ResponseDrift<ReminderCompletion, S.ReminderCompletion>>,
  NoDrift<ResponseDrift<RelationshipEdge, S.RelationshipEdge>>,
  NoDrift<ResponseDrift<DeliberateException<LifeEvent, 'type'>, S.LifeEvent>>,
  NoDrift<ResponseDrift<LifeEventSuggestion, S.LifeEventSuggestion>>,
  NoDrift<ResponseDrift<Circle, S.Circle>>,
  // Standing shares (ADR 0042, issue #2292). Partial<> on purpose: the spec's
  // share-grant schemas carry no `required:` list (adding one is a MAINT-02
  // "became required" baseline break), but every field below is emitted without
  // `omitempty` by services.ShareGrant*View, so the hand types keep them
  // required. Unknown fields, enum drift and nullability are still checked.
  NoDrift<ResponseDrift<Partial<ShareGrantOwnerView>, S.ShareGrantOwnerView>>,
  NoDrift<ResponseDrift<Partial<ShareGrantRecipientView>, S.ShareGrantRecipientView>>,
  // The note/activity/circle sub-objects are excepted for the same reason (their
  // nested fields are required in the hand type, optional in the spec).
  NoDrift<
    ResponseDrift<
      Partial<DeliberateException<ShareGrantContent, 'note' | 'activity' | 'circle'>>,
      S.ShareGrantContent
    >
  >,
  NoDrift<ResponseDrift<ShareGrantNotification, S.ShareGrantNotification>>,
  NoDrift<ResponseDrift<Partial<ShareBlock>, S.ShareBlock>>,
  NoDrift<ResponseDrift<TrashedContact, S.TrashedContact>>,
  NoDrift<ResponseDrift<TrashList, S.TrashListResponse>>,
  NoDrift<ResponseDrift<TrashedEntity, S.TrashedEntity>>,
  NoDrift<ResponseDrift<TrashEntityList, S.TrashEntityListResponse>>,
  NoDrift<ResponseDrift<TrashRestoreResult, S.TrashRestoreResponse>>,
  NoDrift<ResponseDrift<TrashRestoreSkip, S.TrashRestoreSkip>>,
  NoDrift<ResponseDrift<CircleMember, S.CircleMember>>,
  NoDrift<ResponseDrift<Tag, S.Tag>>,
  NoDrift<ResponseDrift<ContactTag, S.ContactTag>>,
  NoDrift<ResponseDrift<Household, S.Household>>,
  // Issue #2301: reusable entities (ADR 0043).
  NoDrift<ResponseDrift<Entity, S.Entity>>,
  NoDrift<ResponseDrift<EntityListResponse, S.EntityListResponse>>,
  NoDrift<ResponseDrift<EntityDeleteResponse, S.EntityDeleteResponse>>,
  NoDrift<ResponseDrift<EntityRestoreResponse, S.EntityRestoreResponse>>,
  NoDrift<ResponseDrift<EntityContactLink, S.EntityContactLink>>,
  NoDrift<ResponseDrift<EntityMergeResponse, S.EntityMergeResponse>>,
  NoDrift<ResponseDrift<EntitySuggestionsResponse, S.EntitySuggestionsResponse>>,
  NoDrift<ResponseDrift<EntityValueGroup, S.EntityValueGroup>>,
  NoDrift<ResponseDrift<EntityFromContactsResponse, S.EntityFromContactsResponse>>,
  NoDrift<ResponseDrift<ContactEntityLink, S.ContactEntityLink>>,
  NoDrift<ResponseDrift<ContactEntityLinkAdoptResponse, S.ContactEntityLinkAdoptResponse>>,
  NoDrift<
    ResponseDrift<ContactEntityLinkFromExistingResponse, S.ContactEntityLinkFromExistingResponse>
  >,
  Assert<SameMembers<(typeof ENTITY_KINDS)[number], S.Entity['kind']>>,
  Assert<SameMembers<(typeof ENTITY_SENSITIVITIES)[number], S.Entity['sensitivity']>>,
  NoDrift<ResponseDrift<HouseholdMember, S.HouseholdMember>>,
  NoDrift<ResponseDrift<Gift, S.Gift>>,
  NoDrift<ResponseDrift<Preference, S.Preference>>,
  NoDrift<ResponseDrift<OccasionObligation, S.OccasionObligation>>,
  NoDrift<ResponseDrift<UpcomingOccasion, S.UpcomingOccasion>>,
  NoDrift<ResponseDrift<GiftShoppingItem, S.GiftShoppingItem>>,
  NoDrift<ResponseDrift<OccasionCardListSummary, S.OccasionCardListSummary>>,
  NoDrift<ResponseDrift<OccasionEvent, S.OccasionEvent>>,
  NoDrift<ResponseDrift<OccasionEventAttendee, S.OccasionEventAttendee>>,
  NoDrift<ResponseDrift<OccasionEventAttendeeView, S.OccasionEventAttendeeView>>,
  NoDrift<ResponseDrift<InviteeSuggestion, S.InviteeSuggestion>>,
  NoDrift<ResponseDrift<ConversationAgenda, S.ConversationAgenda>>,
  NoDrift<ResponseDrift<CadencePolicy, S.CadencePolicyWithHealth>>,
  NoDrift<ResponseDrift<CadenceHealth, S.CadenceHealth>>,
  NoDrift<ResponseDrift<OverdueCadence, S.OverdueCadence>>,
  NoDrift<ResponseDrift<DataDecayPolicy, S.DataDecayPolicyWithHealth>>,
  NoDrift<ResponseDrift<DataDecayHealth, S.DataDecayHealth>>,
  NoDrift<ResponseDrift<OverdueDataDecayPolicy, S.OverdueDataDecayPolicy>>,
  NoDrift<ResponseDrift<ReachOutSuggestion, S.ReachOutSuggestion>>,
  NoDrift<ResponseDrift<ContactTargetClosenessResponse, S.ContactTargetClosenessResponse>>,
  NoDrift<ResponseDrift<ContactScoreTarget, S.ContactScoreTarget>>,
  NoDrift<ResponseDrift<ContactScoreFacet, S.ContactScoreFacet>>,
  NoDrift<ResponseDrift<ContactFieldVisibility, S.ContactFieldVisibility>>,
  // Error envelope (ADR 0038, issue #2105). `details`, `reason_params` and
  // `field_reasons` are narrowed on purpose: the spec says free-form
  // (`unknown`), the client only reads string details, string|number params,
  // and guarded field reasons, and getDisplayMessage guards on type.
  NoDrift<
    ResponseDrift<
      Omit<BackendErrorResponse['error'], 'details' | 'reason_params' | 'field_reasons'>,
      Omit<NonNullable<S.Error['error']>, 'details' | 'reason_params' | 'field_reasons'>
    >
  >,
  NoDrift<ResponseDrift<ExternalIdentity, S.ExternalIdentity>>,
  NoDrift<ResponseDrift<ExternalActivity, S.ExternalActivity>>,
  NoDrift<ResponseDrift<FieldDefinition, S.FieldDefinition>>,
  NoDrift<ResponseDrift<FieldValue, S.FieldValue>>,
  NoDrift<ResponseDrift<LinkFieldType, S.LinkFieldType>>,
  NoDrift<ResponseDrift<Birthday, S.Birthday>>,
  NoDrift<ResponseDrift<DashboardReminder, S.DashboardReminder>>,
  NoDrift<ResponseDrift<DashboardContactRelationship, S.DashboardContactRelationship>>,
  NoDrift<
    ResponseDrift<
      DeliberateException<
        DashboardResponse,
        'random_contacts' | 'favorites' | 'contact_sync_conflicts'
      >,
      S.DashboardResponse
    >
  >,
  NoDrift<ResponseDrift<ContactCounts, S.ContactCounts>>,
  NoDrift<ResponseDrift<ContactSummaryDTO, S.ContactSummary>>,
  NoDrift<ResponseDrift<ContactRecordResponse, S.ContactRecordResponse>>,
  NoDrift<ResponseDrift<CRMEnvelope, S.CRMEnvelope>>,
  NoDrift<ResponseDrift<Card, S.Card>>,
  NoDrift<ResponseDrift<ContactDetailUser, S.ContactDetailUser>>,
  NoDrift<
    ResponseDrift<
      DeliberateException<ContactDetailResponse, 'life_events'>,
      S.ContactDetailResponse
    >
  >,
  NoDrift<ResponseDrift<ActivityContact, S.ContactFlat>>,
  NoDrift<ResponseDrift<DeliberateException<ContactSyncConflict, 'field'>, S.ContactSyncConflict>>,
  NoDrift<ResponseDrift<BriefingRelationship, S.BriefingRelationship>>,
  NoDrift<
    ResponseDrift<DeliberateException<ContactDetailLifeEvent, 'type'>, S.ContactDetailLifeEvent>
  >,
  NoDrift<ResponseDrift<ContactDetailImmich, S.ContactDetailImmich>>,
  NoDrift<ResponseDrift<ContactPhoto, S.ContactPhoto>>,
  NoDrift<ResponseDrift<MainImageResponse, S.MainImageResponse>>,
  NoDrift<ResponseDrift<ContactImage, S.ContactImage>>,
  NoDrift<ResponseDrift<ImmichPersonSummary, S.ImmichPersonSummary>>,
  NoDrift<ResponseDrift<CardName, S.Name>>,
  NoDrift<ResponseDrift<CardAddress, S.Address>>,
  NoDrift<ResponseDrift<CardAnniversary, S.Anniversary>>,
  NoDrift<ResponseDrift<DeviceGrant, S.DeviceGrantResponse>>,
  NoDrift<ResponseDrift<McpCallItem, S.McpCallItem>>,
  NoDrift<ResponseDrift<McpCallDetail, S.McpCallDetail>>,
  NoDrift<ResponseDrift<McpCallList, S.McpCallList>>,
  NoDrift<ResponseDrift<Feed, S.Feed>>,
  NoDrift<ResponseDrift<FeedCreateResponse, S.FeedCreateResponse>>,
  NoDrift<ResponseDrift<GeoPulseConfigResponse, S.GeoPulseConfigResponse>>,
  NoDrift<ResponseDrift<GeoPulseConnectionTestResult, S.GeoPulseConnectionTestResult>>,
  NoDrift<ResponseDrift<GeoPulsePhotoSuggestion, S.GeoPulsePhotoSuggestion>>,
  NoDrift<ResponseDrift<GeoPulseStaySuggestion, S.GeoPulseStaySuggestion>>,
  NoDrift<ResponseDrift<GeoPulseSuggestionsResponse, S.GeoPulseSuggestionsResponse>>,
  // Issue #3506: first batch of unpinned modules (search, graph, users,
  // contact shares, system events, audit). See the wire-shape block above.
  NoDrift<ResponseDrift<Partial<SearchContactHit>, S.SearchContactHit>>,
  NoDrift<ResponseDrift<Partial<SearchNoteHit>, S.SearchNoteHit>>,
  NoDrift<ResponseDrift<Partial<SearchActivityHit>, S.SearchActivityHit>>,
  NoDrift<ResponseDrift<Partial<SearchEntityHit>, S.SearchEntityHit>>,
  NoDrift<ResponseDrift<Partial<SearchResultWire>, S.SearchResult>>,
  NoDrift<ResponseDrift<GraphNodeWire, S.GraphNode>>,
  NoDrift<ResponseDrift<GraphEdgeWire, S.GraphEdge>>,
  NoDrift<ResponseDrift<Partial<GraphResponseWire>, S.GraphResponse>>,
  NoDrift<ResponseDrift<GraphChainStepWire, S.GraphChainStep>>,
  NoDrift<ResponseDrift<GraphChainWire, S.GraphChain>>,
  NoDrift<ResponseDrift<Partial<GraphConnectionsResponseWire>, S.GraphConnectionsResponse>>,
  NoDrift<ResponseDrift<TwoFactorStatus, S.TwoFactorStatusResponse>>,
  NoDrift<ResponseDrift<TwoFactorSetupResult, S.TwoFactorSetupResponse>>,
  NoDrift<ResponseDrift<Partial<RecoveryCodesResult>, S.TwoFactorConfirmResponse>>,
  NoDrift<ResponseDrift<ContactShareWire, S.ContactShare>>,
  NoDrift<ResponseDrift<ContactShareInput, S.ContactShareInput>>,
  NoDrift<ResponseDrift<Partial<ContactShareListResponseWire>, S.ContactShareListResponse>>,
  NoDrift<ResponseDrift<Partial<UserDirectoryEntry>, SpecUserDirectoryEntry>>,
  NoDrift<ResponseDrift<SystemEventWire, S.SystemEvent>>,
  NoDrift<ResponseDrift<Partial<SystemEventsResponseWire>, SpecSystemEventsResponse>>,
  NoDrift<ResponseDrift<AuditEventWire, S.AuditEvent>>,
  NoDrift<ResponseDrift<Partial<AuditEventsResponseWire>, SpecAuditEventsResponse>>,
  // Issue #3507: second batch of unpinned modules (API tokens, duplicates,
  // contact merge, import/source import, notification health, job runs,
  // webhooks, sessions). See the wire-shape block above.
  NoDrift<ResponseDrift<ApiTokenWire, S.ApiTokenResponse>>,
  NoDrift<ResponseDrift<ApiTokenCreateResponseWire, S.ApiTokenCreateResponse>>,
  NoDrift<ResponseDrift<ApiTokensListResponseWire, { tokens?: S.ApiTokenResponse[] }>>,
  NoDrift<ResponseDrift<RevokeAllApiTokensResponseWire, { revoked?: number }>>,
  NoDrift<ResponseDrift<DuplicatePairWire, S.DuplicatePair>>,
  NoDrift<ResponseDrift<DuplicatePairsResponseWire, S.DuplicatePairsResponse>>,
  NoDrift<ResponseDrift<ContactMergeFieldConflictWire, S.ContactMergeFieldConflict>>,
  NoDrift<ResponseDrift<ContactMergeAssociationCountsWire, S.ContactMergeAssociationCounts>>,
  NoDrift<ResponseDrift<ContactMergeResolutionWire, S.ContactMergeResolution>>,
  NoDrift<ResponseDrift<ContactMergePreviewResponseWire, S.ContactMergePreviewResponse>>,
  NoDrift<ResponseDrift<ColumnMappingWire, S.ColumnMapping>>,
  NoDrift<ResponseDrift<DuplicateMatchWire, S.DuplicateMatch>>,
  NoDrift<ResponseDrift<DiscoveredCustomPropertyWire, S.DiscoveredProperty>>,
  NoDrift<ResponseDrift<ImportDiagnosticWire, S.Diagnostic>>,
  NoDrift<ResponseDrift<ImportScalarChangeWire, S.ImportScalarChange>>,
  NoDrift<ResponseDrift<ImportAddedValueWire, S.ImportAddedValue>>,
  NoDrift<ResponseDrift<ImportMergeDiffWire, S.ImportMergeDiff>>,
  NoDrift<ResponseDrift<ImportRowIssueWire, S.ImportRowIssue>>,
  NoDrift<ResponseDrift<ImportRowPreviewWire, S.ImportRowPreview>>,
  NoDrift<ResponseDrift<ImportUploadResponseWire, S.ImportUploadResponse>>,
  NoDrift<ResponseDrift<ImportPreviewResponseWire, S.ImportPreviewResponse>>,
  NoDrift<ResponseDrift<ImportResultWire, S.ImportResult>>,
  NoDrift<ResponseDrift<ImportRunWire, S.ImportRun>>,
  NoDrift<ResponseDrift<ImportRunDetailWire, S.ImportRunDetail>>,
  NoDrift<ResponseDrift<FixedAssignmentIdsWire, SpecFixedAssignmentIds>>,
  NoDrift<ResponseDrift<ImportFieldMapping, S.ImportFieldMapping>>,
  NoDrift<ResponseDrift<ImportRowEdit, S.ImportRowEdit>>,
  NoDrift<ResponseDrift<RowImportActionWire, S.RowImportAction>>,
  NoDrift<ResponseDrift<JobRunWire, S.JobRun>>,
  NoDrift<ResponseDrift<JobRunsResponseWire, { job_runs?: S.JobRun[]; total?: number }>>,
  NoDrift<ResponseDrift<JobRunHealthWire, S.JobRunHealth>>,
  NoDrift<ResponseDrift<JobRunHealthResponseWire, { jobs?: S.JobRunHealth[] }>>,
  NoDrift<ResponseDrift<NotificationChannelHealthWire, S.NotificationChannelHealth>>,
  NoDrift<
    ResponseDrift<
      NotificationChannelHealthResponseWire,
      { channels?: S.NotificationChannelHealth[] }
    >
  >,
  NoDrift<ResponseDrift<SourceImportIssueWire, S.MonicaImportIssue>>,
  NoDrift<ResponseDrift<SourceRelatedCountsWire, S.MonicaRowRelatedCounts>>,
  NoDrift<ResponseDrift<SourceImportResultWire, S.MonicaImportResult>>,
  NoDrift<ResponseDrift<SourceImportRowPreviewWire, S.MonicaImportRowPreview>>,
  NoDrift<ResponseDrift<SourceImportStatusWire, S.MonicaImportStatus>>,
  NoDrift<ResponseDrift<SourceImportPreviewResponseWire, S.MonicaPreviewResponse>>,
  NoDrift<ResponseDrift<SessionWire, S.SessionResponse>>,
  NoDrift<ResponseDrift<SessionsListResponseWire, { sessions?: S.SessionResponse[] }>>,
  NoDrift<ResponseDrift<RevokeOtherSessionsResponseWire, { message?: string; revoked?: number }>>,
  NoDrift<
    ResponseDrift<WebhookDeliveryHealthWire, NonNullable<S.WebhookResponse['delivery_health']>>
  >,
  NoDrift<ResponseDrift<WebhookWire, S.WebhookResponse>>,
  NoDrift<ResponseDrift<WebhookCreateResponseWire, S.WebhookCreateResponse>>,
  NoDrift<ResponseDrift<WebhookDeliveryWire, S.WebhookDeliveryResponse>>,
];

// ---------------------------------------------------------------- enums

export type EnumConformance = [
  // Issue #1997: the overridable field keys the web client renders are exactly the
  // server's allowlist.
  Assert<SameMembers<ContactFieldKey, S.ContactFieldKey>>,
  Assert<SameMembers<(typeof FEED_KINDS)[number], S.Feed['kind']>>,
  Assert<SameMembers<(typeof FEED_DETAILS)[number], S.Feed['detail']>>,
  Assert<SameMembers<(typeof GIFT_STATUSES)[number], Defined<S.Gift['status']>>>,
  Assert<SameMembers<(typeof LIFE_EVENT_CATEGORIES)[number], Defined<S.LifeEvent['category']>>>,
  Assert<SameMembers<(typeof HOUSEHOLD_TYPES)[number], Defined<S.Household['type']>>>,
  Assert<SameMembers<(typeof TIMELINE_TYPES)[number], S.TimelineItem['type']>>,
  Assert<SameMembers<OccasionEventRSVP, Defined<S.OccasionEventAttendee['rsvp']>>>,
  Assert<SameMembers<OccasionSensitivity, Defined<S.OccasionObligation['sensitivity']>>>,
  Assert<SameMembers<PreferenceLevel, Defined<S.Preference['level']>>>,
  Assert<SameMembers<PreferenceSource, Defined<S.Preference['source']>>>,
  Assert<SameMembers<RelationshipEdgeSource, Defined<S.RelationshipEdge['source']>>>,
  Assert<SameMembers<RelationshipEdgeStatus, Defined<S.RelationshipEdge['status']>>>,
  Assert<SameMembers<RelationshipEdgeSensitivity, Defined<S.RelationshipEdge['sensitivity']>>>,
  Assert<SameMembers<Reminder['recurrence'], Defined<S.Reminder['recurrence']>>>,
  Assert<SameMembers<(typeof SCORE_REASON_CODES)[number], S.ContactScoreFacet['reason_code']>>,
  Assert<SameMembers<(typeof SHARE_GRANT_ENTITY_TYPES)[number], S.ShareGrantInput['entity_type']>>,
  Assert<SameMembers<ShareGrantStatus, Defined<S.ShareGrantOwnerView['status']>>>,
  Assert<
    SameMembers<ShareGrantRevokedReason, NonNullable<S.ShareGrantOwnerView['revoked_reason']>>
  >,
  // Issue #3506: system-event tokens are an exact mirror.
  Assert<SameMembers<SystemEventType, Defined<S.SystemEvent['event_type']>>>,
  Assert<SameMembers<SystemEventSeverity, Defined<S.SystemEvent['severity']>>>,
  Assert<SameMembers<SystemEventResult, Defined<S.SystemEvent['result']>>>,
  // Audit tokens the web client does not render yet are excluded by name, not
  // widened: any other spec addition still fails this line (see register).
  Assert<
    SameMembers<AuditEntityType, Exclude<Defined<S.AuditEvent['entity_type']>, 'share_grant'>>
  >,
  Assert<
    SameMembers<
      AuditOperation,
      Exclude<
        Defined<S.AuditEvent['operation']>,
        | 'two_factor_admin_reset'
        | 'webauthn_register'
        | 'webauthn_revoke'
        | 'accept'
        | 'decline'
        | 'expire'
        | 'reconfirm'
      >
    >
  >,
  // Issue #3507: second batch token mirrors.
  Assert<SameMembers<ApiTokenAccessScope, NonNullable<S.ApiTokenInput['scopes']>[number]>>,
  // The input enum is the constrained subset; `custom` is the legacy response-only value.
  Assert<SameMembers<Exclude<ApiTokenScope, 'custom'>, Defined<S.ApiTokenInput['scope']>>>,
  Assert<SameMembers<DuplicateReason, S.DuplicatePair['reasons'][number]>>,
  Assert<SameMembers<ImportRun['format'], Defined<S.ImportRun['format']>>>,
  Assert<SameMembers<ImportRowIssue['status'], Defined<S.ImportRowIssue['status']>>>,
  Assert<SameMembers<ImportFieldMapping['action'], S.ImportFieldMapping['action']>>,
  Assert<
    SameMembers<
      NonNullable<ImportRowPreview['suggested_action']>,
      NonNullable<S.ImportRowPreview['suggested_action']>
    >
  >,
  Assert<SameMembers<ImportDiagnostic['severity'], Defined<S.Diagnostic['severity']>>>,
  Assert<SameMembers<NotificationChannelName, Defined<S.NotificationChannelHealth['channel']>>>,
  Assert<SameMembers<NotificationChannelStatus, Defined<S.NotificationChannelHealth['status']>>>,
  Assert<SameMembers<JobRunResult, Defined<S.JobRun['result']>>>,
  Assert<SameMembers<JobRunTrigger, Defined<S.JobRun['trigger']>>>,
  Assert<SameMembers<JobRunStatus, Defined<S.JobRunHealth['status']>>>,
  Assert<SameMembers<SourceImportIssueCategory, Defined<S.MonicaImportIssue['category']>>>,
  Assert<SameMembers<RowSourceAction, S.RowImportAction['action']>>,
  // The spec has not caught up with the two Meerkat parsing phases (#3456).
  Assert<
    SameMembers<
      SourceImportPhase,
      Defined<S.MonicaImportStatus['phase']> | 'parsing_database' | 'mapping'
    >
  >,
];
