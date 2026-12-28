import type { APIRequestContext, Page } from '@playwright/test';
import {
  deleteTestContact,
  expect,
  stableClick,
  test,
  uniqueDigits,
  uniqueToken,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL, E2E_CONTACT_PREFIX } from './global-setup';

// Issue #3512 (parent #3467): contact edit was only ever exercised for the
// last name (`contacts.spec.ts`), so a save that dropped a Card-only value,
// re-projected an address wrongly, or persisted a half-applied multi-valued
// field would ship green.
//
// This journey seeds a contact through the nested REST API carrying data the
// web forms cannot author directly (pronouns, a hobby PersonalInfo entry, and
// an address with the vCard "extended address" slot plus a region), edits the
// core fields a person actually changes through the detail page, saves, then
// reloads. It then asserts the persisted record through
// `GET /contacts/:id/detail`, the custom-field value through
// `GET /contacts/:id/field-values`, and the serialized CardDAV/vCard bytes
// through `GET /export/vcf?vcard_uid=`. The automatic per-test axe scan in
// `fixtures.ts` checks the reloaded detail page.

const BIRTHDAY_ISO = '1992-08-14';
const BIRTHDAY_PARTS = { year: 1992, month: 8, day: 14 };

interface SeededContact {
  ID: number;
  uid: string;
  firstname: string;
  lastname: string;
  oldStreet: string;
  apartment: string;
}

interface EditJourney {
  newLastname: string;
  newEmail: string;
  newPhone: string;
  newStreet: string;
  customLabel: string;
  customKey: string;
  oldCustomValue: string;
  newCustomValue: string;
}

/** Builds the nested payload for the seeded contact (the shape a VCF import
 * produces, and the one the frontend itself PUTs). */
function seededContactPayload(firstname: string, oldStreet: string, apartment: string) {
  return {
    card: {
      name: {
        components: [
          { kind: 'given', value: firstname },
          { kind: 'surname', value: 'Seed' },
        ],
      },
      addresses: [
        {
          components: [
            { kind: 'name', value: oldStreet },
            { kind: 'apartment', value: apartment },
            { kind: 'locality', value: 'Springfield' },
            { kind: 'region', value: 'IL' },
            { kind: 'postcode', value: '62704' },
            { kind: 'country', value: 'USA' },
          ],
          contexts: ['home'],
        },
      ],
      speakToAs: { pronouns: [{ pronouns: 'she/her' }] },
      personalInfo: [{ kind: 'hobby', value: 'sailing' }],
    },
  };
}

async function seedContact(request: APIRequestContext): Promise<SeededContact> {
  const token = uniqueToken();
  const firstname = `${E2E_CONTACT_PREFIX}Edit${token}`;
  const oldStreet = `1 Old Street ${token}`;
  const apartment = `Apt ${token} Extended`;
  const response = await request.post(`${API_BASE_URL}/contacts`, {
    data: seededContactPayload(firstname, oldStreet, apartment),
  });
  expect(
    response.ok(),
    `failed to create the edit-journey contact: ${response.status()} ${await response.text()}`,
  ).toBeTruthy();
  const body = await response.json();
  const created = body.contact || body;
  return { ID: created.id, uid: created.uid, firstname, lastname: 'Seed', oldStreet, apartment };
}

/** Creates one custom field definition and seeds a value on the contact, so
 * the detail page's inline custom-field editor has something to update. */
async function seedCustomField(
  request: APIRequestContext,
  contact: SeededContact,
  label: string,
  key: string,
  value: string,
): Promise<string> {
  const defRes = await request.post(`${API_BASE_URL}/field-definitions`, {
    data: { label, key, target: 'contact', type: 'string' },
  });
  expect(
    defRes.ok(),
    `failed to create the custom field definition: ${defRes.status()} ${await defRes.text()}`,
  ).toBeTruthy();
  const definition = (await defRes.json()).field_definition;
  const valuesRes = await request.put(`${API_BASE_URL}/contacts/${contact.ID}/field-values`, {
    data: { field_values: [{ field_definition_id: definition.id, value }] },
  });
  expect(
    valuesRes.ok(),
    `failed to seed the custom field value: ${valuesRes.status()} ${await valuesRes.text()}`,
  ).toBeTruthy();
  return definition.id;
}

