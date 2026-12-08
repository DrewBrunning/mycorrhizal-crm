import { afterEach, describe, expect, test, vi } from 'vitest';
import {
  copyContactMarkdown,
  downloadContactMarkdown,
  EXPORT_FIELD_SECTIONS,
  type ExportLossPreflightResponse,
  exportAccountBundle,
  exportContact,
  exportContacts,
  exportContactsAsVcf,
  exportDataAsCsv,
  exportLossPreflight,
  filenameFromContentDisposition,
  PREFLIGHT_FORMAT,
  parseExportLossHeader,
} from './export';

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

let capturedLink: HTMLAnchorElement | null = null;

function stubDownloadEnvironment(): {
  createObjectURL: ReturnType<typeof vi.fn>;
  revokeObjectURL: ReturnType<typeof vi.fn>;
  click: ReturnType<typeof vi.fn>;
} {
  capturedLink = null;
  const createObjectURL = vi.fn(() => 'blob:http://localhost:7300/export-123');
  const revokeObjectURL = vi.fn();
  const click = vi.spyOn(HTMLElement.prototype, 'click').mockImplementation(function (
    this: HTMLElement,
  ) {
    capturedLink = this as HTMLAnchorElement;
  });
  vi.stubGlobal('URL', { ...URL, createObjectURL, revokeObjectURL });
  return { createObjectURL, revokeObjectURL, click };
}

function fileResponse(
  filename?: string,
  headers?: Record<string, string>,
): Record<string, unknown> {
  return {
    ok: true,
    headers: new Headers({
      ...(filename ? { 'Content-Disposition': `attachment; filename="${filename}"` } : {}),
      ...headers,
    }),
    blob: async () => new Blob(['exported-data']),
  };
}

function errorResponse() {
  return {
    ok: false,
    status: 400,
    statusText: 'Bad Request',
    json: async () => ({
      error: { code: 'VALIDATION_ERROR', message: 'nope', details: { name: 'Required' } },
      request_id: 'req-1',
    }),
  };
}

describe('EXPORT_FIELD_SECTIONS', () => {
  test('mirrors the backend section tokens with their sensitivity flags', () => {
    expect(EXPORT_FIELD_SECTIONS).toHaveLength(16);
    const tokens = EXPORT_FIELD_SECTIONS.map((s) => s.token);
    expect(tokens).toContain('emails');
    expect(tokens).toContain('phones');
    expect(tokens).toContain('related_to');
    expect(EXPORT_FIELD_SECTIONS.find((s) => s.token === 'related_to')?.sensitive).toBe(true);
    expect(EXPORT_FIELD_SECTIONS.find((s) => s.token === 'custom_fields')?.sensitive).toBe(true);
    expect(EXPORT_FIELD_SECTIONS.find((s) => s.token === 'addresses')?.sensitive).toBe(true);
    expect(EXPORT_FIELD_SECTIONS.find((s) => s.token === 'emails')?.sensitive).toBe(false);
  });
});

describe('exportDataAsCsv', () => {
  test('GETs /export and downloads using the Content-Disposition filename', async () => {
    const { createObjectURL, revokeObjectURL, click } = stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(fileResponse('contacts-2026.csv'));
    vi.stubGlobal('fetch', fetchMock);

    await exportDataAsCsv();

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/api/v1/export');
    expect(init.method).toBe('GET');
    expect(capturedLink?.download).toBe('contacts-2026.csv');
    expect(capturedLink?.href).toBe('blob:http://localhost:7300/export-123');
    expect(click).toHaveBeenCalledTimes(1);
    expect(createObjectURL).toHaveBeenCalledWith(expect.any(Blob));
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:http://localhost:7300/export-123');
  });

  test('falls back to the default filename when Content-Disposition is missing', async () => {
    stubDownloadEnvironment();
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(fileResponse()));

    await exportDataAsCsv();

    expect(capturedLink?.download).toBe('mycorrhizal-export.csv');
  });

  test('throws an ApiError when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));

    await expect(exportDataAsCsv()).rejects.toMatchObject({
      code: 'VALIDATION_ERROR',
      status: 400,
    });
  });
});

