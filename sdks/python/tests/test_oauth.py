"""The OAuth sign-in, the sessions that renew their tokens and the clients' token credentials, against a local server."""

from __future__ import annotations

import asyncio
import base64
import hashlib
import json
import threading
import time
import unittest
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from email.message import Message
from typing import Any, Callable, Union

from _support import API_KEY, FakeAPI, Recorded, Reply, fixture

from tasktohuman import (
    APIConnectionError,
    AsyncOAuthClient,
    AsyncOAuthSession,
    AsyncTaskToHuman,
    AuthenticationError,
    ConflictError,
    OAuthClient,
    OAuthError,
    OAuthSession,
    SignInRequiredError,
    TaskToHuman,
    TaskToHumanError,
    TokenSet,
)

CODE = "CODESECRET-0123456789"
VERIFIER = "VERIFIERSECRET" + "x" * 40
CLIENT_ID = "tth_oac_client"
REDIRECT = "https://app.example.com/tasktohuman/callback"
FORM = "application/x-www-form-urlencoded"
METADATA = "/.well-known/oauth-authorization-server"
TOKEN = "/api/auth/oauth/token"
REGISTER = "/api/auth/oauth/register"
REVOKE = "/api/auth/oauth/revoke"
TASK_ID = "01a1e3a7-6489-7106-aa3a-c976287f9999"


# Built from parts, so the repository's secret scan does not take them for real tokens.
def access(n: int) -> str:
    return "_".join(("tth", "oat", f"ACCESSSECRET{n}"))


def refresh(n: int) -> str:
    return "_".join(("tth", "ort", f"REFRESHSECRET{n}"))


def answer(n: int) -> Reply:
    body = {"access_token": access(n), "token_type": "Bearer", "expires_in": 900, "refresh_token": refresh(n), "scope": "tasks"}
    return Reply(200, body)


def tokens(seconds_left: float = 900) -> TokenSet:
    return TokenSet(access(1), refresh(1), datetime.now(timezone.utc) + timedelta(seconds=seconds_left))


INVALID_GRANT = Reply(400, {"error": "invalid_grant"})
SLOW = Reply(429, {"error": "temporarily_unavailable"}, headers={"Retry-After": "7"})
LOST = Reply(drop=True)
ME = Reply(200, fixture("me")["response"]["body"])
INVALID_TOKEN = Reply(
    401,
    {"title": "Sign in.", "status": 401, "code": "unauthorized"},
    headers={"WWW-Authenticate": 'Bearer error="invalid_token", resource_metadata="https://api.example.com/x"'},
)

Route = Union[Reply, Callable[[Recorded], Reply]]


class FakeServer(FakeAPI):
    """An API and authorization server: ``routes`` answers by path, in order, the last entry from then on."""

    def __init__(self) -> None:
        super().__init__()
        self.routes: dict[str, list[Route]] = {}
        self._route_lock = threading.Lock()

    def metadata(self, **changes: Any) -> dict[str, Any]:
        return {
            "issuer": self.base_url,
            "authorization_endpoint": "https://app.example.com/oauth/authorize",
            "token_endpoint": self.base_url + TOKEN,
            "registration_endpoint": self.base_url + REGISTER,
            "revocation_endpoint": self.base_url + REVOKE,
            **changes,
        }

    def answer(self, request: Recorded) -> Reply:
        path = request.path.partition("?")[0]
        with self._route_lock:
            routes = self.routes.get(path)
            if routes is None:
                return Reply(200, self.metadata()) if path == METADATA else Reply(404, {})
            route = routes.pop(0) if len(routes) > 1 else routes[0]
        return route(request) if callable(route) else route

    def to(self, path: str) -> list[Recorded]:
        return [r for r in self.requests if r.path.partition("?")[0] == path]

    def forms(self, path: str = TOKEN) -> list[dict[str, str]]:
        return [dict(urllib.parse.parse_qsl(r.body.decode(), strict_parsing=True)) for r in self.to(path)]

    def bearers(self, path: str = "/v1/me") -> list[str]:
        return [r.headers.get("authorization", "").removeprefix("Bearer ") for r in self.to(path)]


class OAuthTestCase(unittest.TestCase):
    def setUp(self) -> None:
        self.server = FakeServer()
        self.server.start()
        self.addCleanup(self.server.stop)
        self.sleeps: list[float] = []

    def oauth(self, **options: Any) -> OAuthClient:
        client = OAuthClient(CLIENT_ID, REDIRECT, issuer=self.server.base_url, timeout=5, **options)
        client._http._sleep = self.sleeps.append
        return client

    def client(self, source: Any, **options: Any) -> TaskToHuman:
        client = TaskToHuman(token_source=source, base_url=self.server.base_url, timeout=5, **options)
        client._transport._sleep = self.sleeps.append
        return client

    def assert_no_secrets(self, *values: object) -> None:
        for value in values:
            texts = [str(value), repr(value)]
            if isinstance(value, BaseException):
                texts += [repr(value.args), json.dumps(vars(value), default=repr), repr(value.__cause__), repr(value.__context__)]
            for text in texts:
                self.assertNotIn("SECRET", text)


