"""The HTTP transport: standard library only (urllib)."""

from __future__ import annotations

import http.client
import inspect
import json
import re
import ssl
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from email.message import Message
from typing import TYPE_CHECKING, Any, Callable, Literal, Mapping, Union

from ._errors import APIConnectionError, APIError, TaskToHumanError, error_for
from ._version import __version__

if TYPE_CHECKING:
    from ._oauth import TokenSource

DEFAULT_BASE_URL = "https://api.tasktohuman.com"
USER_AGENT = f"tasktohuman-python/{__version__}"

# A Retry-After longer than this is not waited for: the error is raised at once.
MAX_RETRY_AFTER = 60

# "safe": retried on 429, 5xx and network errors (GET, create with its
# idempotency key, and uploads, whose bytes are in memory and sent again). "rate_limit": retried on 429 only (cancel, where a lost
# success followed by a retry would surface as a misleading 409; the exchange of a sign-in code, which works once;
# and a client registration).
RetryPolicy = Literal["safe", "rate_limit"]

# An API key or a fixed access token, or the source asked for an access token before every request.
Credential = Union[str, "TokenSource"]

# Builds the error for a status that is not 2xx, from the parsed JSON body (None when it was not JSON) and Retry-After.
ErrorFactory = Callable[[int, Any, Union[int, None]], TaskToHumanError]

# WWW-Authenticate: Bearer error="invalid_token": the access token expired, was replaced or was revoked.
_INVALID_TOKEN = re.compile(r'\s*Bearer\b.*\berror\s*=\s*"?invalid_token\b', re.IGNORECASE)

_LOCAL_HOSTS = {"localhost", "127.0.0.1", "::1"}


class _RefuseRedirects(urllib.request.HTTPRedirectHandler):
    """The API never redirects; following one would send the key elsewhere."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):  # type: ignore[no-untyped-def]
        return None  # urllib then raises HTTPError with the 3xx status


def is_secure(parts: urllib.parse.SplitResult) -> bool:
    """https, or plain http on this computer only."""
    host = (parts.hostname or "").lower()
    local = host in _LOCAL_HOSTS or host.endswith(".localhost")
    return bool(host) and (parts.scheme == "https" or (parts.scheme == "http" and local))


def normalize_base_url(base_url: str, name: str = "base_url") -> str:
    """Trim trailing slashes; refuse ``http:`` except for a local host. ``name`` starts the error messages."""
    url = base_url.strip().rstrip("/")
    parts = urllib.parse.urlsplit(url)
    if not parts.hostname or parts.scheme not in ("https", "http"):
        raise ValueError(f"{name} must be an absolute https URL")
    if not is_secure(parts):
        raise ValueError(f"{name} must use https (http is allowed only for localhost)")
    if parts.username or parts.password or parts.query or parts.fragment:
        raise ValueError(f"{name} must not contain credentials, a query or a fragment")
    return url


def _parse_retry_after(value: str | None) -> int | None:
    if value is None:
        return None
    value = value.strip()
    return int(value) if value.isascii() and value.isdigit() else None


def header_safe(value: object) -> str | None:
    """An API key or access token as it may go in a header; ``None`` when it may not. Never put ``value`` in an error."""
    text = value.strip() if isinstance(value, str) else ""
    return text if re.fullmatch(r"[\x21-\x7e]+", text) else None


class Http:
    """Sends requests, with timeouts and retries. Shared by the API's transport and the OAuth client."""

    def __init__(self, timeout: float, max_retries: int, ssl_context: ssl.SSLContext | None) -> None:
        if max_retries < 0:
            raise ValueError("max_retries must be 0 or more")
        self.timeout = timeout
        self.max_retries = max_retries
        self._opener = urllib.request.build_opener(
            _RefuseRedirects(), urllib.request.HTTPSHandler(context=ssl_context)
        )
        self._sleep: Callable[[float], None] = time.sleep
        self._now: Callable[[], float] = time.time

    def exchange(
        self,
        method: str,
        url: str,
        data: bytes | None,
        headers: Mapping[str, str],
        *,
        retry: RetryPolicy,
        to_error: ErrorFactory,
        credential: Credential | None = None,
        timeout: float | None = None,
        start_within: float | None = None,
    ) -> tuple[int, bytes, Message]:
        """The status, body and headers of a 2xx answer; any other status raises ``to_error``'s error.

        With a token source, a 401 ``invalid_token`` makes it tell the source once which token was refused and send
        the request again with the one it returns; that is not one of the ``max_retries``.

        ``timeout`` replaces the configured one. No attempt starts later than ``start_within`` seconds after the first
        one did, whatever ``max_retries`` and Retry-After say.
        """
        all_headers = {"User-Agent": USER_AGENT, **headers}
        refused: str | None = None  # the access token that the attempt just before this one was refused for
        renewed = False
        started = self._now()

        def may_start_in(seconds: float) -> bool:
            return start_within is None or self._now() - started + seconds <= start_within

        failure: TaskToHumanError
        attempt = 0
        while True:
            token = credential if credential is None or isinstance(credential, str) else _ask_token(credential, refused)
            refused = None
            if token is not None:
                all_headers["Authorization"] = "Bearer " + token
            try:
                status, raw, answered = self._send(method, url, data, all_headers, timeout)
            except APIConnectionError as err:
                if retry != "safe" or attempt >= self.max_retries:
                    raise
                failure, delay = err, self._backoff(attempt)
            else:
                if 200 <= status < 300:
                    return status, raw, answered
                challenge = answered.get("WWW-Authenticate") or ""
                if status == 401 and not renewed and not isinstance(credential, (str, type(None))):
                    if _INVALID_TOKEN.match(challenge):
                        # Refused before anything was done, so any request may be sent again, whatever its policy.
                        refused, renewed = token, True
                        continue
                retry_after = _parse_retry_after(answered.get("Retry-After"))
                waits = status in (429, 503) and retry_after is not None
                retryable = status == 429 or (retry == "safe" and status >= 500)
                too_long = waits and retry_after is not None and retry_after > MAX_RETRY_AFTER
                failure = to_error(status, _parse_json(raw), retry_after)
                if not retryable or attempt >= self.max_retries or too_long:
                    raise failure
                delay = float(retry_after) if waits and retry_after is not None else self._backoff(attempt)
            if not may_start_in(delay):
                raise failure
            self._sleep(delay)
            if not may_start_in(0):  # the wait took longer than asked
                raise failure
            attempt += 1

    @staticmethod
    def _backoff(attempt: int) -> float:
        return 0.5 * float(1 << attempt)

    def _send(
        self, method: str, url: str, data: bytes | None, headers: dict[str, str], timeout: float | None = None
    ) -> tuple[int, bytes, Message]:
        req = urllib.request.Request(url, data=data, method=method, headers=headers)
        try:
            with self._opener.open(req, timeout=self.timeout if timeout is None else timeout) as resp:
                return resp.status, resp.read(), resp.headers
        except urllib.error.HTTPError as exc:
            raw = _read_quietly(exc)
            exc.close()
            return exc.code, raw, exc.headers if exc.headers is not None else Message()
        except (urllib.error.URLError, http.client.HTTPException, OSError) as exc:
            reason = getattr(exc, "reason", None) or exc
            raise APIConnectionError(f"request to {urllib.parse.urlsplit(url).netloc} failed: {reason}") from exc