describe('exportAccountBundle (issue #2678)', () => {
  test('GETs /export/account and downloads the JSON bundle under its own filename', async () => {
    const { createObjectURL, click } = stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(fileResponse('mycorrhizal-account.json'));
    vi.stubGlobal('fetch', fetchMock);

    await exportAccountBundle();

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toMatch(/\/api\/v1\/export\/account$/);
    expect(init.method).toBe('GET');
    expect(capturedLink?.download).toBe('mycorrhizal-account.json');
    expect(click).toHaveBeenCalledTimes(1);
    expect(createObjectURL).toHaveBeenCalledWith(expect.any(Blob));
  });

  test('falls back to a .json filename without Content-Disposition', async () => {
    stubDownloadEnvironment();
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(fileResponse()));

    await exportAccountBundle();

    expect(capturedLink?.download).toBe('mycorrhizal-account-bundle.json');
  });

  test('a failed export throws and downloads nothing', async () => {
    const { click } = stubDownloadEnvironment();
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));

    await expect(exportAccountBundle()).rejects.toMatchObject({ code: 'VALIDATION_ERROR' });
    expect(click).not.toHaveBeenCalled();
  });
});

describe('exportContacts', () => {
  test('jscontact export sends sections and include_sensitive to /export/jscontact', async () => {
    const { createObjectURL } = stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(fileResponse());
    vi.stubGlobal('fetch', fetchMock);

    await exportContacts('jscontact', { sections: ['emails', 'phones'], includeSensitive: true });

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/api/v1/export/jscontact');
    expect(url).toContain('sections=emails%2Cphones');
    expect(url).toContain('include_sensitive=true');
    expect(init.method).toBe('GET');
    expect(capturedLink?.download).toBe('mycorrhizal-contacts.jscontact.json');
    expect(createObjectURL).toHaveBeenCalledWith(expect.any(Blob));
  });

  test('vcf4 export hits /export/vcf without a version param', async () => {
    stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(fileResponse());
    vi.stubGlobal('fetch', fetchMock);

    await exportContacts('vcf4', { sections: ['emails', 'phones'], includeSensitive: false });

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/api/v1/export/vcf?');
    expect(url).toContain('sections=emails%2Cphones');
    expect(url).not.toContain('version=');
    expect(url).not.toContain('include_sensitive');
    expect(init.method).toBe('GET');
    expect(capturedLink?.download).toBe('mycorrhizal-contacts.vcf');
  });

  test('vcf3 export appends version=3 and uses the v3 filename', async () => {
    stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(fileResponse());
    vi.stubGlobal('fetch', fetchMock);

    await exportContacts('vcf3', { sections: ['emails'], includeSensitive: false });

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/api/v1/export/vcf?');
    expect(url).toContain('version=3');
    expect(init.method).toBe('GET');
    expect(capturedLink?.download).toBe('mycorrhizal-contacts-v3.vcf');
  });

  test('throws an ApiError when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));

    await expect(
      exportContacts('vcf4', { sections: ['emails'], includeSensitive: false }),
    ).rejects.toMatchObject({
      code: 'VALIDATION_ERROR',
      status: 400,
    });
  });
});

describe('exportContact', () => {
  test('defaults to every section token when no selection is given', async () => {
    stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(fileResponse());
    vi.stubGlobal('fetch', fetchMock);

    await exportContact('vcf4', 'uid-1');

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/api/v1/export/vcf?');
    expect(url).toContain('vcard_uid=uid-1');
    // One comma-joined sections parameter: the backend's c.Query reads only
    // the first occurrence of a repeated key, so one-per-token would silently
    // export only emails.
    const parsed = new URLSearchParams((url as string).split('?')[1]);
    expect(parsed.getAll('sections')).toEqual([
      EXPORT_FIELD_SECTIONS.map((s) => s.token).join(','),
    ]);
    expect(url).not.toContain('include_sensitive');
    expect(init.method).toBe('GET');
    expect(capturedLink?.download).toBe('uid-1.vcf');
  });

  test('scopes to the selected sections and honors include_sensitive for vcf3', async () => {
    stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(fileResponse());
    vi.stubGlobal('fetch', fetchMock);

    await exportContact('vcf3', 'uid-1', { sections: ['emails'], includeSensitive: true });

    const [url] = fetchMock.mock.calls[0];
    expect(url).toContain('vcard_uid=uid-1');
    expect(url).toContain('sections=emails');
    expect(url).toContain('include_sensitive=true');
    expect(url).toContain('version=3');
    expect(capturedLink?.download).toBe('uid-1.vcf');
  });

  test('jscontact export adds vcard_uid and names the file after the uid', async () => {
    stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(fileResponse());
    vi.stubGlobal('fetch', fetchMock);

    await exportContact('jscontact', 'uid-1');

    const [url] = fetchMock.mock.calls[0];
    expect(url).toContain('/api/v1/export/jscontact');
    expect(url).toContain('vcard_uid=uid-1');
    expect(capturedLink?.download).toBe('uid-1.json');
  });

  test('throws an ApiError when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));

    await expect(exportContact('vcf4', 'uid-1')).rejects.toMatchObject({
      code: 'VALIDATION_ERROR',
      status: 400,
    });
  });
});