class AuthorizationTests(OAuthTestCase):
    def test_url_and_pkce(self) -> None:
        request = self.oauth().create_authorization()
        parts = urllib.parse.urlsplit(request.url)
        self.assertEqual(f"{parts.scheme}://{parts.netloc}{parts.path}", "https://app.example.com/oauth/authorize")
        digest = hashlib.sha256(request.code_verifier.encode()).digest()
        self.assertEqual(
            dict(urllib.parse.parse_qsl(parts.query)),
            {
                "response_type": "code",
                "client_id": CLIENT_ID,
                "redirect_uri": REDIRECT,
                "state": request.state,
                "scope": "tasks",
                "resource": self.server.base_url + "/v1",
                "code_challenge": base64.urlsafe_b64encode(digest).decode().rstrip("="),
                "code_challenge_method": "S256",
            },
        )
        self.assertRegex(request.code_verifier, r"\A[A-Za-z0-9_-]{43,128}\Z")
        self.assertRegex(request.state, r"\A[A-Za-z0-9_-]{43}\Z")
        self.assertNotIn(request.code_verifier, request.url)
        self.assertNotIn(request.code_verifier, repr(request))

    def test_each_sign_in_is_its_own_and_the_metadata_is_read_once(self) -> None:
        oauth = self.oauth()
        with ThreadPoolExecutor(4) as pool:
            made = list(pool.map(lambda _: oauth.create_authorization(), range(4)))
        self.assertEqual(len({m.state for m in made} | {m.code_verifier for m in made}), 8)
        given = oauth.create_authorization("my state&1")
        self.assertEqual(urllib.parse.parse_qs(urllib.parse.urlsplit(given.url).query)["state"], ["my state&1"])
        self.assertEqual(len(self.server.requests), 1)
        self.assertNotIn("authorization", self.server.requests[0].headers)

    def test_bad_state_is_refused_before_sending(self) -> None:
        for state in ("", "\u00e9", "a\nb", "x" * 1025):
            with self.subTest(state[:5]), self.assertRaises(ValueError):
                self.oauth().create_authorization(state)
        self.assertEqual(self.server.requests, [])

    def test_metadata_of_another_issuer_is_refused_and_read_again(self) -> None:
        good = Reply(200, self.server.metadata())
        self.server.routes[METADATA] = [Reply(200, self.server.metadata(issuer="https://evil.example")), good]
        oauth = self.oauth()
        with self.assertRaises(OAuthError) as ctx:
            oauth.create_authorization()
        self.assertEqual(ctx.exception.code, "issuer_mismatch")
        oauth.create_authorization()

    def test_metadata_endpoints_must_be_on_the_issuers_origin(self) -> None:
        def attempt(issuer: str, **changes: Any) -> None:
            document = {
                "issuer": issuer,
                "authorization_endpoint": "https://app.example.com/authorize",
                "token_endpoint": f"{issuer}/token",
                "registration_endpoint": f"{issuer}/register",
                "revocation_endpoint": f"{issuer}/revoke",
                **changes,
            }
            oauth = OAuthClient(CLIENT_ID, REDIRECT, issuer=issuer)
            oauth._http._send = lambda *args: (200, json.dumps(document).encode(), Message())  # type: ignore[method-assign]
            oauth.create_authorization()

        https = "https://api.example.com"
        attempt(https, token_endpoint=f"{https}:443/token")
        attempt("http://localhost:8080", authorization_endpoint="http://localhost:3000/authorize")
        refused: list[tuple[str, dict[str, Any]]] = [
            (https, {"authorization_endpoint": None}),
            (https, {"authorization_endpoint": "http://app.example.com/authorize"}),
            (https, {"authorization_endpoint": "http://localhost/authorize"}),
            ("http://localhost:8080", {"token_endpoint": "http://localhost:9090/token"}),
        ]
        for name in ("token_endpoint", "registration_endpoint", "revocation_endpoint"):
            for bad in (
                None,
                "nonsense",
                "https://[bad/x",
                "https://api.example.com:port/x",
                "http://api.example.com/x",
                "https://api.example.com:8443/x",
                "https://app.example.com/x",
                "https://api.example.com.evil.example/x",
                "https://api.example.com@evil.example/x",
            ):
                refused.append((https, {name: bad}))
        for issuer, changes in refused:
            with self.subTest(issuer=issuer, **changes), self.assertRaises(OAuthError) as ctx:
                attempt(issuer, **changes)
            self.assertEqual(ctx.exception.code, "invalid_response")

    def test_options(self) -> None:
        oauth = OAuthClient(CLIENT_ID, REDIRECT)
        self.assertEqual((oauth.issuer, oauth.resource), ("https://api.tasktohuman.com", "https://api.tasktohuman.com/v1"))
        with self.assertRaises(ValueError):
            OAuthClient("", REDIRECT)
        with self.assertRaises(ValueError):
            OAuthClient(CLIENT_ID, "/callback")
        with self.assertRaisesRegex(ValueError, "issuer must use https"):
            OAuthClient(CLIENT_ID, REDIRECT, issuer="http://api.example.com")


