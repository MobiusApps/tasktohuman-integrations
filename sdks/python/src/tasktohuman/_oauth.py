"""The OAuth sign-in: ``OAuthClient`` and ``OAuthSession``, with async variants."""

from __future__ import annotations

import asyncio
import base64
import concurrent.futures
import hashlib
import inspect
import json
import re
import secrets
import ssl
import threading
import time
import urllib.parse
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Any, Awaitable, Callable, Mapping, Protocol, Sequence

from ._errors import APIConnectionError, OAuthError, SignInRequiredError
from ._http import DEFAULT_BASE_URL, Http, RetryPolicy, _parse_json, is_secure, normalize_base_url

# The one scope there is: create and read tasks in the connected workspace.
_SCOPE = "tasks"
# An access token with this many seconds left, or fewer, is renewed before it is used.
_RENEW_BEFORE = 60
# A replaced refresh token works for 60 more seconds; sent later, it ends the connection. An attempt whose answer was
# lost may have replaced it, so every attempt of one refresh must reach the server well within that time.
_REFRESH_TIMEOUT = 15.0
_REFRESH_START_WITHIN = 45.0
# What the server accepts as state.
_STATE = re.compile(r"[\x20-\x7e]{1,1024}")
_ERROR_CODE = re.compile(r"[a-z_]{1,64}")


class TokenSource(Protocol):
    """Anything that gives the current access token: an ``OAuthSession``, or your own."""

    def access_token(self, *, refused_token: str | None = None) -> str:
        """The access token to send now; asked before every request.

        ``refused_token`` is set when the API just refused that token (401
        ``invalid_token``): return another one. If it is still the current one,
        renew it, whatever its age; if a request running at the same time
        already renewed it, return the current one.
        """
        ...


class AsyncTokenSource(Protocol):
    """A ``TokenSource`` whose method is a coroutine, for ``AsyncTaskToHuman``: an ``AsyncOAuthSession``, or your own."""

    def access_token(self, *, refused_token: str | None = None) -> Awaitable[str]: ...


@dataclass(frozen=True)
class TokenSet:
    """The tokens of one connection. A secret, like an API key: store it encrypted or in a secret store; never log it.

    ``json.dumps(tokens.to_dict())`` and ``TokenSet.from_dict(json.loads(text))``
    are all you need to store it. ``repr`` hides both tokens.
    """

    access_token: str = field(repr=False)
    """Sent on every request; lasts 15 minutes."""
    refresh_token: str = field(repr=False)
    """Gets the next tokens. It works once: every refresh gives a new one."""
    expires_at: datetime
    """When the access token expires (timezone-aware)."""
    scope: str = _SCOPE

    def __post_init__(self) -> None:
        _required(self.access_token, "access_token")
        _required(self.refresh_token, "refresh_token")
        if not isinstance(self.expires_at, datetime) or self.expires_at.tzinfo is None:
            raise ValueError("expires_at must be a timezone-aware datetime")

    def to_dict(self) -> dict[str, str]:
        """Plain JSON values, with both tokens in it: a secret."""
        return {
            "access_token": self.access_token,
            "refresh_token": self.refresh_token,
            "expires_at": self.expires_at.astimezone(timezone.utc).isoformat().replace("+00:00", "Z"),
            "scope": self.scope,
        }

    @classmethod
    def from_dict(cls, data: Mapping[str, Any]) -> TokenSet:
        """The tokens ``to_dict`` gave."""
        try:
            expires_at = datetime.fromisoformat(str(data.get("expires_at")).replace("Z", "+00:00"))
        except ValueError:
            raise ValueError("expires_at must be an ISO 8601 time") from None
        return cls(
            access_token=data.get("access_token", ""),
            refresh_token=data.get("refresh_token", ""),
            expires_at=expires_at,
            scope=data.get("scope", _SCOPE),
        )


@dataclass(frozen=True)
class AuthorizationRequest:
    """What a sign-in starts with: send the browser to ``url``, keep ``state`` and ``code_verifier`` for the callback."""

    url: str
    state: str
    code_verifier: str = field(repr=False)
    """A secret of this one sign-in: keep it on the server."""


@dataclass(frozen=True)
class RegisteredClient:
    """The registration's answer. Keep ``client_id``: register once, not at every sign-in. It is not a secret."""

    client_id: str
    client_name: str
    redirect_uris: list[str]
    client_id_issued_at: int | None = None
    """Unix seconds, or ``None`` when the server did not say."""


