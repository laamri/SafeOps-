"""Helpers for the Tiko end-to-end API scenario (scripts/e2e/scenario.py).

Talks to the RUNNING Docker Compose stack exactly like the browser does: the Keycloak sign-in
form (Authorization Code + PKCE on the public "frontend" client) and the api-gateway on the host.
No service is bypassed and no header is forged. Test identities are created in the realm with
kcadm inside the keycloak container (verified e-mail, so no SMTP is needed for them). Self-registration
reads its verification e-mail from the local Mailpit SMTP server (docker compose service "mailpit").
"""
from __future__ import annotations

import base64
import hashlib
import html
import json
import os
import re
import secrets
import subprocess
import time
import urllib.parse
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parents[2]


def env_value(name: str, default: str) -> str:
    if os.environ.get(name):
        return os.environ[name]
    env = ROOT / ".env"
    if env.exists():
        for line in env.read_text(encoding="utf-8").splitlines():
            if line.startswith(name + "="):
                return line.split("=", 1)[1].strip() or default
    return default


GATEWAY = os.environ.get("TIKO_GATEWAY", f"http://localhost:{env_value('GATEWAY_PORT', '8888')}")
KEYCLOAK = os.environ.get("TIKO_KEYCLOAK", f"http://localhost:{env_value('KEYCLOAK_PORT', '8180')}")
FRONTEND = os.environ.get("TIKO_FRONTEND", f"http://localhost:{env_value('FRONTEND_PORT', '3000')}")
MAILPIT = os.environ.get("TIKO_MAILPIT", f"http://localhost:{env_value('MAILPIT_UI_PORT', '8025')}")
REALM = "tiko"


class Checks:
    def __init__(self) -> None:
        self.passed = 0
        self.failed: list[str] = []

    def check(self, label: str, expected, actual) -> bool:
        ok = expected(actual) if callable(expected) else expected == actual
        if ok:
            self.passed += 1
            print(f"  PASS  {label}")
        else:
            self.failed.append(label)
            print(f"  FAIL  {label} (expected {expected if not callable(expected) else 'predicate'}, got {actual!r})")
        return ok

    def summary(self) -> int:
        print(f"\n{self.passed} passed, {len(self.failed)} failed")
        for label in self.failed:
            print(f"  - {label}")
        return 0 if not self.failed else 1


# ------------------------------------------------------------------ Keycloak
def compose(*args: str, stdin: str | None = None) -> str:
    result = subprocess.run(["docker", "compose", *args], cwd=ROOT, input=stdin, capture_output=True, text=True)
    if result.returncode != 0:
        raise RuntimeError(f"docker compose {' '.join(args[:3])} failed: {result.stderr.strip()[:400]}")
    return result.stdout


def kcadm(script: str) -> str:
    """Runs kcadm commands (bash) inside the keycloak container, logged in to master."""
    login = ('/opt/keycloak/bin/kcadm.sh config credentials --config /tmp/e2e.config --server http://localhost:8080 '
             '--realm master --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" >/dev/null && ')
    return compose("exec", "-T", "keycloak", "bash", "-c", login + script)


def ensure_identity(email: str, password: str, first: str, last: str) -> None:
    """A realm user with a verified e-mail and a known password (created once, password reset each run)."""
    kc = "/opt/keycloak/bin/kcadm.sh"
    q = lambda s: "'" + s.replace("'", "'\\''") + "'"
    kcadm(
        f"id=$({kc} get users -r {REALM} -q exact=true -q email={q(email)} --fields id --format csv --noquotes --config /tmp/e2e.config | head -n1); "
        f"if [ -z \"$id\" ]; then {kc} create users -r {REALM} --config /tmp/e2e.config -s username={q(email)} -s email={q(email)} "
        f"-s firstName={q(first)} -s lastName={q(last)} -s enabled=true -s emailVerified=true >/dev/null; fi; "
        f"{kc} set-password -r {REALM} --config /tmp/e2e.config --username {q(email)} --new-password {q(password)}"
    )


