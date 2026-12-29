// Issue #4491: whole lists. The server caps a page at 100 rows whatever `limit`
// asks for, so each of these follows `next_cursor`. They live apart from the
// single-page calls so that they go through those modules' exports.
import { type Circle, type CircleMember, listCircles } from './circles';
import { type Gift, getGifts } from './gifts';
import { type Household, type HouseholdMember, listHouseholds } from './households';
import { fetchAllPages } from './pages';
import { getPreferences, type Preference } from './preferences';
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

// Every household and every membership.
export async function listAllHouseholdsWithMembers(): Promise<{
  households: Household[];
  members: HouseholdMember[];
}> {
  const members: HouseholdMember[] = [];
  const households = await fetchAllPages(async (cursor) => {
    const page = await listHouseholds({ cursor, limit: 100, include_members: true });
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
