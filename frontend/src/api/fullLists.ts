// Issues #4491 and #4531: whole lists. The server caps a page at 100 rows whatever `limit`
// asks for, so each of these follows `next_cursor`. They live apart from the
// single-page calls so that they go through those modules' exports.
import { type Circle, type CircleMember, listCircles } from './circles';
import { type ConversationAgenda, getConversationAgenda } from './conversationAgenda';
import { type Entity, type EntityKind, listEntities } from './entities';
import {
  type ExternalActivity,
  type ExternalIdentity,
  getExternalActivities,
  getExternalIdentities,
} from './externalLinks';
import { type Gift, getGifts } from './gifts';
import { type Household, type HouseholdMember, listHouseholds } from './households';
import { getLifeEvents, type LifeEvent } from './lifeEvents';
import { getOccasionEvents, type OccasionEvent } from './occasionEvents';
import { getOccasionObligations, type OccasionObligation } from './occasionObligations';
import { fetchAllPages } from './pages';
import { getPreferences, type Preference } from './preferences';
import {
  getRelationshipEdges,
  listSuggestedRelationshipEdges,
  type RelationshipEdge,
} from './relationshipEdges';
import { type ContactTag, listTags, type Tag } from './tags';

// Every circle and every membership: the server returns the members of the
// circles on each page only.
export async function listAllCirclesWithMembers(): Promise<{
  circles: Circle[];
  members: CircleMember[];
}> {
  const members: CircleMember[] = [];
  const circles = await fetchAllPages(async (cursor) => {
    const page = await listCircles({ cursor, limit: 100, include_members: true });
    members.push(...(page.members || []));
    return { items: page.circles || [], next_cursor: page.next_cursor };
  });
  return { circles, members };
}

// Every tag and every tagged contact.
export async function listAllTagsWithContacts(): Promise<{
  tags: Tag[];
  contacts: ContactTag[];
}> {
  const contacts: ContactTag[] = [];
  const tags = await fetchAllPages(async (cursor) => {
    const page = await listTags({ cursor, limit: 100, include_contacts: true });
    contacts.push(...(page.contacts || []));
    return { items: page.tags || [], next_cursor: page.next_cursor };
  });
  return { tags, contacts };
}

// Every household and every membership, or only the households that hold one contact.
export async function listAllHouseholdsWithMembers(params?: {
  member_vcard_uid?: string;
}): Promise<{
  households: Household[];
  members: HouseholdMember[];
}> {
  const members: HouseholdMember[] = [];
  const households = await fetchAllPages(async (cursor) => {
    const page = await listHouseholds({ ...params, cursor, limit: 100, include_members: true });
    members.push(...(page.members || []));
    return { items: page.households || [], next_cursor: page.next_cursor };
  });
  return { households, members };
}

// Every preference of one contact.
export async function listAllPreferences(entityId: string): Promise<Preference[]> {
  return fetchAllPages(async (cursor) => {
    const page = await getPreferences({ entityId, cursor, limit: 100 });
    return { items: page.preferences || [], next_cursor: page.next_cursor };
  });
}

// Every gift of one contact.
export async function listAllGifts(entityId: string): Promise<Gift[]> {
  return fetchAllPages(async (cursor) => {
    const page = await getGifts({ entityId, cursor, limit: 100 });
    return { items: page.gifts || [], next_cursor: page.next_cursor };
  });
}

// Every one-off event.
export async function listAllOccasionEvents(): Promise<OccasionEvent[]> {
  return fetchAllPages(async (cursor) => {
    const page = await getOccasionEvents({ cursor, limit: 100 });
    return { items: page.occasion_events || [], next_cursor: page.next_cursor };
  });
}

// Every occasion obligation of one contact.
export async function listAllOccasionObligations(entityId: string): Promise<OccasionObligation[]> {
  return fetchAllPages(async (cursor) => {
    const page = await getOccasionObligations({ entityId, cursor, limit: 100 });
    return { items: page.occasion_obligations || [], next_cursor: page.next_cursor };
  });
}

// Every relationship edge of one contact.
export async function listAllRelationshipEdges(contactId: string): Promise<RelationshipEdge[]> {
  return fetchAllPages(async (cursor) => {
    const page = await getRelationshipEdges({ contactId, cursor, limit: 100 });
    return { items: page.relationship_edges || [], next_cursor: page.next_cursor };
  });
}

// Every external identity of one contact.
export async function listAllExternalIdentities(contactId: string): Promise<ExternalIdentity[]> {
  return fetchAllPages(async (cursor) => {
    const page = await getExternalIdentities({ contactId, cursor, limit: 100 });
    return { items: page.external_identities || [], next_cursor: page.next_cursor };
  });
}

// Every external activity of one contact.
export async function listAllExternalActivities(contactId: string): Promise<ExternalActivity[]> {
  return fetchAllPages(async (cursor) => {
    const page = await getExternalActivities({ contactId, cursor, limit: 100 });
    return { items: page.external_activities || [], next_cursor: page.next_cursor };
  });
}

// The whole conversation agenda of one contact.
export async function listAllConversationAgenda(entityId: string): Promise<ConversationAgenda[]> {
  return fetchAllPages(async (cursor) => {
    const page = await getConversationAgenda({ entityId, cursor, limit: 100 });
    return { items: page.conversation_agenda || [], next_cursor: page.next_cursor };
  });
}

// Every life event of one contact.
export async function listAllLifeEvents(entityId: string): Promise<LifeEvent[]> {
  return fetchAllPages(async (cursor) => {
    const page = await getLifeEvents({ entity_id: entityId, cursor, limit: 100 });
    return { items: page.life_events || [], next_cursor: page.next_cursor };
  });
}

// Every suggested relationship edge, across all contacts.
export async function listAllSuggestedRelationshipEdges(): Promise<RelationshipEdge[]> {
  return fetchAllPages(async (cursor) => {
    const page = await listSuggestedRelationshipEdges({ cursor, limit: 100 });
    return { items: page.relationship_edges || [], next_cursor: page.next_cursor };
  });
}

// Every entity of one kind, in the server's default order.
export async function listAllEntities(kind: EntityKind): Promise<Entity[]> {
  return fetchAllPages(async (cursor) => {
    const page = await listEntities({ kind, cursor, limit: 100 });
    return { items: page.entities, next_cursor: page.next_cursor };
  });
}