def login(email: str, password: str, origin: str | None = None) -> str:
    """The browser's sign-in, without a browser: Keycloak's form, then the PKCE code exchange.
    origin: the address the page was opened at (an organization's own address, by default the portal)."""
    s = requests.Session()
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    redirect = (origin or FRONTEND) + "/auth/return"
    page = s.get(f"{KEYCLOAK}/realms/{REALM}/protocol/openid-connect/auth", params={
        "client_id": "frontend", "redirect_uri": redirect, "response_type": "code", "scope": "openid",
        "code_challenge": challenge, "code_challenge_method": "S256", "state": secrets.token_hex(8),
    })
    match = re.search(r'<form[^>]*id="kc-form-login"[^>]*action="([^"]+)"', page.text) or re.search(r'action="([^"]+login-actions/authenticate[^"]+)"', page.text)
    if not match:
        raise RuntimeError(f"no Keycloak login form ({page.status_code})")
    # Keycloak marks its cookies Secure; browsers send them to http://localhost (a secure context),
    # requests does not. Do what the browser does.
    for cookie in s.cookies:
        cookie.secure = False
    answer = s.post(html.unescape(match.group(1)), data={"username": email, "password": password, "credentialId": ""},
                    allow_redirects=False)
    location = answer.headers.get("Location", "")
    if not location.startswith(redirect):
        raise RuntimeError(f"sign-in refused for {email} ({answer.status_code})")
    code = urllib.parse.parse_qs(urllib.parse.urlparse(location).query)["code"][0]
    token = s.post(f"{KEYCLOAK}/realms/{REALM}/protocol/openid-connect/token", data={
        "grant_type": "authorization_code", "client_id": "frontend", "code": code,
        "redirect_uri": redirect, "code_verifier": verifier,
    })
    token.raise_for_status()
    return token.json()["access_token"]


def _authorize(origin: str | None):
    """Opens Keycloak's sign-in page like the browser: returns the session, the page and the PKCE parts."""
    s = requests.Session()
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    redirect = (origin or FRONTEND) + "/auth/return"
    page = s.get(f"{KEYCLOAK}/realms/{REALM}/protocol/openid-connect/auth", params={
        "client_id": "frontend", "redirect_uri": redirect, "response_type": "code", "scope": "openid",
        "code_challenge": challenge, "code_challenge_method": "S256", "state": secrets.token_hex(8),
    })
    return s, page, redirect, verifier


def _secure_cookies_for_http(s: requests.Session) -> None:
    # Keycloak marks its cookies Secure; browsers send them to http://localhost (a secure context),
    # requests does not. Do what the browser does.
    for cookie in s.cookies:
        cookie.secure = False


def _exchange(s: requests.Session, location: str, redirect: str, verifier: str) -> str:
    code = urllib.parse.parse_qs(urllib.parse.urlparse(location).query)["code"][0]
    token = s.post(f"{KEYCLOAK}/realms/{REALM}/protocol/openid-connect/token", data={
        "grant_type": "authorization_code", "client_id": "frontend", "code": code,
        "redirect_uri": redirect, "code_verifier": verifier,
    })
    token.raise_for_status()
    return token.json()["access_token"]


def mails_to(recipient: str, seconds: float = 30) -> list[dict]:
    """Messages Mailpit received for this address (newest first), waiting up to `seconds` for one."""
    deadline = time.time() + seconds
    while True:
        found = requests.get(f"{MAILPIT}/api/v1/search", params={"query": f'to:"{recipient}"'}, timeout=10).json()
        messages = [requests.get(f"{MAILPIT}/api/v1/message/{m['ID']}", timeout=10).json() for m in found.get("messages", [])]
        if messages or time.time() > deadline:
            return messages
        time.sleep(2)