async function purgeCustomField(
  request: APIRequestContext,
  definitionId: string,
  key: string,
): Promise<void> {
  // DELETE retires (ADR 0046); purge removes it so repeated runs cannot
  // accumulate definitions on the worker's account.
  await request.delete(`${API_BASE_URL}/field-definitions/${definitionId}`).catch(() => {});
  await request
    .delete(
      `${API_BASE_URL}/field-definitions/${definitionId}/purge?confirm=${encodeURIComponent(key)}`,
    )
    .catch(() => {});
}

function contactPut(page: Page, contactId: number) {
  return page.waitForResponse((response) => {
    const url = new URL(response.url());
    return (
      response.request().method() === 'PUT' && url.pathname === `/api/v1/contacts/${contactId}`
    );
  });
}

function contactFieldValuesPut(page: Page, contactId: number) {
  return page.waitForResponse((response) => {
    const url = new URL(response.url());
    return (
      response.request().method() === 'PUT' &&
      url.pathname === `/api/v1/contacts/${contactId}/field-values`
    );
  });
}

async function clickAndAwait(
  response: Promise<{ ok(): boolean; status(): number }>,
  click: () => Promise<void>,
  what: string,
): Promise<void> {
  const [saved] = await Promise.all([response, click()]);
  expect(saved.ok(), `${what} failed with HTTP ${saved.status()}`).toBeTruthy();
}

/** The birthday input has no accessible label (only a placeholder/hint), and
 * the account's date format decides the expected text. Map the placeholder
 * Playwright can read to the same date so the spec does not depend on the
 * worker user's default (eu). */
function birthdayForPlaceholder(placeholder: string | null): string {
  if (placeholder?.includes('YYYY-MM-DD')) return BIRTHDAY_ISO;
  if (placeholder?.includes('DD/MM/YYYY')) return '14/08/1992';
  if (placeholder?.includes('DD-MM-YYYY')) return '14-08-1992';
  if (placeholder?.includes('MM/DD/YYYY')) return '08/14/1992';
  return '14.08.1992';
}

function componentValue(
  address: { components?: { kind: string; value: string }[] },
  kind: string,
): string | undefined {
  return address.components?.find((component) => component.kind === kind)?.value;
}