class CallbackTests(OAuthTestCase):
    ISS = "https://api.tasktohuman.com"

    def query(self, **values: str) -> str:
        return urllib.parse.urlencode({"iss": self.ISS, "state": "s-1", **values})

    def test_the_code_comes_from_a_url_a_path_or_a_query(self) -> None:
        oauth = OAuthClient(CLIENT_ID, REDIRECT)
        good = self.query(code=CODE)
        raw = f"code={CODE}&state=s-1&iss={self.ISS}"  # the iss not percent-encoded
        for callback in (f"{REDIRECT}?{good}", f"{REDIRECT}?{good}#_", f"/tasktohuman/callback?{good}", f"?{good}", good, raw):
            with self.subTest(callback):
                self.assertEqual(oauth.parse_callback(callback, "s-1"), CODE)
                self.assertEqual(AsyncOAuthClient(CLIENT_ID, REDIRECT).parse_callback(callback, "s-1"), CODE)

    def test_refusals(self) -> None:
        oauth = OAuthClient(CLIENT_ID, REDIRECT)
        good = self.query(code=CODE)
        for callback, code in (
            (self.query(error="access_denied"), "access_denied"),
            (self.query(error="SECRET text"), "invalid_callback"),
            (self.query(code=CODE, state="s-2-SECRET"), "state_mismatch"),
            (self.query(error="access_denied", state="s-2"), "state_mismatch"),
            (urllib.parse.urlencode({"code": CODE, "iss": self.ISS}), "state_mismatch"),
            (self.query(code=CODE, iss="https://evil.example"), "issuer_mismatch"),
            (f"code={CODE}&state=s-1", "issuer_mismatch"),
            (self.query(), "invalid_callback"),
            (f"{good}&code={CODE}", "invalid_callback"),
            (f"{good}&state=s-1", "state_mismatch"),
            (REDIRECT, "state_mismatch"),
        ):
            with self.subTest(callback), self.assertRaises(OAuthError) as ctx:
                oauth.parse_callback(callback, "s-1")
            self.assertEqual((ctx.exception.code, ctx.exception.status), (code, None))
            self.assertIsInstance(ctx.exception, TaskToHumanError)
            self.assert_no_secrets(ctx.exception)

    def test_a_missing_expected_state_never_passes(self) -> None:
        no_state = urllib.parse.urlencode({"code": CODE, "iss": self.ISS})
        for expected in ("", None):
            with self.subTest(expected), self.assertRaises(ValueError):
                OAuthClient(CLIENT_ID, REDIRECT).parse_callback(no_state, expected)  # type: ignore[arg-type]


