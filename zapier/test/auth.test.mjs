import assert from 'node:assert/strict';
import { test } from 'node:test';

import { ACCESS_TOKEN, REFRESH_TOKEN, App, appTester, bundle, fixture, json, rejection, replay, withApi } from './helpers.mjs';
import { appUrl } from '../dist/api.js';

const TOKEN_PATH = '/api/auth/oauth/token';
const tokens = (extra = {}) => json(200, { access_token: 'test-new-access', token_type: 'Bearer', expires_in: 900, refresh_token: REFRESH_TOKEN, scope: 'tasks', ...extra });

test('OAuth 2 sign-in with PKCE and refresh after a 401; no input fields', () => {
  const { authentication } = App;
  assert.equal(authentication.type, 'oauth2');
  assert.deepEqual(authentication.fields, []);
  const config = authentication.oauth2Config;
  assert.equal(config.enablePkce, true);
  assert.equal(config.autoRefresh, true);
  assert.equal(config.scope, 'tasks');
  assert.equal(typeof config.getAccessToken, 'function');
  assert.equal(typeof config.refreshAccessToken, 'function');
});

test('authorize: the consent page of the web app with client id, state, redirect URI, code, scope and the API resource', () => {
  const { authorizeUrl } = App.authentication.oauth2Config;
  assert.equal(authorizeUrl.url, 'https://app.tasktohuman.com/oauth/authorize');
  assert.deepEqual(authorizeUrl.params, {
    client_id: '{{process.env.CLIENT_ID}}',
    state: '{{bundle.inputData.state}}',
    redirect_uri: '{{bundle.inputData.redirect_uri}}',
    response_type: 'code',
    scope: 'tasks',
    resource: 'https://api.tasktohuman.com/v1',
  });
});

test('app URL: api. becomes app., or TTH_APP_URL with the base URL rules', () => {
  const saved = { base: process.env.TTH_BASE_URL, app: process.env.TTH_APP_URL };
  try {
    delete process.env.TTH_BASE_URL;
    delete process.env.TTH_APP_URL;
    assert.equal(appUrl(), 'https://app.tasktohuman.com');
    process.env.TTH_BASE_URL = 'https://api.example.test';
    assert.equal(appUrl(), 'https://app.example.test');
    process.env.TTH_BASE_URL = 'http://127.0.0.1:5080';
    assert.equal(appUrl(), 'http://127.0.0.1:5080');
    process.env.TTH_APP_URL = 'http://localhost:5173/';
    assert.equal(appUrl(), 'http://localhost:5173');
    process.env.TTH_APP_URL = 'http://app.example.test';
    assert.throws(() => appUrl(), /TTH_APP_URL must start with https/);
    process.env.TTH_APP_URL = 'https://app.example.test/oauth';
    assert.throws(() => appUrl(), /plain address/);
  } finally {
    for (const [name, value] of [['TTH_BASE_URL', saved.base], ['TTH_APP_URL', saved.app]]) {
      if (value === undefined) delete process.env[name];
      else process.env[name] = value;
    }
  }
});

test('code exchange: form-encoded POST with code, verifier, redirect URI, resource and the client secret in the body', async () => {
  await withApi(() => tokens(), async (api) => {
    const input = { code: 'test-code', code_verifier: 'test-verifier', redirect_uri: 'https://zapier.example.test/return/', state: 's' };
    const result = await appTester(App.authentication.oauth2Config.getAccessToken, bundle({ authData: {}, inputData: input }));
    assert.deepEqual(result, { access_token: 'test-new-access', refresh_token: REFRESH_TOKEN });
    const [request] = api.requests;
    assert.equal(request.method, 'POST');
    assert.equal(request.path, TOKEN_PATH);
    assert.match(request.headers['content-type'], /^application\/x-www-form-urlencoded/);
    assert.equal(request.headers.authorization, undefined, 'no bearer on the token endpoint');
    assert.deepEqual(request.body, {
      grant_type: 'authorization_code',
      code: 'test-code',
      code_verifier: 'test-verifier',
      redirect_uri: 'https://zapier.example.test/return/',
      resource: `${process.env.TTH_BASE_URL}/v1`,
      client_id: 'zapier',
      client_secret: 'test-secret',
    });
    assert.deepEqual(request.query, {}, 'nothing in the query string');
  });
});