@dataclass(frozen=True)
class _Endpoints:
    authorization: str
    token: str
    registration: str
    revocation: str


class OAuthClient:
    """The OAuth sign-in of a public client (authorization code with PKCE, no client secret).

    ``client_id`` is from ``OAuthClient.register_client`` (``tth_oac_…``), or
    the https URL of your client ID metadata document. ``redirect_uri`` is where
    the browser comes back: one of the client's registered redirect URIs.
    ``resource`` is what the tokens are for: by default ``<issuer>/v1``, the API
    this SDK calls. ``timeout``, ``max_retries`` and ``ssl_context`` are the ones
    of ``TaskToHuman``.

    Make one and keep it: it reads the server's metadata once. It may be used
    from several threads.
    """

    def __init__(
        self,
        client_id: str,
        redirect_uri: str,
        *,
        issuer: str = DEFAULT_BASE_URL,
        resource: str | None = None,
        timeout: float = 30.0,
        max_retries: int = 2,
        ssl_context: ssl.SSLContext | None = None,
    ) -> None:
        self.client_id = _required(client_id, "client_id").strip()
        redirect = urllib.parse.urlsplit(_required(redirect_uri, "redirect_uri"))
        if not redirect.scheme or not redirect.netloc:
            raise ValueError("redirect_uri must be an absolute URL")
        self.redirect_uri = redirect_uri
        self.issuer = normalize_base_url(issuer, "issuer")
        self.resource = resource if resource is not None else f"{self.issuer}/v1"
        self._http = Http(timeout, max_retries, ssl_context)
        self._endpoints: _Endpoints | None = None
        self._endpoints_lock = threading.Lock()
        self._now: Callable[[], float] = time.time

    def __repr__(self) -> str:
        return f"OAuthClient(client_id={self.client_id!r}, issuer={self.issuer!r})"

    @staticmethod
    def register_client(
        name: str,
        redirect_uris: Sequence[str],
        *,
        issuer: str = DEFAULT_BASE_URL,
        timeout: float = 30.0,
        max_retries: int = 2,
        ssl_context: ssl.SSLContext | None = None,
    ) -> RegisteredClient:
        """Register a client and return its ``client_id``.

        Do it once, when you set your app up, and store the id: a client that
        is not used for 30 days is deleted, unless a connection made with it can
        still refresh. Redirect URIs are https, or http on ``localhost``,
        ``127.0.0.1`` or ``[::1]``; at most 10. The person sees ``name`` when
        they are asked to allow access.
        """
        if isinstance(redirect_uris, str):
            raise TypeError("redirect_uris must be a list of URLs, not one string")
        http = Http(timeout, max_retries, ssl_context)
        endpoints = _discover(http, normalize_base_url(issuer, "issuer"))
        body = json.dumps({"client_name": name, "redirect_uris": list(redirect_uris)}).encode("utf-8")
        status, answer = _call(http, "POST", endpoints.registration, body, "application/json", retry="rate_limit")
        client_id, uris, issued_at = (answer.get(k) for k in ("client_id", "redirect_uris", "client_id_issued_at"))
        if not isinstance(client_id, str) or not client_id:
            raise _invalid_response(status)
        return RegisteredClient(
            client_id=client_id,
            client_name=str(answer.get("client_name") or name),
            redirect_uris=[str(uri) for uri in (uris if isinstance(uris, list) else redirect_uris)],
            client_id_issued_at=issued_at if isinstance(issued_at, int) else None,
        )

    def create_authorization(self, state: str | None = None) -> AuthorizationRequest:
        """Start a sign-in: the URL to send the person's browser to.

        It has a new PKCE pair and, unless you give one, a random ``state``.
        Keep ``state`` and ``code_verifier`` in the person's session until the
        callback.
        """
        used_state = state if state is not None else secrets.token_urlsafe(32)
        if not isinstance(used_state, str) or not _STATE.fullmatch(used_state):
            raise ValueError("state must be 1 to 1024 printable ASCII characters")
        code_verifier = secrets.token_urlsafe(32)  # 43 characters
        digest = hashlib.sha256(code_verifier.encode("ascii")).digest()
        parameters = {
            "response_type": "code",
            "client_id": self.client_id,
            "redirect_uri": self.redirect_uri,
            "state": used_state,
            "scope": _SCOPE,
            "resource": self.resource,
            "code_challenge": base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii"),
            "code_challenge_method": "S256",
        }
        endpoint = self._discover().authorization
        url = f"{endpoint}{'&' if '?' in endpoint else '?'}{urllib.parse.urlencode(parameters)}"
        return AuthorizationRequest(url=url, state=used_state, code_verifier=code_verifier)

    def parse_callback(self, callback: str, expected_state: str) -> str:
        """Read the callback and return its ``code``.

        ``callback`` is the callback's URL (or its path with the query) or its
        query string; ``expected_state`` is the ``state`` you kept.

        Raises ``OAuthError`` with the code ``state_mismatch`` (not the sign-in
        this person started), ``issuer_mismatch`` (not an answer from
        TaskToHuman), ``access_denied`` (the person cancelled) or
        ``invalid_callback`` (no code).
        """
        _required(expected_state, "expected_state")
        query = _query_of(callback)

        def one(name: str) -> str | None:
            values = query.get(name, [])  # a repeated parameter is no value (RFC 6749, 3.1)
            return values[0] if len(values) == 1 else None

        if one("state") != expected_state:
            raise OAuthError("the callback's state is not the one this sign-in started with: start again", "state_mismatch")
        if one("iss") != self.issuer:
            raise OAuthError(f"the callback's iss is not {self.issuer}: the answer is not from it", "issuer_mismatch")
        if "error" in query:
            code = _error_code(one("error")) or "invalid_callback"
            what = "the person did not allow access" if code == "access_denied" else "the sign-in failed"
            raise OAuthError(f"{what} ({code})", code)
        found = one("code")
        if not found:
            raise OAuthError("the callback has no code", "invalid_callback")
        return found

    def exchange_code(self, code: str, code_verifier: str) -> TokenSet:
        """Exchange the callback's code for the first tokens.

        A code lasts 2 minutes and works once, so this is retried only after a
        429; after any other failure, start the sign-in again.
        """
        form = {
            "grant_type": "authorization_code",
            "code": _required(code, "code"),
            "code_verifier": _required(code_verifier, "code_verifier"),
            "client_id": self.client_id,
            "redirect_uri": self.redirect_uri,
            "resource": self.resource,
        }
        status, answer = self._post_form(self._discover().token, form, retry="rate_limit")
        return self._token_set(status, answer)

    def refresh(self, refresh_token: str) -> TokenSet:
        """Get the next tokens.

        The refresh token you pass is replaced: store the answer before you use
        it, and never use the old one again (it works for 60 more seconds, for a
        lost answer; later it ends the connection). An ``OAuthSession`` does all
        this for you. Raises ``SignInRequiredError`` when the connection is over.

        An attempt has a timeout of 15 seconds (or ``timeout``, if shorter) and
        none starts more than 45 seconds after the first, so a retry never comes
        too late for a replaced refresh token. A longer Retry-After is not
        waited for.
        """
        form = {
            "grant_type": "refresh_token",
            "refresh_token": _required(refresh_token, "refresh_token"),
            "client_id": self.client_id,
        }
        try:
            status, answer = self._post_form(
                self._discover().token,
                form,
                retry="safe",
                timeout=min(self._http.timeout, _REFRESH_TIMEOUT),
                start_within=_REFRESH_START_WITHIN,
            )
        except OAuthError as err:
            if err.code == "invalid_grant":
                raise _sign_in_required(err.status) from None
            raise
        return self._token_set(status, answer, refresh_token)

    def revoke(self, token: str) -> None:
        """End the connection. Either of its tokens does; the server answers the same when it had already ended."""
        form = {"token": _required(token, "token"), "client_id": self.client_id}
        self._post_form(self._discover().revocation, form, retry="safe")

    def _discover(self) -> _Endpoints:
        with self._endpoints_lock:
            if self._endpoints is None:
                self._endpoints = _discover(self._http, self.issuer)
            return self._endpoints

    def _post_form(
        self,
        url: str,
        form: Mapping[str, str],
        *,
        retry: RetryPolicy,
        timeout: float | None = None,
        start_within: float | None = None,
    ) -> tuple[int, dict[str, Any]]:
        body = urllib.parse.urlencode(form).encode("ascii")
        content_type = "application/x-www-form-urlencoded"
        return _call(
            self._http, "POST", url, body, content_type, retry=retry, timeout=timeout, start_within=start_within
        )

    def _token_set(self, status: int, answer: Mapping[str, Any], refresh_token: str | None = None) -> TokenSet:
        # refresh_token is kept when a refresh gives no new one.
        access_token, expires_in, scope = (answer.get(k) for k in ("access_token", "expires_in", "scope"))
        next_refresh_token = answer.get("refresh_token", refresh_token)
        if (
            not (isinstance(access_token, str) and access_token)
            or not (isinstance(next_refresh_token, str) and next_refresh_token)
            or isinstance(expires_in, bool)
            or not isinstance(expires_in, (int, float))
            or not 0 < expires_in < 1e9
        ):
            raise _invalid_response(status)
        return TokenSet(
            access_token=access_token,
            refresh_token=next_refresh_token,
            expires_at=datetime.fromtimestamp(self._now(), timezone.utc) + timedelta(seconds=expires_in),
            scope=scope if isinstance(scope, str) else _SCOPE,
        )