class TokenTests(OAuthTestCase):
    def test_exchange_code(self) -> None:
        self.server.routes[TOKEN] = [answer(1)]
        oauth = self.oauth()
        oauth._now = lambda: 1_800_000_000.0
        got = oauth.exchange_code(CODE, VERIFIER)
        expires = datetime.fromtimestamp(1_800_000_900, timezone.utc)
        self.assertEqual(got, TokenSet(access(1), refresh(1), expires, "tasks"))
        (sent,) = self.server.to(TOKEN)
        self.assertEqual((sent.method, sent.headers["content-type"]), ("POST", FORM))
        self.assertNotIn("authorization", sent.headers)
        self.assertEqual(
            self.server.forms(),
            [
                {
                    "grant_type": "authorization_code",
                    "code": CODE,
                    "code_verifier": VERIFIER,
                    "client_id": CLIENT_ID,
                    "redirect_uri": REDIRECT,
                    "resource": self.server.base_url + "/v1",
                }
            ],
        )

    def test_exchange_is_retried_only_after_a_429(self) -> None:
        self.server.routes[TOKEN] = [SLOW, answer(1)]
        self.assertEqual(self.oauth().exchange_code(CODE, VERIFIER).access_token, access(1))
        self.assertEqual(self.sleeps, [7.0])
        for failure, error in ((Reply(503, raw=b"down"), OAuthError), (LOST, APIConnectionError)):
            self.server.requests.clear()
            self.server.routes[TOKEN] = [failure, answer(1)]
            with self.assertRaises(error):
                self.oauth().exchange_code(CODE, VERIFIER)
            self.assertEqual(len(self.server.to(TOKEN)), 1)

    def test_a_refused_code_is_a_plain_oauth_error(self) -> None:
        self.server.routes[TOKEN] = [INVALID_GRANT]
        with self.assertRaises(OAuthError) as ctx:
            self.oauth().exchange_code(CODE, VERIFIER)
        self.assertIs(type(ctx.exception), OAuthError)
        self.assertEqual((ctx.exception.code, ctx.exception.status), ("invalid_grant", 400))
        self.assert_no_secrets(ctx.exception)

    def test_an_answer_without_tokens(self) -> None:
        for body in ({}, ["SECRET"], {"access_token": access(1)}, {"access_token": access(1), "refresh_token": refresh(1), "expires_in": "900"}):
            self.server.routes[TOKEN] = [Reply(200, body)]
            with self.subTest(body), self.assertRaises(OAuthError) as ctx:
                self.oauth().exchange_code(CODE, VERIFIER)
            self.assertEqual(ctx.exception.code, "invalid_response")
            self.assert_no_secrets(ctx.exception)

    def test_refresh_sends_exactly_the_fields_and_is_retried(self) -> None:
        self.server.routes[TOKEN] = [LOST, answer(2)]
        got = self.oauth().refresh(refresh(1))
        self.assertEqual((got.access_token, got.refresh_token), (access(2), refresh(2)))
        form = {"grant_type": "refresh_token", "refresh_token": refresh(1), "client_id": CLIENT_ID}
        self.assertEqual(self.server.forms(), [form, form])

    def test_revoke(self) -> None:
        self.server.routes[REVOKE] = [Reply(200, raw=b"")]
        self.oauth().revoke(refresh(1))
        self.assertEqual(self.server.forms(REVOKE), [{"token": refresh(1), "client_id": CLIENT_ID}])

    def test_register_client(self) -> None:
        body = {"client_id": CLIENT_ID, "client_id_issued_at": 1_790_000_000, "client_name": "Acme", "redirect_uris": [REDIRECT]}
        self.server.routes[REGISTER] = [Reply(201, body)]
        client = OAuthClient.register_client("Acme", [REDIRECT], issuer=self.server.base_url)
        self.assertEqual(
            (client.client_id, client.client_name, client.redirect_uris, client.client_id_issued_at),
            (CLIENT_ID, "Acme", [REDIRECT], 1_790_000_000),
        )
        self.assertEqual(self.server.to(REGISTER)[0].json(), {"client_name": "Acme", "redirect_uris": [REDIRECT]})
        for status, refusal, code in (
            (400, {"error": "invalid_redirect_uri"}, "invalid_redirect_uri"),
            (404, {"title": "Off.", "status": 404, "code": "oauth_disabled"}, "oauth_disabled"),
        ):
            self.server.routes[REGISTER] = [Reply(status, refusal)]
            with self.assertRaises(OAuthError) as ctx:
                OAuthClient.register_client("Acme", ["http://example.com"], issuer=self.server.base_url)
            self.assertEqual((ctx.exception.status, ctx.exception.code), (status, code))
        with self.assertRaises(TypeError):
            OAuthClient.register_client("Acme", REDIRECT, issuer=self.server.base_url)

    def test_token_set_is_plain_json_and_hides_its_secrets(self) -> None:
        original = tokens()
        text = json.dumps(original.to_dict())
        self.assertEqual(TokenSet.from_dict(json.loads(text)), original)
        self.assert_no_secrets(original)
        from_typescript = {**original.to_dict(), "expires_at": "2026-12-22T10:15:00.123Z"}
        self.assertEqual(TokenSet.from_dict(from_typescript).expires_at.minute, 15)
        for bad in ({}, {**original.to_dict(), "expires_at": "soon"}, {**original.to_dict(), "expires_at": "2026-12-22T10:15:00"}, {**original.to_dict(), "refresh_token": None}):
            with self.assertRaises(ValueError) as ctx:
                TokenSet.from_dict(bad)
            self.assertNotIn("SECRET", str(ctx.exception))