def register(email: str, password: str, first: str, last: str, origin: str | None = None,
             other_browser: bool = False) -> dict:
    """Self-registration in the browser, without a browser: "Créer mon compte" on Keycloak's page, the
    verification e-mail read from Mailpit, its link followed, then the code exchange.
    other_browser: the link is opened where the registration's Keycloak session is unknown; Keycloak
    then returns to the client's base address, without the original PKCE request (result "returned_to").
    Returns what each stage gave, so the caller checks every one."""
    result: dict = {"form": False, "verify_page": False, "mail": None, "password_step": False, "token": None,
                    "returned_to": None}
    s, page, redirect, verifier = _authorize(origin)
    link = re.search(r'href="([^"]*login-actions/registration[^"]*)"', page.text)
    if not link:
        return result
    _secure_cookies_for_http(s)
    form_page = s.get(urllib.parse.urljoin(KEYCLOAK, html.unescape(link.group(1))))
    form = re.search(r'<form[^>]*id="kc-register-form"[^>]*action="([^"]+)"', form_page.text)
    result["form"] = form is not None
    if not form:
        return result
    _secure_cookies_for_http(s)
    answer = s.post(html.unescape(form.group(1)), data={
        "firstName": first, "lastName": last, "email": email, "username": email,
        "password": password, "password-confirm": password}, allow_redirects=True)
    result["verify_page"] = "login-actions/" in answer.url and ("email" in answer.text.lower())
    mails = mails_to(email)
    if not mails:
        return result
    mail = mails[0]
    result["mail"] = {"from": mail["From"], "subject": mail["Subject"], "text": mail.get("Text", "")}
    action = re.search(r'(https?://\S+login-actions/action-token\?\S+)', mail.get("Text", ""))
    if not action:
        return result
    if other_browser:
        s = requests.Session()
        redirect = FRONTEND + "/auth/return"
    _secure_cookies_for_http(s)
    followed = s.get(action.group(1), allow_redirects=False)
    # Keycloak may ask to confirm before going back to the application
    for _ in range(5):
        location = followed.headers.get("Location", "")
        if location.startswith(redirect):
            result["returned_to"] = location.split("?")[0].split("#")[0]
            if not other_browser:
                result["token"] = _exchange(s, location, redirect, verifier)
            return result
        if location:
            _secure_cookies_for_http(s)
            followed = s.get(urllib.parse.urljoin(KEYCLOAK, location), allow_redirects=False)
            continue
        # Keycloak 26 registers without a password: it is chosen once the e-mail is confirmed
        choose = re.search(r'<form[^>]*action="([^"]+)"[^>]*>(?:(?!</form>).)*name="password-new"', followed.text, re.S)
        if choose:
            result["password_step"] = True
            _secure_cookies_for_http(s)
            followed = s.post(html.unescape(choose.group(1)), data={"password-new": password, "password-confirm": password},
                              allow_redirects=False)
            continue
        # without the registration's session, Keycloak ends on a page whose link leads back to the client
        back = re.search(r'href="(' + re.escape(redirect) + r')"', followed.text)
        if back and other_browser:
            result["returned_to"] = back.group(1)
            return result
        proceed = re.search(r'href="([^"]*login-actions/[^"]*)"', followed.text)
        if not proceed:
            break
        _secure_cookies_for_http(s)
        followed = s.get(urllib.parse.urljoin(KEYCLOAK, html.unescape(proceed.group(1))), allow_redirects=False)
    result["last_page"] = followed.status_code
    return result


# ------------------------------------------------------------------ API
class Api:
    """One caller of the api-gateway. organization: the X-Tiko-Organization the browser would send."""

    def __init__(self, token: str | None = None, organization: str | None = None, host: str | None = None) -> None:
        self.token = token
        self.organization = organization
        # the address bar: an organization's own address (fit.localhost:3000) is sent as the Host
        self.host = host

    def call(self, method: str, path: str, body=None, organization: str | None = None, headers=None):
        h = {"Accept": "application/json"}
        if self.token:
            h["Authorization"] = "Bearer " + self.token
        org = organization if organization is not None else self.organization
        if org:
            h["X-Tiko-Organization"] = org
        if self.host:
            h["Host"] = self.host
        if headers:
            h.update(headers)
        response = requests.request(method, GATEWAY + path, json=body, headers=h, timeout=30)
        try:
            data = response.json() if response.content else None
        except ValueError:
            data = response.text
        return response.status_code, data

    def get(self, path, **kw):
        return self.call("GET", path, **kw)

    def post(self, path, body=None, **kw):
        return self.call("POST", path, body, **kw)

    def put(self, path, body=None, **kw):
        return self.call("PUT", path, body, **kw)


def psql(database: str, sql: str) -> str:
    user = env_value("POSTGRES_SUPERUSER", "postgres")
    return compose("exec", "-T", "postgres", "psql", "-qtA", "-U", user, "-d", database, "-c", sql).strip()


def save_accounts(accounts: dict) -> Path:
    """The generated test identities, for a human tester: gitignored (.env.* pattern), never printed."""
    path = ROOT / ".env.e2e-accounts.json"
    path.write_text(json.dumps(accounts, indent=2), encoding="utf-8")
    return path


class SseListener:
    """Reads a Server-Sent Events stream in the background, like the browser's EventSource."""

    def __init__(self, path: str, token: str | None = None) -> None:
        import threading
        self.events: list[str] = []
        self.status: int | None = None
        headers = {"Accept": "text/event-stream"}
        if token:
            headers["Authorization"] = "Bearer " + token
        self._response = requests.get(GATEWAY + path, headers=headers, stream=True, timeout=(5, 60))
        self.status = self._response.status_code
        self._thread = threading.Thread(target=self._read, daemon=True)
        self._thread.start()

    def _read(self) -> None:
        try:
            for line in self._response.iter_lines(decode_unicode=True):
                if line and line.startswith("event:"):
                    self.events.append(line.split(":", 1)[1].strip())
        except Exception:
            pass

    def wait_for(self, count: int, seconds: float = 10) -> list[str]:
        import time
        end = time.time() + seconds
        while len(self.events) < count and time.time() < end:
            time.sleep(0.2)
        return list(self.events)

    def close(self) -> None:
        self._response.close()
