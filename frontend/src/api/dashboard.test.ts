import { expect, test } from 'vitest';

import { mockApi, setupMswServer } from '../test/mswServer';
import { getDashboard } from './dashboard';

setupMswServer();

test('getDashboard asks for pet birthdays only when includePets is set (issue #3839)', async () => {
  const plain = mockApi('get', '/dashboard', {});
  await getDashboard();
  expect(plain[0].search.has('include_pets')).toBe(false);

  const withPets = mockApi('get', '/dashboard', {});
  await getDashboard({ includePets: true });
  expect(withPets[0].search.get('include_pets')).toBe('true');
});