class AsyncOAuthClient:
    """The same calls as :class:`OAuthClient`, awaitable (``parse_callback`` sends nothing and is not).

    Each call runs the sync client in a worker thread, like ``AsyncTaskToHuman``.
    """

    def __init__(
        self,
        client_id: str,
        redirect_uri: str,
        *,
        issuer: str = DEFAULT_BASE_URL,
        resource: str | None = None,
        timeout: float = 30.0,
        max_retries: int = 2,
        ssl_context: ssl.SSLContext | None = None,
    ) -> None:
        self._sync = OAuthClient(
            client_id,
            redirect_uri,
            issuer=issuer,
            resource=resource,
            timeout=timeout,
            max_retries=max_retries,
            ssl_context=ssl_context,
        )

    def __repr__(self) -> str:
        return f"Async{self._sync!r}"

    @staticmethod
    async def register_client(
        name: str,
        redirect_uris: Sequence[str],
        *,
        issuer: str = DEFAULT_BASE_URL,
        timeout: float = 30.0,
        max_retries: int = 2,
        ssl_context: ssl.SSLContext | None = None,
    ) -> RegisteredClient:
        return await asyncio.to_thread(
            OAuthClient.register_client,
            name,
            redirect_uris,
            issuer=issuer,
            timeout=timeout,
            max_retries=max_retries,
            ssl_context=ssl_context,
        )

    async def create_authorization(self, state: str | None = None) -> AuthorizationRequest:
        return await asyncio.to_thread(self._sync.create_authorization, state)

    def parse_callback(self, callback: str, expected_state: str) -> str:
        return self._sync.parse_callback(callback, expected_state)

    async def exchange_code(self, code: str, code_verifier: str) -> TokenSet:
        return await asyncio.to_thread(self._sync.exchange_code, code, code_verifier)

    async def refresh(self, refresh_token: str) -> TokenSet:
        return await asyncio.to_thread(self._sync.refresh, refresh_token)

    async def revoke(self, token: str) -> None:
        await asyncio.to_thread(self._sync.revoke, token)


