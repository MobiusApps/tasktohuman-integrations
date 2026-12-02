// OAuth 2 sign-in: the user signs in to TaskToHuman, picks a workspace and Test or Live on its consent page, and Zapier
// keeps the access and refresh tokens in authData. PKCE (enablePkce) and the refresh after a 401 (autoRefresh) are
// Zapier's. The client id and secret come from the app's environment (`zapier-platform env:set`), never from code.
// Token requests go form-encoded to the token endpoint with the secret in the body (client_secret_post). The test is
// GET /v1/me; the label names the workspace and the mode, never a token.
import type { Bundle, HttpRequestOptions, ZObject } from 'zapier-platform-core';
import { appUrl, baseUrl, call } from './api.js';

interface Me {
  workspace?: { name?: string | null };
  key?: { mode?: string };
}

interface TokenAnswer {
  access_token?: unknown;
  refresh_token?: unknown;
  error?: unknown;
}

export const TOKEN_PATH = '/api/auth/oauth/token';
export const SCOPE = 'tasks';

export async function testAuth(z: ZObject): Promise<Me> {
  return call<Me>(z, 'GET', '/v1/me');
}

/** "Shop · Test" or "Shop · Live". Zapier hands the test's answer in as inputData. */
export async function connectionLabel(_z: ZObject, bundle: Bundle): Promise<string> {
  const me = (bundle.inputData ?? {}) as Me & { 'workspace__name'?: string; 'key__mode'?: string };
  const name = me.workspace?.name ?? me.workspace__name ?? 'TaskToHuman';
  const mode = me.key?.mode ?? me.key__mode;
  return `${name} · ${mode === 'test' ? 'Test' : 'Live'}`;
}

const clientCredentials = () => ({
  client_id: process.env.CLIENT_ID ?? '',
  client_secret: process.env.CLIENT_SECRET ?? '',
});

/** The OAuth `error` code of a refused token request, only when it looks like one (nothing else is echoed). */
function oauthError(body: TokenAnswer | null): string {
  return typeof body?.error === 'string' && /^[a-z_]{1,40}$/.test(body.error) ? body.error : 'unknown_error';
}

/** POSTs a form to the token endpoint; returns the tokens or throws an error naming the OAuth `error` code only. */
async function tokenRequest(z: ZObject, bundle: Bundle, form: Record<string, string>, refreshing: boolean) {
  const request: HttpRequestOptions & { url: string } = {
    url: `${baseUrl()}${TOKEN_PATH}`,
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ ...form, ...clientCredentials() }).toString(),
    skipThrowForStatus: true,
  };
  let status: number;
  let body: TokenAnswer | null = null;
  try {
    const response = await z.request(request);
    status = response.status;
    try {
      body = response.content ? (JSON.parse(response.content) as TokenAnswer) : null;
    } catch {
      body = null;
    }
  } catch (error) {
    // With autoRefresh, Zapier turns every 401 into a RefreshAuthError before the answer reaches this code. From the
    // token endpoint a 401 means the client id or secret was refused.
    if ((error as { name?: string }).name !== 'RefreshAuthError') throw error;
    status = 401;
    body = { error: 'invalid_client' };
  }
  if (status >= 200 && status < 300 && typeof body?.access_token === 'string' && body.access_token !== '') {
    const kept = typeof body.refresh_token === 'string' && body.refresh_token !== '' ? body.refresh_token : bundle.authData?.refresh_token;
    return { access_token: body.access_token, refresh_token: String(kept ?? '') };
  }
  if (status === 400 || status === 401) {
    const code = oauthError(body);
    if (refreshing && code === 'invalid_grant') {
      throw new z.errors.ExpiredAuthError(`TaskToHuman ended this connection (${code}). Reconnect it by signing in again.`);
    }
    throw new z.errors.Error(`TaskToHuman refused the sign-in (${code}).`, code, status);
  }
  throw new z.errors.Error(`TaskToHuman could not complete the sign-in right now (HTTP ${status}). Try again.`, 'token_failed', status);
}

export async function getAccessToken(z: ZObject, bundle: Bundle) {
  const input = bundle.inputData as Record<string, string | undefined>;
  return tokenRequest(z, bundle, {
    grant_type: 'authorization_code',
    code: input.code ?? '',
    code_verifier: input.code_verifier ?? '',
    redirect_uri: input.redirect_uri ?? '',
    resource: `${baseUrl()}/v1`,
  }, false);
}

export async function refreshAccessToken(z: ZObject, bundle: Bundle) {
  return tokenRequest(z, bundle, {
    grant_type: 'refresh_token',
    refresh_token: String(bundle.authData?.refresh_token ?? ''),
  }, true);
}

export const authentication = {
  type: 'oauth2' as const,
  oauth2Config: {
    authorizeUrl: {
      url: `${appUrl()}/oauth/authorize`,
      params: {
        client_id: '{{process.env.CLIENT_ID}}',
        state: '{{bundle.inputData.state}}',
        redirect_uri: '{{bundle.inputData.redirect_uri}}',
        response_type: 'code',
        scope: SCOPE,
        resource: `${baseUrl()}/v1`,
      },
    },
    getAccessToken,
    refreshAccessToken,
    autoRefresh: true,
    enablePkce: true,
    scope: SCOPE,
  },
  fields: [],
  test: testAuth,
  connectionLabel,
};