class SessionTests(OAuthTestCase):
    def test_early_refresh(self) -> None:
        self.server.routes[TOKEN] = [answer(2), answer(3)]
        now = [1_800_000_000.0]
        oauth = self.oauth()
        expires = datetime.fromtimestamp(now[0] + 900, timezone.utc)
        session = OAuthSession(oauth, TokenSet(access(1), refresh(1), expires))
        oauth._now = session._now = lambda: now[0]
        now[0] += 839  # 61 s left
        self.assertEqual(session.access_token(), access(1))
        self.assertEqual(self.server.requests, [])
        now[0] += 1  # 60 s left
        self.assertEqual([session.access_token(), session.access_token()], [access(2), access(2)])
        now[0] += 840  # 60 s left of the second one
        self.assertEqual(session.access_token(), access(3))
        self.assertEqual([f["refresh_token"] for f in self.server.forms()], [refresh(1), refresh(2)])

    def test_tokens_are_stored_before_they_are_used(self) -> None:
        self.server.routes[TOKEN] = [answer(2)]
        self.server.routes["/v1/me"] = [ME]
        requests_when_stored: list[int] = []
        stored: list[TokenSet] = []

        def store(new: TokenSet) -> None:
            time.sleep(0.05)
            stored.append(new)
            requests_when_stored.append(len(self.server.to("/v1/me")))

        client = self.client(OAuthSession(self.oauth(), tokens(0), store))
        with ThreadPoolExecutor(3) as pool:
            list(pool.map(lambda _: client.get_me(), range(3)))
        self.assertEqual([(t.access_token, t.refresh_token) for t in stored], [(access(2), refresh(2))])
        self.assertEqual(requests_when_stored, [0])
        self.assertEqual(self.server.bearers(), [access(2)] * 3)

    def test_when_storing_fails_the_tokens_are_offered_again(self) -> None:
        self.server.routes[TOKEN] = [answer(2)]
        seen: list[str] = []

        def store(new: TokenSet) -> None:
            seen.append(new.refresh_token)
            if len(seen) == 1:
                raise RuntimeError("the database is down")

        session = OAuthSession(self.oauth(), tokens(0), store)
        with self.assertRaisesRegex(RuntimeError, "the database is down"):
            session.access_token()
        self.assertEqual(session.access_token(), access(2))
        self.assertEqual(seen, [refresh(2), refresh(2)])
        self.assertEqual(len(self.server.to(TOKEN)), 1)

    def test_threads_share_one_refresh(self) -> None:
        def slow(_: Recorded) -> Reply:
            time.sleep(0.2)
            return answer(2)

        self.server.routes[TOKEN] = [slow]
        session = OAuthSession(self.oauth(), tokens(30))
        with ThreadPoolExecutor(10) as pool:
            got = list(pool.map(lambda _: session.access_token(), range(10)))
        self.assertEqual(got, [access(2)] * 10)
        self.assertEqual(len(self.server.to(TOKEN)), 1)

    def test_invalid_grant_ends_the_session(self) -> None:
        self.server.routes[TOKEN] = [INVALID_GRANT, answer(2)]
        session = OAuthSession(self.oauth(), tokens(0))
        for refused in (None, None, access(1)):
            with self.assertRaises(SignInRequiredError) as ctx:
                session.access_token(refused_token=refused)
            self.assertIsInstance(ctx.exception, OAuthError)
            self.assertEqual((ctx.exception.code, ctx.exception.status), ("invalid_grant", 400))
            self.assert_no_secrets(ctx.exception)
        self.assertEqual(len(self.server.to(TOKEN)), 1)

    def test_other_failures_keep_the_tokens(self) -> None:
        off = Reply(400, {"error": "invalid_target"})
        self.server.routes[TOKEN] = [SLOW, LOST, off, answer(2)]
        session = OAuthSession(self.oauth(max_retries=0), tokens(0))
        with self.assertRaises(OAuthError) as ctx:
            session.access_token()
        self.assertEqual((ctx.exception.code, ctx.exception.retry_after), ("temporarily_unavailable", 7))
        with self.assertRaises(APIConnectionError) as lost:
            session.access_token()
        self.assert_no_secrets(ctx.exception, lost.exception)
        with self.assertRaises(OAuthError) as target:
            session.access_token()
        self.assertNotIsInstance(target.exception, SignInRequiredError)
        self.assertEqual(session.access_token(), access(2))
        self.assertEqual({f["refresh_token"] for f in self.server.forms()}, {refresh(1)})

    def test_a_refused_token_is_renewed_only_while_it_is_the_current_one(self) -> None:
        self.server.routes[TOKEN] = [answer(2), answer(3)]
        session = OAuthSession(self.oauth(), tokens())
        self.assertEqual(session.access_token(refused_token="another"), access(1))
        self.assertEqual(self.server.requests, [])
        self.assertEqual(session.access_token(refused_token=access(1)), access(2))
        self.assertEqual(session.access_token(refused_token=access(1)), access(2))
        self.assertEqual(len(self.server.to(TOKEN)), 1)

    def on_fake_clock(
        self, replies: list[tuple[int, dict[str, Any], int | None]], takes: float, *, timeout: float = 30, oversleep: float = 0
    ) -> tuple[OAuthSession, list[tuple[float, float, str]]]:
        """A session on a fake clock and its refresh attempts: start, timeout, refresh token.

        Every attempt takes ``takes`` seconds and gets the next reply (status, body, Retry-After), or none: a lost answer.
        """
        now = [0.0]
        attempts: list[tuple[float, float, str]] = []
        oauth = OAuthClient(CLIENT_ID, REDIRECT, issuer="https://api.example.com", max_retries=9, timeout=timeout)
        endpoints = {f"{n}_endpoint": f"https://api.example.com/{n}" for n in ("authorization", "token", "registration", "revocation")}

        def send(method: str, url: str, data: bytes | None, headers: dict[str, str], limit: float | None = None) -> Any:
            if method == "GET":
                return 200, json.dumps({"issuer": oauth.issuer, **endpoints}).encode(), Message()
            form = dict(urllib.parse.parse_qsl((data or b"").decode()))
            attempts.append((now[0], limit or 0, form["refresh_token"]))
            now[0] += takes
            if not replies:
                raise APIConnectionError("the answer was lost")
            status, body, retry_after = replies.pop(0)
            answered = Message()
            if retry_after is not None:
                answered["Retry-After"] = str(retry_after)
            return status, json.dumps(body).encode(), answered

        def sleep(seconds: float) -> None:
            now[0] += seconds + oversleep

        oauth._http._send, oauth._http._sleep = send, sleep  # type: ignore[method-assign]
        session = OAuthSession(oauth, TokenSet(access(1), refresh(1), datetime.fromtimestamp(0, timezone.utc)))
        oauth._now = oauth._http._now = session._now = lambda: now[0]
        return session, attempts

    def test_no_attempt_comes_too_late_for_a_replaced_refresh_token(self) -> None:
        session, attempts = self.on_fake_clock([], 15)
        with self.assertRaises(APIConnectionError):
            session.access_token()
        self.assertEqual(attempts, [(0, 15, refresh(1)), (15.5, 15, refresh(1)), (31.5, 15, refresh(1))])
        session, attempts = self.on_fake_clock([], 5, timeout=5)
        with self.assertRaises(APIConnectionError):
            session.access_token()
        self.assertEqual([a[:2] for a in attempts], [(0, 5), (5.5, 5), (11.5, 5), (18.5, 5), (27.5, 5), (40.5, 5)])

    def test_a_retry_after_past_the_limit_is_not_waited_for(self) -> None:
        slow = {"error": "temporarily_unavailable"}
        session, attempts = self.on_fake_clock([(429, slow, 46), (429, slow, 45), (200, answer(2).body, None)], 0)
        with self.assertRaises(OAuthError) as ctx:
            session.access_token()
        self.assertNotIsInstance(ctx.exception, SignInRequiredError)
        self.assertEqual((ctx.exception.code, ctx.exception.retry_after), ("temporarily_unavailable", 46))
        self.assertEqual(session.access_token(), access(2))
        self.assertEqual([(start, token) for start, _, token in attempts], [(0, refresh(1)), (0, refresh(1)), (45, refresh(1))])

    def test_a_wait_that_took_much_longer_ends_the_retries(self) -> None:
        session, attempts = self.on_fake_clock([], 0, oversleep=60)
        with self.assertRaises(APIConnectionError):
            session.access_token()
        self.assertEqual(len(attempts), 1)

    def test_a_429_is_retried_like_any_request(self) -> None:
        self.server.routes[TOKEN] = [SLOW, answer(2)]
        self.assertEqual(OAuthSession(self.oauth(), tokens(0)).access_token(), access(2))
        self.assertEqual(self.sleeps, [7.0])

    def test_callers_sharing_a_failed_refresh_keep_their_own_idempotency_key(self) -> None:
        def slow(_: Recorded) -> Reply:
            time.sleep(0.2)
            return INVALID_GRANT

        self.server.routes[TOKEN] = [slow]
        client = self.client(OAuthSession(self.oauth(), tokens(0)))
        keys = [f"refund-{i}" for i in range(4)]
        errors: dict[str, TaskToHumanError] = {}

        def create(key: str) -> None:
            try:
                client.create_task("approve_refund", idempotency_key=key)
            except SignInRequiredError as err:
                errors[key] = err

        with ThreadPoolExecutor(4) as pool:
            list(pool.map(create, keys))
        self.assertEqual({key: err.idempotency_key for key, err in errors.items()}, {key: key for key in keys})
        self.assertEqual(len(self.server.to(TOKEN)), 1)

    def test_reprs_and_misuse(self) -> None:
        oauth = self.oauth()
        session = OAuthSession(oauth, tokens())
        self.assert_no_secrets(session, oauth, self.client(session), self.client(session)._transport)
        asynchronous = AsyncOAuthClient(CLIENT_ID, REDIRECT)
        self.assert_no_secrets(asynchronous, AsyncOAuthSession(asynchronous, tokens()))
        with self.assertRaises(TypeError):
            OAuthSession(oauth, tokens().to_dict())  # type: ignore[arg-type]
        with self.assertRaises(TypeError):
            OAuthSession(asynchronous, tokens())  # type: ignore[arg-type]
        with self.assertRaises(TypeError):
            AsyncOAuthSession(oauth, tokens())  # type: ignore[arg-type]