class _SessionState:
    """What both sessions keep about one connection."""

    def __init__(self, tokens: TokenSet) -> None:
        if not isinstance(tokens, TokenSet):
            raise TypeError("tokens must be a TokenSet (TokenSet.from_dict reads a stored one)")
        self._tokens = tokens
        # Renewed tokens that on_tokens has not stored yet. They are not used before it has.
        self._unsaved: TokenSet | None = None
        # Set for good once the server refused the refresh token; the error is made anew for each caller.
        self._over = False
        self._over_status: int | None = None
        self._now: Callable[[], float] = time.time

    def __repr__(self) -> str:
        return f"{type(self).__name__}(tokens='***')"

    def _is_fresh(self) -> bool:
        return self._tokens.expires_at.timestamp() - self._now() > _RENEW_BEFORE

    def _usable(self, refused_token: str | None) -> str | None:
        """The stored access token when it may be used as it is."""
        if self._over:
            raise _sign_in_required(self._over_status)
        current = self._tokens.access_token
        if refused_token == current or self._unsaved is not None or not self._is_fresh():
            return None
        return current

    def _end(self, err: SignInRequiredError) -> None:
        self._over_status = err.status
        self._over = True

    def _saved(self, tokens: TokenSet) -> None:
        self._tokens = tokens
        self._unsaved = None


