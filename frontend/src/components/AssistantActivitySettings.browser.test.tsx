import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import { page } from 'vitest/browser';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider } from '../DateFormatProvider';
import AssistantActivitySettings from './AssistantActivitySettings';

afterEach(cleanup);

vi.mock('../api/mcpCalls', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/mcpCalls')>();
  return {
    ...actual,
    listMcpCalls: vi.fn(async () => ({
      items: [
        {
          id: 1,
          api_token_id: 3,
          token_name: 'Claude Desktop',
          credential_kind: 'api_token',
          tool: 'search_contacts',
          operation: 'searchAll',
          result: 'succeeded',
          reason_code: '',
          duration_ms: 18,
          request_id: 'req-1',
          params_truncated: false,
          response_truncated: false,
          created_at: '2026-12-08T10:15:00Z',
        },
      ],
      next_cursor: '',
      limit: 25,
    })),
  };
});

test('fits a 320px Settings column without horizontal overflow', async () => {
  await page.viewport(320, 700);
  render(
    <DateFormatProvider>
      <SnackbarProvider>
        <div style={{ padding: 16 }}>
          <AssistantActivitySettings />
        </div>
      </SnackbarProvider>
    </DateFormatProvider>,
  );
  await screen.findByText('search_contacts');
  const doc = document.documentElement;
  const offenders = [...document.querySelectorAll('*')]
    .filter((e) => !e.closest('table') && e.getBoundingClientRect().right > doc.clientWidth + 1)
    .map(
      (e) =>
        `${e.tagName}.${(e as HTMLElement).className.toString().slice(0, 60)} ${Math.round(e.getBoundingClientRect().right)}`,
    );
  expect(offenders, `scrollWidth ${doc.scrollWidth}`).toEqual([]);
});