class Counting:
    """A token source that gives a new token at every call."""

    def __init__(self) -> None:
        self.calls: list[str | None] = []

    def access_token(self, *, refused_token: str | None = None) -> str:
        self.calls.append(refused_token)
        return access(len(self.calls))


class CredentialTests(OAuthTestCase):
    def test_exactly_one_credential(self) -> None:
        for cls in (TaskToHuman, AsyncTaskToHuman):
            for options in (
                {},
                {"api_key": API_KEY, "access_token": access(1)},
                {"api_key": API_KEY, "token_source": Counting()},
                {"access_token": access(1), "token_source": Counting()},
            ):
                with self.subTest(cls.__name__, options=list(options)), self.assertRaisesRegex(ValueError, "exactly one of"):
                    cls(**options)  # type: ignore[arg-type]
        with self.assertRaisesRegex(ValueError, "access_token\\(\\) method"):
            TaskToHuman(token_source=object())  # type: ignore[arg-type]
        with self.assertRaises(ValueError) as ctx:
            TaskToHuman(access_token=access(1) + "\nx")
        self.assert_no_secrets(ctx.exception)

    def test_a_fixed_credential_is_sent_once(self) -> None:
        self.server.routes["/v1/me"] = [INVALID_TOKEN]
        for options in ({"access_token": access(1)}, {"api_key": API_KEY}):
            with self.assertRaises(AuthenticationError) as ctx:
                TaskToHuman(base_url=self.server.base_url, **options).get_me()  # type: ignore[arg-type]
            self.assert_no_secrets(ctx.exception)
        self.assertEqual(self.server.bearers(), [access(1), API_KEY])

    def test_the_source_is_asked_before_every_request(self) -> None:
        self.server.routes["/v1/me"] = [Reply(503, {}), ME]
        source = Counting()
        client = self.client(source)
        client.get_me()
        client.get_me()
        self.assertEqual(self.server.bearers(), [access(1), access(2), access(3)])
        self.assertEqual(source.calls, [None] * 3)

    def test_after_a_401_the_source_is_asked_once_with_the_refused_token(self) -> None:
        self.server.routes["/v1/me"] = [INVALID_TOKEN, Reply(503, {}), ME]
        source = Counting()
        self.client(source).get_me()
        self.assertEqual(source.calls, [None, access(1), None])
        self.assertEqual(self.server.bearers(), [access(1), access(2), access(3)])

    def test_another_callers_refresh_that_just_finished_is_not_repeated(self) -> None:
        self.server.routes[TOKEN] = [answer(2), answer(3)]
        self.server.routes["/v1/me"] = [
            lambda request: ME if request.headers["authorization"] == f"Bearer {access(2)}" else INVALID_TOKEN
        ]
        session = OAuthSession(self.oauth(), tokens())

        class Interleaved:
            def access_token(self, *, refused_token: str | None = None) -> str:
                if refused_token:
                    session.access_token(refused_token=access(1))  # the other caller
                return session.access_token(refused_token=refused_token)

        self.client(Interleaved()).get_me()
        self.assertEqual(len(self.server.to(TOKEN)), 1)

    def test_one_renewal_then_one_retry(self) -> None:
        self.server.routes[TOKEN] = [answer(2)]
        self.server.routes["/v1/me"] = [INVALID_TOKEN, ME]
        stored: list[TokenSet] = []
        client = self.client(OAuthSession(self.oauth(), tokens(), stored.append), max_retries=0)
        self.assertEqual(client.get_me(), ME.body)
        self.assertEqual(self.server.bearers(), [access(1), access(2)])
        self.assertEqual([t.refresh_token for t in stored], [refresh(2)])

    def test_the_request_sent_again_is_the_same_and_a_cancel_too(self) -> None:
        self.server.routes[TOKEN] = [answer(2), answer(3)]
        self.server.routes["/v1/tasks"] = [INVALID_TOKEN, Reply(201, fixture("create")["response"]["body"])]
        cancel = f"/v1/tasks/{TASK_ID}/cancel"
        self.server.routes[cancel] = [INVALID_TOKEN, Reply(409, {"status": 409, "code": "task_already_finished"})]
        client = self.client(OAuthSession(self.oauth(), tokens()))
        client.create_task("approve_refund")
        first, second = self.server.to("/v1/tasks")
        self.assertEqual(first.body, second.body)
        self.assertEqual(first.headers["idempotency-key"], second.headers["idempotency-key"])
        with self.assertRaises(ConflictError):
            client.cancel_task(TASK_ID)
        self.assertEqual(len(self.server.to(cancel)), 2)

    def test_a_second_401_is_the_error(self) -> None:
        self.server.routes[TOKEN] = [answer(2), answer(3)]
        self.server.routes["/v1/me"] = [INVALID_TOKEN]
        with self.assertRaises(AuthenticationError) as ctx:
            self.client(OAuthSession(self.oauth(), tokens())).get_me()
        self.assert_no_secrets(ctx.exception)
        self.assertEqual((len(self.server.to("/v1/me")), len(self.server.to(TOKEN))), (2, 1))

    def test_a_401_without_invalid_token_does_not_renew(self) -> None:
        self.server.routes["/v1/me"] = [Reply(401, {}, headers={"WWW-Authenticate": "Bearer"})]
        with self.assertRaises(AuthenticationError):
            self.client(OAuthSession(self.oauth(), tokens())).get_me()
        self.assertEqual(len(self.server.requests), 1)

    def test_requests_refused_together_renew_once(self) -> None:
        together = threading.Barrier(20)

        def me(request: Recorded) -> Reply:
            if request.headers["authorization"] != f"Bearer {access(1)}":
                return ME
            if together.wait(5) == 0:
                time.sleep(0.2)  # this one's 401 comes after the others renewed
            return INVALID_TOKEN

        self.server.routes[TOKEN] = [answer(2), answer(3)]
        self.server.routes["/v1/me"] = [me]
        client = self.client(OAuthSession(self.oauth(), tokens()))
        with ThreadPoolExecutor(20) as pool:
            list(pool.map(lambda _: client.get_me(), range(20)))
        self.assertEqual(len(self.server.to(TOKEN)), 1)
        self.assertEqual(self.server.bearers().count(access(2)), 20)

    def test_a_bad_source(self) -> None:
        class Async:
            async def access_token(self, *, refused_token: str | None = None) -> str:
                return access(1)

        class Empty:
            def access_token(self, *, refused_token: str | None = None) -> None:
                return None

        with self.assertRaisesRegex(TypeError, "use AsyncTaskToHuman"):
            self.client(Async()).get_me()
        with self.assertRaises(TypeError):
            self.client(Empty()).get_me()
        self.assertEqual(self.server.requests, [])


class AsyncTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self) -> None:
        self.server = FakeServer()
        self.server.start()
        self.addCleanup(self.server.stop)

    def oauth(self, **options: Any) -> AsyncOAuthClient:
        return AsyncOAuthClient(CLIENT_ID, REDIRECT, issuer=self.server.base_url, timeout=5, **options)

    def client(self, source: Any) -> AsyncTaskToHuman:
        return AsyncTaskToHuman(token_source=source, base_url=self.server.base_url, timeout=5)

    async def test_the_whole_flow(self) -> None:
        self.server.routes[REGISTER] = [Reply(201, {"client_id": CLIENT_ID})]
        self.server.routes[TOKEN] = [answer(1), answer(2)]
        self.server.routes[REVOKE] = [Reply(200, raw=b"")]
        self.server.routes["/v1/me"] = [ME, INVALID_TOKEN, ME]
        registered = await AsyncOAuthClient.register_client("Acme", [REDIRECT], issuer=self.server.base_url)
        self.assertEqual((registered.client_id, registered.client_name), (CLIENT_ID, "Acme"))
        oauth = self.oauth()
        request = await oauth.create_authorization()
        query = urllib.parse.urlencode({"code": CODE, "state": request.state, "iss": self.server.base_url})
        got = await oauth.exchange_code(oauth.parse_callback(f"{REDIRECT}?{query}", request.state), request.code_verifier)
        stored: list[TokenSet] = []

        async def store(new: TokenSet) -> None:
            await asyncio.sleep(0.01)
            stored.append(new)

        client = self.client(AsyncOAuthSession(oauth, got, store))
        self.assertEqual([await client.get_me(), await client.get_me()], [ME.body, ME.body])
        self.assertEqual(self.server.bearers(), [access(1), access(1), access(2)])
        self.assertEqual([t.refresh_token for t in stored], [refresh(2)])
        await oauth.revoke(stored[-1].refresh_token)
        self.assertEqual(self.server.forms(REVOKE)[0]["token"], refresh(2))

    async def test_many_calls_share_one_refresh_and_never_block_each_other(self) -> None:
        # More calls than asyncio.to_thread has threads: all wait for a refresh that needs one of those threads.
        self.server.routes[TOKEN] = [answer(2)]
        self.server.routes["/v1/me"] = [ME]
        loop = asyncio.get_running_loop()
        loop.set_default_executor(ThreadPoolExecutor(2))
        client = self.client(AsyncOAuthSession(self.oauth(), tokens(0), lambda new: None))
        await asyncio.wait_for(asyncio.gather(*(client.get_me() for _ in range(60))), 20)
        self.assertEqual(len(self.server.to(TOKEN)), 1)
        self.assertEqual(set(self.server.bearers()), {access(2)})

    async def test_a_sync_session_works_too(self) -> None:
        self.server.routes[TOKEN] = [answer(2)]
        self.server.routes["/v1/me"] = [ME]
        oauth = OAuthClient(CLIENT_ID, REDIRECT, issuer=self.server.base_url)
        client = self.client(OAuthSession(oauth, tokens(0)))
        await asyncio.gather(*(client.get_me() for _ in range(5)))
        self.assertEqual(len(self.server.to(TOKEN)), 1)

    async def test_failures(self) -> None:
        self.server.routes[TOKEN] = [LOST, INVALID_GRANT]
        session = AsyncOAuthSession(self.oauth(max_retries=0), tokens(0))
        with self.assertRaises(APIConnectionError):
            await session.access_token()
        client = self.client(session)
        keys = ["refund-1", "refund-2"]
        errors = await asyncio.gather(*(client.create_task("t", idempotency_key=k) for k in keys), return_exceptions=True)
        self.assertTrue(all(isinstance(e, SignInRequiredError) for e in errors), errors)
        self.assertEqual([getattr(e, "idempotency_key", None) for e in errors], keys)
        with self.assertRaises(SignInRequiredError):
            await session.access_token(refused_token=access(1))
        self.assertEqual(len(self.server.to(TOKEN)), 2)

    async def test_when_storing_fails_the_tokens_are_offered_again(self) -> None:
        self.server.routes[TOKEN] = [answer(2)]
        seen: list[str] = []

        async def store(new: TokenSet) -> None:
            seen.append(new.refresh_token)
            if len(seen) == 1:
                raise TimeoutError("the database is down")

        client = self.client(AsyncOAuthSession(self.oauth(), tokens(0), store))
        self.server.routes["/v1/me"] = [ME]
        with self.assertRaisesRegex(TimeoutError, "the database is down"):
            await client.get_me()
        await client.get_me()
        self.assertEqual(seen, [refresh(2), refresh(2)])

    async def test_a_cancelled_caller_does_not_stop_the_refresh(self) -> None:
        def slow(_: Recorded) -> Reply:
            time.sleep(0.2)
            return answer(2)

        self.server.routes[TOKEN] = [slow]
        stored: list[TokenSet] = []
        session = AsyncOAuthSession(self.oauth(), tokens(0), stored.append)
        first = asyncio.create_task(session.access_token())
        await asyncio.sleep(0.05)
        first.cancel()
        self.assertEqual(await session.access_token(), access(2))
        self.assertTrue(first.cancelled())
        self.assertEqual((len(stored), len(self.server.to(TOKEN))), (1, 1))


if __name__ == "__main__":
    unittest.main()