class OAuthSession(_SessionState):
    """The tokens of one connection, renewed by themselves: the ``token_source`` of a ``TaskToHuman``.

    ``on_tokens`` is called with the new tokens after every refresh, before the
    new access token is used: store them there, in place of the old ones. If
    they are lost, the person must sign in again. When it raises, the call that
    needed the token fails with that error and the next one calls ``on_tokens``
    again with the same tokens. Do not use this session inside it.

    Use one session per connection in a process, from any number of threads.
    Several processes that use the same connection must share the stored tokens:
    a refresh replaces the refresh token, and an old copy used more than 60
    seconds later ends the connection.
    """

    def __init__(
        self, client: OAuthClient, tokens: TokenSet, on_tokens: Callable[[TokenSet], object] | None = None
    ) -> None:
        super().__init__(tokens)
        if isinstance(client, AsyncOAuthClient):
            raise TypeError("an OAuthSession takes an OAuthClient; use AsyncOAuthSession with an AsyncOAuthClient")
        self._client = client
        self._on_tokens = on_tokens
        self._lock = threading.Lock()
        self._renewal: concurrent.futures.Future[str] | None = None

    def access_token(self, *, refused_token: str | None = None) -> str:
        """The access token while it has more than 60 seconds left; otherwise a new one.

        With ``refused_token``, also a new one when that is still the current
        token. Threads at the same time share one refresh. Raises
        ``SignInRequiredError``, from then on, when the connection is over.
        """
        with self._lock:
            token = self._usable(refused_token)
            if token is not None:
                return token
            renewal = self._renewal
            mine = renewal is None
            if renewal is None:
                renewal = self._renewal = concurrent.futures.Future()
        if not mine:
            try:
                return renewal.result()
            except Exception as err:
                raise _own_copy(err) from err.__cause__
        try:
            token = self._renew()
        except BaseException as err:
            with self._lock:
                self._renewal = None
            # A KeyboardInterrupt is this thread's alone.
            renewal.set_exception(err if isinstance(err, Exception) else APIConnectionError("the refresh was interrupted"))
            raise
        with self._lock:
            self._renewal = None
        renewal.set_result(token)
        return token

    def _renew(self) -> str:
        if self._unsaved is not None:
            self._save(self._unsaved)
            if self._is_fresh():
                return self._tokens.access_token
        try:
            self._unsaved = self._client.refresh(self._tokens.refresh_token)
        except SignInRequiredError as err:
            self._end(err)
            raise
        self._save(self._unsaved)
        return self._tokens.access_token

    def _save(self, tokens: TokenSet) -> None:
        if self._on_tokens is not None:
            self._on_tokens(tokens)
        self._saved(tokens)


class AsyncOAuthSession(_SessionState):
    """The same as :class:`OAuthSession` for ``AsyncTaskToHuman`` and an :class:`AsyncOAuthClient`.

    ``on_tokens`` may be a coroutine function, which is awaited, or a plain one,
    which runs on the event loop. Use the session on one event loop. A caller
    that is cancelled does not stop a refresh that others wait for.
    """

    def __init__(
        self, client: AsyncOAuthClient, tokens: TokenSet, on_tokens: Callable[[TokenSet], object] | None = None
    ) -> None:
        super().__init__(tokens)
        if isinstance(client, OAuthClient):
            raise TypeError("an AsyncOAuthSession takes an AsyncOAuthClient; use OAuthSession with an OAuthClient")
        self._client = client
        self._on_tokens = on_tokens
        self._renewal: asyncio.Task[str] | None = None

    async def access_token(self, *, refused_token: str | None = None) -> str:
        """The access token while it has more than 60 seconds left; otherwise a new one.

        With ``refused_token``, also a new one when that is still the current token.
        """
        token = self._usable(refused_token)
        if token is not None:
            return token
        if self._renewal is None or self._renewal.done():
            self._renewal = asyncio.create_task(self._renew())
            # Read the outcome even when every caller was cancelled, so asyncio does not log it as never retrieved.
            self._renewal.add_done_callback(lambda task: task.cancelled() or task.exception())
        try:
            return await asyncio.shield(self._renewal)
        except Exception as err:
            raise _own_copy(err) from err.__cause__

    async def _renew(self) -> str:
        if self._unsaved is not None:
            await self._save(self._unsaved)
            if self._is_fresh():
                return self._tokens.access_token
        try:
            self._unsaved = await self._client.refresh(self._tokens.refresh_token)
        except SignInRequiredError as err:
            self._end(err)
            raise
        await self._save(self._unsaved)
        return self._tokens.access_token

    async def _save(self, tokens: TokenSet) -> None:
        if self._on_tokens is not None:
            result = self._on_tokens(tokens)
            if inspect.isawaitable(result):
                await result
        self._saved(tokens)


