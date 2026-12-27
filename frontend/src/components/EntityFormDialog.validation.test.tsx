import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { HttpResponse } from 'msw';
import { afterEach, expect, test } from 'vitest';
import i18n from '../i18n/config';
import { mockApi, setupMswServer } from '../test/mswServer';
import EntityFormDialog from './EntityFormDialog';

setupMswServer();

afterEach(async () => {
  cleanup();
  await i18n.changeLanguage('en');
});

// Issue #4101: POST /entities is behind ValidateJSONMiddleware, so its
// VALIDATION_ERROR carries field_reasons alongside the generic
// validation_request_failed reason. The component shows the translated
// per-field reason instead of the generic message or the English details.
test('shows a translated field error from a middleware-validated route', async () => {
  await i18n.changeLanguage('de');
  mockApi(
    'post',
    '/entities',
    HttpResponse.json(
      {
        error: {
          code: 'VALIDATION_ERROR',
          message: 'Request validation failed',
          details: { Name: 'Name must be at most 200 characters' },
          reason_code: 'validation_request_failed',
          field_reasons: {
            Name: {
              reason_code: 'validation_max',
              reason_params: { field: 'Name', max: '200' },
            },
          },
        },
      },
      { status: 400 },
    ),
  );

  render(<EntityFormDialog open kind="organisation" onClose={() => {}} onSaved={() => {}} />);
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Acme' } });
  fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));

  const alert = await screen.findByRole('alert');
  expect(alert).toHaveTextContent('Name darf höchstens 200 Zeichen lang sein');
  expect(alert).not.toHaveTextContent('Name must be at most 200 characters');
});