def _ask_token(source: TokenSource, refused: str | None) -> str:
    value: object = source.access_token(refused_token=refused)
    if inspect.iscoroutine(value):
        value.close()
        raise TypeError("token_source.access_token() is a coroutine: use AsyncTaskToHuman, or a source without async")
    token = header_safe(value)
    if token is None:
        raise TypeError("token_source.access_token() did not return an access token")
    return token


class Transport(Http):
    """Sends one API call, with retries. Holds the credential; never shows it."""

    def __init__(
        self,
        credential: Credential,
        base_url: str,
        timeout: float,
        max_retries: int,
        ssl_context: ssl.SSLContext | None,
    ) -> None:
        super().__init__(timeout, max_retries, ssl_context)
        self.__credential = credential
        self.base_url = normalize_base_url(base_url)

    def __repr__(self) -> str:
        return f"Transport(base_url={self.base_url!r}, credential='***')"

    def request(
        self,
        method: str,
        path: str,
        *,
        query: Mapping[str, str] | None = None,
        body: Mapping[str, Any] | None = None,
        upload: tuple[str, bytes] | None = None,
        headers: Mapping[str, str] | None = None,
        retry: RetryPolicy = "safe",
    ) -> Any:
        raw, _ = self.request_raw(method, path, query=query, body=body, upload=upload, headers=headers, retry=retry)
        try:
            return json.loads(raw)
        except ValueError:
            raise TaskToHumanError("the API answered with a body that is not JSON") from None

    def request_raw(
        self,
        method: str,
        path: str,
        *,
        query: Mapping[str, str] | None = None,
        body: Mapping[str, Any] | None = None,
        upload: tuple[str, bytes] | None = None,
        headers: Mapping[str, str] | None = None,
        retry: RetryPolicy = "safe",
    ) -> tuple[bytes, Message]:
        """The answer's body and headers, unparsed (for downloads); errors and retries as ``request``.

        ``upload`` is a file name and its bytes, sent as the multipart part ``file`` instead of a JSON body.
        """
        url = self.base_url + path
        if query:
            url += "?" + urllib.parse.urlencode(query)
        all_headers = {"Accept": "application/json"}
        data: bytes | None = None
        if upload is not None:
            data, all_headers["Content-Type"] = _multipart(*upload)
        elif body is not None:
            data = json.dumps(body, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            all_headers["Content-Type"] = "application/json"
        if headers:
            all_headers.update(headers)

        _, raw, answered = self.exchange(
            method, url, data, all_headers, retry=retry, to_error=_api_error, credential=self.__credential
        )
        return raw, answered


def _multipart(filename: str, content: bytes) -> tuple[bytes, str]:
    """One part named ``file``, encoded as browsers do: the name in UTF-8, with ``"``, CR and LF percent-encoded."""
    boundary = "tasktohuman-" + uuid.uuid4().hex
    name = filename.replace('"', "%22").replace("\r", "%0D").replace("\n", "%0A")
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{name}"\r\n'
        "Content-Type: application/octet-stream\r\n\r\n"
    ).encode("utf-8")
    return head + content + f"\r\n--{boundary}--\r\n".encode("ascii"), f"multipart/form-data; boundary={boundary}"


def _read_quietly(exc: urllib.error.HTTPError) -> bytes:
    try:
        return exc.read()
    except (OSError, http.client.HTTPException):
        return b""


def _parse_json(raw: bytes) -> Any:
    try:
        return json.loads(raw) if raw else None
    except ValueError:
        return None


def _api_error(status: int, body: Any, retry_after: int | None) -> APIError:
    problem = body if isinstance(body, dict) and isinstance(body.get("code"), str) else {}
    return error_for(status, problem, retry_after)