def _discover(http: Http, issuer: str) -> _Endpoints:
    """Read the authorization server's metadata (RFC 8414) and check that it is the issuer's own."""
    url = f"{issuer}/.well-known/oauth-authorization-server"
    status, metadata = _call(http, "GET", url, None, None, retry="safe")
    if metadata.get("issuer") != issuer:
        raise OAuthError(f"the metadata at {url} is of another issuer", "issuer_mismatch", status)

    own_origin = _origin(issuer)

    # Codes and tokens go only to the issuer's own origin. That is https, or http when the issuer itself is on this
    # computer (the only http issuer there can be). The page the person signs in on may be on another host.
    def endpoint(name: str, own: bool = True) -> str:
        value = metadata.get(name)
        origin = _origin(value) if isinstance(value, str) else None
        if not isinstance(value, str) or origin is None:
            raise _invalid_response(status)
        secure = origin[0] == "https" or (issuer.startswith("http:") and is_secure(urllib.parse.urlsplit(value)))
        if not (origin == own_origin if own else secure):
            raise _invalid_response(status)
        return value

    return _Endpoints(
        authorization=endpoint("authorization_endpoint", own=False),
        token=endpoint("token_endpoint"),
        registration=endpoint("registration_endpoint"),
        revocation=endpoint("revocation_endpoint"),
    )


def _origin(url: str) -> tuple[str, str, int | None] | None:
    """The scheme, host and port of a URL; ``None`` when it has no host or cannot be read."""
    try:
        parts = urllib.parse.urlsplit(url)
        port = parts.port
    except ValueError:
        return None
    if not parts.hostname:
        return None
    return parts.scheme, parts.hostname, port if port is not None else {"https": 443, "http": 80}.get(parts.scheme)


def _call(
    http: Http,
    method: str,
    url: str,
    body: bytes | None,
    content_type: str | None,
    *,
    retry: RetryPolicy,
    timeout: float | None = None,
    start_within: float | None = None,
) -> tuple[int, dict[str, Any]]:
    """One request to the authorization server, without an Authorization header; ``{}`` when the answer is not JSON."""
    headers = {"Accept": "application/json"}
    if content_type is not None:
        headers["Content-Type"] = content_type
    status, raw, _ = http.exchange(
        method, url, body, headers, retry=retry, to_error=_server_error, timeout=timeout, start_within=start_within
    )
    answer = _parse_json(raw)
    return status, answer if isinstance(answer, dict) else {}


def _server_error(status: int, body: Any, retry_after: int | None) -> OAuthError:
    # OAuth's {"error"}, or the code of a problem document. Only the code is shown, never the rest of the answer.
    answer = body if isinstance(body, dict) else {}
    fallback = "server_error" if status >= 500 else f"http_{status}"
    code = _error_code(answer.get("error")) or _error_code(answer.get("code")) or fallback
    return OAuthError(f"the sign-in server refused the request ({status} {code})", code, status, retry_after)


def _error_code(value: object) -> str | None:
    """An error code as OAuth and the API write them; ``None`` for anything else, which could be any text."""
    return value if isinstance(value, str) and _ERROR_CODE.fullmatch(value) else None


def _invalid_response(status: int) -> OAuthError:
    return OAuthError(f"the sign-in server's answer ({status}) is not what the SDK expects", "invalid_response", status)


def _sign_in_required(status: int | None) -> SignInRequiredError:
    return SignInRequiredError(
        "the connection to TaskToHuman is over (invalid_grant): the person must sign in again", "invalid_grant", status
    )


def _own_copy(err: Exception) -> Exception:
    """Callers that shared one refresh each get an error of their own: create_task puts its idempotency key on it."""
    if isinstance(err, OAuthError):
        return type(err)(str(err), err.code, err.status, err.retry_after)
    if isinstance(err, APIConnectionError):
        return APIConnectionError(str(err))
    return err


def _query_of(callback: str) -> dict[str, list[str]]:
    """The query of a callback given as a URL, a path with a query, or a query string."""
    if not isinstance(callback, str):
        raise TypeError("callback must be the callback's URL or query string")
    text = callback.split("#", 1)[0]
    if re.match(r"[A-Za-z][A-Za-z0-9+.-]*:|[/?]", text):
        text = text.partition("?")[2]
    return urllib.parse.parse_qs(text, keep_blank_values=True)


def _required(value: object, name: str) -> str:
    """Refuse a missing value without showing what was given."""
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"{name} is required")
    return value
