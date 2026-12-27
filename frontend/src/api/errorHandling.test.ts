import { describe, expect, test } from 'vitest';
import { getErrorMessage } from '../utils/errorHandler';
import { UserFacingError } from '../utils/userFacingError';
import { extractDetailMessage, handleResponse } from './errorHandling';

describe('extractDetailMessage', () => {
  test('returns null for null, undefined, and non-objects', () => {
    expect(extractDetailMessage(null)).toBeNull();
    expect(extractDetailMessage(undefined)).toBeNull();
  });

  test('prefers the reason field over other values', () => {
    expect(extractDetailMessage({ reason: 'Rate limit exceeded', email: 'Invalid email' })).toBe(
      'Rate limit exceeded',
    );
  });

  test('joins string values from the details object', () => {
    expect(
      extractDetailMessage({ email: 'Email already taken', username: 'Username too short' }),
    ).toBe('Email already taken Username too short');
  });

  test('collects strings from array values', () => {
    expect(extractDetailMessage({ fields: ['First error', 'Second error'] })).toBe(
      'First error Second error',
    );
  });

  test('ignores empty strings and non-string values', () => {
    expect(extractDetailMessage({ a: '', b: 42, c: { nested: true } })).toBeNull();
  });

  test('a whitespace-only reason falls back to the remaining details (#3468)', () => {
    expect(extractDetailMessage({ reason: '  ', email: 'Email taken' })).toBe('Email taken');
    expect(extractDetailMessage({ reason: '  ' })).toBeNull();
  });

  test('trims a detail value (#3468)', () => {
    expect(extractDetailMessage({ detail: '  x  ' })).toBe('x');
  });

  test('drops blank entries from an array (#3468)', () => {
    expect(extractDetailMessage({ fields: ['', '  ', 'a'] })).toBe('a');
  });
});

describe('handleResponse', () => {
  const jsonResponse = (body: unknown, status = 200) =>
    new Response(JSON.stringify(body), { status });

  test('a failure rejects with a UserFacingError so its server message is shown (#2920)', async () => {
    const rejection = handleResponse(
      jsonResponse({ error: { message: 'Name already taken' } }, 409),
      'fallback',
    );
    await expect(rejection).rejects.toBeInstanceOf(UserFacingError);
    const err = await rejection.catch((e: unknown) => e);
    expect(getErrorMessage(err)).toBe('Name already taken');
  });

  test('returns the parsed body for a successful JSON response', async () => {
    await expect(handleResponse(jsonResponse({ id: 1, name: 'Ada' }), 'fallback')).resolves.toEqual(
      {
        id: 1,
        name: 'Ada',
      },
    );
  });

  test('returns an empty object for a successful empty body', async () => {
    await expect(handleResponse(new Response('', { status: 200 }), 'fallback')).resolves.toEqual(
      {},
    );
  });

  test('wraps a successful non-object body in a message field', async () => {
    await expect(handleResponse(jsonResponse('done'), 'fallback')).resolves.toEqual({
      message: 'done',
    });
  });

  test('throws the field detail message from a structured backend error', async () => {
    const response = jsonResponse(
      {
        error: {
          code: 'VALIDATION',
          message: 'Validation failed',
          details: { email: 'Email already registered' },
        },
      },
      400,
    );
    await expect(handleResponse(response, 'fallback')).rejects.toThrow('Email already registered');
  });

  test('prefers translated field_reasons over the English details (issue #4101)', async () => {
    const response = jsonResponse(
      {
        error: {
          code: 'VALIDATION_ERROR',
          message: 'Request validation failed',
          details: { Name: 'server English detail' },
          reason_code: 'validation_request_failed',
          field_reasons: {
            Name: { reason_code: 'validation_required', reason_params: { field: 'Name' } },
          },
        },
      },
      400,
    );
    await expect(handleResponse(response, 'fallback')).rejects.toThrow('Name is required');
  });

  test('falls back to details when a field reason cannot be translated (#4101)', async () => {
    const response = jsonResponse(
      {
        error: {
          code: 'VALIDATION_ERROR',
          message: 'Request validation failed',
          details: { Name: 'Name is required' },
          field_reasons: {
            Name: { reason_code: 'not_a_real_code', reason_params: { field: 'Name' } },
          },
        },
      },
      400,
    );
    await expect(handleResponse(response, 'fallback')).rejects.toThrow('Name is required');
  });

  test('uses a param-free field reason when present', async () => {
    const response = jsonResponse(
      {
        error: {
          code: 'VALIDATION_ERROR',
          message: 'Request validation failed',
          details: { Bundle: 'Unsupported account bundle version' },
          field_reasons: { Bundle: { reason_code: 'bundle_version_unsupported' } },
        },
      },
      400,
    );
    await expect(handleResponse(response, 'fallback')).rejects.toThrow(
      'This account bundle was made by an unsupported version',
    );
  });

  test('falls back to details for malformed field_reasons', async () => {
    const shapes: unknown[] = [
      undefined,
      'oops',
      {},
      { Name: null },
      { Name: 'oops' },
      { Name: { reason_code: 7 } },
      { Name: { reason_code: 'validation_required', reason_params: 'oops' } },
    ];
    for (const field_reasons of shapes) {
      const response = jsonResponse(
        {
          error: {
            code: 'VALIDATION_ERROR',
            message: 'Request validation failed',
            details: { Name: 'Name is required' },
            field_reasons,
          },
        },
        400,
      );
      await expect(handleResponse(response, 'fallback')).rejects.toThrow('Name is required');
    }
  });

  test('falls back to the error message when there are no details', async () => {
    const response = jsonResponse(
      { error: { code: 'NOT_FOUND', message: 'Contact not found' } },
      404,
    );
    await expect(handleResponse(response, 'fallback')).rejects.toThrow('Contact not found');
  });

  test('handles the simple string error format', async () => {
    await expect(
      handleResponse(jsonResponse({ error: 'Something broke' }, 500), 'fallback'),
    ).rejects.toThrow('Something broke');
  });

  test('uses a top-level message field when present', async () => {
    await expect(
      handleResponse(jsonResponse({ message: 'Too many requests' }, 429), 'fallback'),
    ).rejects.toThrow('Too many requests');
  });

  test('a 429 lockout surfaces the message, not the terse error label (issue #1352)', async () => {
    await expect(
      handleResponse(
        jsonResponse(
          {
            error: 'Account temporarily locked',
            message: 'Too many failed verification attempts. Please try again later.',
            retry_after: 60,
          },
          429,
        ),
        'fallback',
      ),
    ).rejects.toThrow('Too many failed verification attempts. Please try again later.');
  });

  test('trims a 429 lockout message and falls through when it is blank (#3468)', async () => {
    await expect(
      handleResponse(
        jsonResponse({ error: 'Account temporarily locked', message: '  wait  ' }, 429),
        'fallback',
      ),
    ).rejects.toThrow('wait');

    await expect(
      handleResponse(
        jsonResponse({ error: 'Account temporarily locked', message: '   ' }, 429),
        'fallback',
      ),
    ).rejects.toThrow('Account temporarily locked');
  });

  test('uses a plain-text error body as the message', async () => {
    await expect(
      handleResponse(new Response('Bad Gateway', { status: 502 }), 'fallback'),
    ).rejects.toThrow('Bad Gateway');
  });

  test('falls back to the provided message for an empty error body', async () => {
    await expect(
      handleResponse(new Response('', { status: 500 }), 'Request failed'),
    ).rejects.toThrow('Request failed');
  });
});