test.describe('Contact edit journey (#3512)', () => {
  test('edits core fields, a custom field and a birthday, and keeps Card-only data', async ({
    page,
    request,
  }) => {
    const token = uniqueToken();
    const contact = await seedContact(request);
    const customLabel = `E2E Custom ${token}`;
    const customKey = `e2e_custom_${token}`;
    const journey: EditJourney = {
      newLastname: 'Edited',
      newEmail: `e2e-edit-${token}@example.com`,
      newPhone: `+1555${uniqueDigits(7)}`,
      newStreet: `99 New Avenue ${token}`,
      customLabel,
      customKey,
      oldCustomValue: `Old custom ${token}`,
      newCustomValue: `New custom ${token}`,
    };
    let definitionId: string | undefined;

    try {
      definitionId = await seedCustomField(
        request,
        contact,
        customLabel,
        customKey,
        journey.oldCustomValue,
      );

      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);
      await expect(
        page.getByRole('heading', { name: `${contact.firstname} ${contact.lastname}` }),
      ).toBeVisible();
      // The definitions load independently of the record; wait for the row
      // before trying to edit it.
      await expect(page.getByText(customLabel, { exact: true })).toBeVisible({ timeout: 15000 });

      // --- Phone: add through the inline multi-value editor -----------------
      await stableClick(page.getByRole('button', { name: 'Edit Phone' }));
      await page.getByRole('button', { name: 'Add Phone' }).click();
      await page.getByLabel('Phone', { exact: true }).fill(journey.newPhone);
      await clickAndAwait(
        contactPut(page, contact.ID),
        () => page.getByRole('button', { name: 'Save', exact: true }).click(),
        'saving the phone',
      );
      await expect(page.locator(`a[href="tel:${journey.newPhone}"]`).first()).toBeVisible();

      // --- Email: same editor, same save path ------------------------------
      await stableClick(page.getByRole('button', { name: 'Edit Email' }));
      await page.getByRole('button', { name: 'Add Email' }).click();
      await page.getByLabel('Email', { exact: true }).fill(journey.newEmail);
      await clickAndAwait(
        contactPut(page, contact.ID),
        () => page.getByRole('button', { name: 'Save', exact: true }).click(),
        'saving the email',
      );
      await expect(page.locator(`a[href="mailto:${journey.newEmail}"]`)).toBeVisible();

      // --- Address: change the street, leave the other slots alone ---------
      await stableClick(page.getByRole('button', { name: 'Edit Address' }));
      await page.getByLabel('Street', { exact: true }).fill(journey.newStreet);
      await clickAndAwait(
        contactPut(page, contact.ID),
        () => page.getByRole('button', { name: 'Save', exact: true }).click(),
        'saving the address',
      );
      await expect(page.getByText(journey.newStreet, { exact: false }).first()).toBeVisible();

      // --- Birthday: the inline EditableField, saved with the pencil icon --
      await stableClick(page.getByRole('button', { name: 'Edit Birthday' }));
      const birthdayInput = page.locator('input:focus');
      await expect(birthdayInput).toHaveCount(1);
      await birthdayInput.fill(
        birthdayForPlaceholder(await birthdayInput.getAttribute('placeholder')),
      );
      await clickAndAwait(
        contactPut(page, contact.ID),
        () => page.getByRole('button', { name: 'Save', exact: true }).click(),
        'saving the birthday',
      );

      // --- Custom field: edit a definition's value on the detail page ------
      await stableClick(page.getByRole('button', { name: `Edit ${customLabel}` }));
      await page.getByLabel('Value', { exact: true }).fill(journey.newCustomValue);
      await clickAndAwait(
        contactFieldValuesPut(page, contact.ID),
        () => page.getByRole('button', { name: 'Save', exact: true }).click(),
        'saving the custom field value',
      );
      await expect(page.getByText(journey.newCustomValue, { exact: true })).toBeVisible();

      // --- Name: the profile pencil in the header --------------------------
      await stableClick(page.locator('.edit-icon').first());
      await page.getByLabel('Last Name', { exact: true }).fill(journey.newLastname);
      await clickAndAwait(
        contactPut(page, contact.ID),
        () => page.getByRole('button', { name: 'Save', exact: true }).click(),
        'saving the name',
      );
      await expect(
        page.getByRole('heading', { name: `${contact.firstname} ${journey.newLastname}` }),
      ).toBeVisible();

      // --- Reload: the UI must render the persisted values -----------------
      await page.reload();
      await waitForLoading(page);
      await expect(
        page.getByRole('heading', { name: `${contact.firstname} ${journey.newLastname}` }),
      ).toBeVisible();
      await expect(page.locator(`a[href="mailto:${journey.newEmail}"]`)).toBeVisible();
      await expect(page.locator(`a[href="tel:${journey.newPhone}"]`).first()).toBeVisible();
      await expect(page.getByText(journey.newStreet, { exact: false }).first()).toBeVisible();
      // No stale street survives anywhere on the reloaded detail page.
      await expect(page.locator('main')).not.toContainText(contact.oldStreet);
      await expect(page.getByText(/1992/).first()).toBeVisible();
      await expect(page.getByText(journey.newCustomValue, { exact: true })).toBeVisible();

      // --- API: the persisted nested record --------------------------------
      const detailResponse = await request.get(`${API_BASE_URL}/contacts/${contact.ID}/detail`);
      expect(detailResponse.ok(), 'GET /contacts/:id/detail failed').toBeTruthy();
      const detail = await detailResponse.json();
      const record = detail.contact;
      const card = record.card;

      const surname = card.name.components.find(
        (component: { kind: string }) => component.kind === 'surname',
      )?.value;
      expect(surname).toBe(journey.newLastname);

      const emailAddresses = (card.emails || []).map((email: { address: string }) => email.address);
      expect(emailAddresses).toContain(journey.newEmail);

      const phoneNumbers = (card.phones || []).map((phone: { number: string }) => phone.number);
      expect(phoneNumbers).toContain(journey.newPhone);

      expect(card.addresses).toHaveLength(1);
      const address = card.addresses[0];
      expect(componentValue(address, 'name')).toBe(journey.newStreet);
      expect(componentValue(address, 'name')).not.toBe(contact.oldStreet);
      // The seeded extended-address slot and region must survive the flat
      // editor's round trip untouched.
      expect(componentValue(address, 'apartment')).toBe(contact.apartment);
      expect(componentValue(address, 'locality')).toBe('Springfield');
      expect(componentValue(address, 'region')).toBe('IL');
      expect(componentValue(address, 'postcode')).toBe('62704');
      expect(componentValue(address, 'country')).toBe('USA');

      const birth = (card.anniversaries || []).find(
        (anniversary: { kind: string }) => anniversary.kind === 'birth',
      );
      expect(birth?.date?.partial).toEqual(BIRTHDAY_PARTS);

      // Card-only data seeded outside the forms is untouched by every save.
      expect(card.speakToAs?.pronouns?.[0]?.pronouns).toBe('she/her');
      expect(
        (card.personalInfo || []).some(
          (info: { kind: string; value: string }) =>
            info.kind === 'hobby' && info.value === 'sailing',
        ),
      ).toBeTruthy();

      const valuesResponse = await request.get(
        `${API_BASE_URL}/contacts/${contact.ID}/field-values`,
      );
      expect(valuesResponse.ok(), 'GET /contacts/:id/field-values failed').toBeTruthy();
      const fieldValues = (await valuesResponse.json()).field_values || [];
      expect(
        fieldValues.find(
          (value: { field_definition_id: string }) => value.field_definition_id === definitionId,
        )?.value,
      ).toBe(journey.newCustomValue);

      // --- vCard: the exported Card carries the new values, not the old ----
      const vcfResponse = await request.get(
        `${API_BASE_URL}/export/vcf?vcard_uid=${encodeURIComponent(contact.uid)}`,
      );
      expect(vcfResponse.ok(), 'GET /export/vcf failed').toBeTruthy();
      const vcfLines = (await vcfResponse.text()).split(/\r?\n/);

      const emailLine = vcfLines.find(
        (line) => line.startsWith('EMAIL') && line.includes(journey.newEmail),
      );
      expect(emailLine, `no EMAIL line carrying ${journey.newEmail}`).toBeTruthy();

      const telLine = vcfLines.find(
        (line) => line.startsWith('TEL') && line.includes(journey.newPhone),
      );
      expect(telLine, `no TEL line carrying ${journey.newPhone}`).toBeTruthy();

      const adrLine = vcfLines.find((line) => line.startsWith('ADR'));
      expect(adrLine, 'no ADR line in the exported vCard').toBeTruthy();
      expect(adrLine).toContain(journey.newStreet);
      expect(adrLine).toContain(contact.apartment);
      expect(adrLine).toContain('IL');
      expect(adrLine).not.toContain(contact.oldStreet);

      const birthdayLine = vcfLines.find((line) => line.startsWith('BDAY'));
      expect(birthdayLine).toContain(BIRTHDAY_ISO);

      expect(
        vcfLines.some((line) => line.startsWith('HOBBY') && line.includes('sailing')),
      ).toBeTruthy();
      expect(
        vcfLines.some((line) => line.startsWith('PRONOUNS') && line.includes('she/her')),
      ).toBeTruthy();
    } finally {
      await deleteTestContact(request, contact.ID);
      if (definitionId) {
        await purgeCustomField(request, definitionId, journey.customKey);
      }
    }
  });
});