describe('exportContactsAsVcf', () => {
  test('exports every section to /export/vcf as vCard 4.0', async () => {
    stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(fileResponse());
    vi.stubGlobal('fetch', fetchMock);

    await exportContactsAsVcf();

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/api/v1/export/vcf?');
    expect(url).toContain('sections=emails%2Cphones%2Caddresses');
    expect(url).not.toContain('version=');
    expect(init.method).toBe('GET');
    expect(capturedLink?.download).toBe('mycorrhizal-contacts.vcf');
  });

  test('propagates an ApiError when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));

    await expect(exportContactsAsVcf()).rejects.toMatchObject({
      code: 'VALIDATION_ERROR',
      status: 400,
    });
  });
});

describe('PREFLIGHT_FORMAT', () => {
  test('maps the frontend format enum to the backend wire tokens', () => {
    expect(PREFLIGHT_FORMAT).toEqual({
      vcf4: 'vcard4',
      vcf3: 'vcard3',
      jscontact: 'jscontact',
    });
  });
});

describe('exportLossPreflight', () => {
  test('requests /export/preflight with format, sections and include_sensitive', async () => {
    const payload: ExportLossPreflightResponse = {
      format: 'vcard4',
      contact_count: 1,
      diagnostics: [
        {
          format: 'vcard4',
          contact_id: 1,
          contact_name: 'Ada Lovelace',
          vcard_uid: 'urn:uuid:ada',
          severity: 'warn',
          concept: 'crm.gender',
          bucket: 'unsupported',
          reason: 'free-text CRM concept, deliberately not vCard GENDER',
          message: 'CRM-only field has no home in this export format and is dropped from the file',
        },
      ],
    };
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => payload,
    });
    vi.stubGlobal('fetch', fetchMock);

    const got = await exportLossPreflight('vcf4', {
      sections: ['emails', 'related_to'],
      includeSensitive: true,
    });

    expect(got).toEqual(payload);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/api/v1/export/preflight?');
    expect(url).toContain('format=vcard4');
    expect(url).toContain('sections=emails%2Crelated_to');
    expect(url).toContain('include_sensitive=true');
    expect(init.method).toBe('GET');
  });

  test('adds vcard_uid when scoping to a single contact', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ format: 'vcard4', contact_count: 1, diagnostics: [] }),
      }),
    );

    await exportLossPreflight('vcf4', { sections: ['emails'], includeSensitive: false }, 'uid-1');

    const [url] = vi.mocked(fetch).mock.calls[0] as [string] as [string];
    expect(url).toContain('vcard_uid=uid-1');
  });

  test('throws an ApiError when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));

    await expect(
      exportLossPreflight('vcf4', { sections: ['emails'], includeSensitive: false }),
    ).rejects.toMatchObject({
      code: 'VALIDATION_ERROR',
      status: 400,
    });
  });
});

describe('parseExportLossHeader', () => {
  test('decodes the URL-encoded loss-report header on a file download', () => {
    const payload = {
      format: 'vcard4',
      count: 1,
      truncated: false,
      diagnostics: [
        {
          format: 'vcard4',
          contact_id: 1,
          contact_name: 'Ada Lovelace',
          vcard_uid: 'urn:uuid:ada',
          severity: 'warn',
          concept: 'crm.gender',
          bucket: 'unsupported',
          reason: 'free-text CRM concept',
          message: 'CRM-only field has no home',
        },
      ],
    };
    const response = {
      headers: new Headers({
        'X-Mycorrhizal-Export-Loss-Report': encodeURIComponent(JSON.stringify(payload)),
      }),
    } as Response;

    expect(parseExportLossHeader(response)).toEqual(payload);
  });

  test('returns null when the header is absent', () => {
    const response = { headers: new Headers() } as Response;
    expect(parseExportLossHeader(response)).toBeNull();
  });

  test('returns null when the header is not valid JSON', () => {
    const response = {
      headers: new Headers({ 'X-Mycorrhizal-Export-Loss-Report': 'not-json' }),
    } as Response;
    expect(parseExportLossHeader(response)).toBeNull();
  });
});