test('refresh: form-encoded POST with the refresh token and the client secret; keeps the refresh token when none comes back', async () => {
  await withApi(() => tokens({ refresh_token: undefined }), async (api) => {
    const result = await appTester(App.authentication.oauth2Config.refreshAccessToken, bundle());
    assert.deepEqual(result, { access_token: 'test-new-access', refresh_token: REFRESH_TOKEN });
    const [request] = api.requests;
    assert.equal(request.path, TOKEN_PATH);
    assert.match(request.headers['content-type'], /^application\/x-www-form-urlencoded/);
    assert.equal(request.headers.authorization, undefined);
    assert.deepEqual(request.body, { grant_type: 'refresh_token', refresh_token: REFRESH_TOKEN, client_id: 'zapier', client_secret: 'test-secret' });
  });
});

test('refused token requests name the OAuth error code only', async () => {
  const exchange = (reply) =>
    withApi(() => reply, () => rejection(appTester(App.authentication.oauth2Config.getAccessToken, bundle({ inputData: { code: 'c' } }))));
  const refresh = (reply) => withApi(() => reply, () => rejection(appTester(App.authentication.oauth2Config.refreshAccessToken, bundle())));

  const badCode = await exchange(json(400, { error: 'invalid_grant', error_description: 'The code was used: detail-not-shown' }));
  assert.equal(badCode.name, 'AppError');
  assert.match(badCode.message, /refused the sign-in \(invalid_grant\)/);
  assert.doesNotMatch(badCode.message, /detail-not-shown/);

  const badClient = await refresh(json(401, { error: 'invalid_client' }));
  assert.equal(badClient.name, 'AppError');
  assert.match(badClient.message, /\(invalid_client\)/);

  const ended = await refresh(json(400, { error: 'invalid_grant' }));
  assert.equal(ended.name, 'ExpiredAuthError');
  assert.match(ended.message, /Reconnect it by signing in again/);

  const odd = await refresh(json(400, { error: 'Not A Code <b>' }));
  assert.match(odd.message, /\(unknown_error\)/);

  const down = await refresh(json(503, '<html></html>'));
  assert.match(down.message, /HTTP 503/);

  for (const error of [badCode, badClient, ended, odd, down]) {
    assert.doesNotMatch(`${error.message} ${error.stack}`, /test-secret|test-refresh-token|test-access-token/);
  }
});

test('test calls GET /v1/me with the bearer access token and the fixed headers', async () => {
  await withApi(() => replay('me-test'), async (api) => {
    const me = await appTester(App.authentication.test, bundle());
    assert.deepEqual(me, fixture('me-test').response.body);
    const [request] = api.requests;
    assert.equal(request.method, 'GET');
    assert.equal(request.path, '/v1/me');
    assert.equal(request.headers.authorization, `Bearer ${ACCESS_TOKEN}`);
    assert.equal(request.headers.accept, 'application/json');
    assert.equal(request.headers['accept-language'], 'en');
    assert.match(request.headers['user-agent'], /^tasktohuman-zapier\/\d+\.\d+\.\d+$/);
  });
});

test('label: workspace name and Test or Live, never a token or the organization', async () => {
  const testLabel = await appTester(App.authentication.connectionLabel, bundle({ inputData: fixture('me-test').response.body }));
  assert.equal(testLabel, 'Shop · Test');
  const liveLabel = await appTester(App.authentication.connectionLabel, bundle({ inputData: fixture('me').response.body }));
  assert.equal(liveLabel, 'Shop · Live');
  // Zapier may hand the test's answer in flattened.
  const flat = await appTester(App.authentication.connectionLabel, bundle({ inputData: { workspace__name: 'Shop', key__mode: 'test' } }));
  assert.equal(flat, 'Shop · Test');
  for (const label of [testLabel, liveLabel]) {
    assert.doesNotMatch(label, /tth_|token|Lumen/);
  }
});

test('401 → RefreshAuthError (Zapier refreshes and retries), without a token', async () => {
  await withApi(() => replay('unauthorized'), async () => {
    const error = await rejection(appTester(App.authentication.test, bundle()));
    assert.equal(error.name, 'RefreshAuthError');
    assert.doesNotMatch(`${error.message} ${error.stack}`, /test-access-token|Bearer/);
  });
});