function markdownResponse(text: string, disposition?: string): Record<string, unknown> {
  return {
    ok: true,
    headers: new Headers(disposition ? { 'Content-Disposition': disposition } : {}),
    text: async () => text,
  };
}

describe('filenameFromContentDisposition', () => {
  test('prefers the UTF-8 filename* over the ASCII fallback', () => {
    expect(
      filenameFromContentDisposition(
        `attachment; filename="Zoe.md"; filename*=UTF-8''Zo%C3%AB.md`,
        'x.md',
      ),
    ).toBe('Zoë.md');
  });

  test('falls back to filename, then to the default', () => {
    expect(filenameFromContentDisposition('attachment; filename="a.md"', 'x.md')).toBe('a.md');
    expect(filenameFromContentDisposition(null, 'x.md')).toBe('x.md');
  });

  test('ignores a malformed filename* and uses the fallback', () => {
    expect(
      filenameFromContentDisposition(
        `attachment; filename="a.md"; filename*=UTF-8''%E0%A4%A`,
        'x.md',
      ),
    ).toBe('a.md');
  });
});

describe('contact Markdown export', () => {
  test('download GETs /contacts/:id/export.md without include_sensitive and saves the header filename', async () => {
    const { createObjectURL, click } = stubDownloadEnvironment();
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(
        markdownResponse('# Ada\n', `attachment; filename="Ada.md"; filename*=UTF-8''Ada.md`),
      );
    vi.stubGlobal('fetch', fetchMock);

    await downloadContactMarkdown(42);

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/api/v1/contacts/42/export.md');
    expect(url).not.toContain('include_sensitive');
    expect(init.method).toBe('GET');
    expect(capturedLink?.download).toBe('Ada.md');
    expect(click).toHaveBeenCalledTimes(1);
    const blob = createObjectURL.mock.calls[0][0] as Blob;
    expect(await blob.text()).toBe('# Ada\n');
    expect(blob.type).toContain('text/markdown');
  });

  test('download falls back to a default filename', async () => {
    stubDownloadEnvironment();
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(markdownResponse('x')));
    await downloadContactMarkdown(7);
    expect(capturedLink?.download).toBe('contact-7.md');
  });

  test('passes include_sensitive only when explicitly requested', async () => {
    stubDownloadEnvironment();
    const fetchMock = vi.fn().mockResolvedValueOnce(markdownResponse('x'));
    vi.stubGlobal('fetch', fetchMock);
    await downloadContactMarkdown(7, { includeSensitive: true });
    expect(fetchMock.mock.calls[0][0]).toContain('include_sensitive=true');
  });

  test('copy writes the exact response text to the clipboard', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { clipboard: { writeText } });
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(markdownResponse('# Ada\n\nbody')));

    await copyContactMarkdown(42);

    expect(writeText).toHaveBeenCalledWith('# Ada\n\nbody');
  });

  test('copy rejects when the clipboard write fails', async () => {
    vi.stubGlobal('navigator', {
      clipboard: { writeText: vi.fn().mockRejectedValue(new Error('denied')) },
    });
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(markdownResponse('x')));
    await expect(copyContactMarkdown(42)).rejects.toThrow('denied');
  });

  test('copy rejects when no clipboard is available', async () => {
    vi.stubGlobal('navigator', {});
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(markdownResponse('x')));
    await expect(copyContactMarkdown(42)).rejects.toThrow();
  });

  test('a 404 (other account / unknown contact) rejects and writes nothing', async () => {
    const writeText = vi.fn();
    vi.stubGlobal('navigator', { clipboard: { writeText } });
    const click = vi.spyOn(HTMLElement.prototype, 'click').mockImplementation(() => {});
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ...errorResponse(), status: 404 }));

    await expect(copyContactMarkdown(9)).rejects.toMatchObject({ status: 404 });
    await expect(downloadContactMarkdown(9)).rejects.toMatchObject({ status: 404 });
    expect(writeText).not.toHaveBeenCalled();
    expect(click).not.toHaveBeenCalled();
  });
});
