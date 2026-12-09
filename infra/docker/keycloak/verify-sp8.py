#!/usr/bin/env python3
"""
SP-8 end-to-end check of the "yhrm browser" flow (configure-sp8.mjs) on a running dev stack (Keycloak + Mailpit).
Drives the real login pages over HTTP (authorization code + PKCE, client yourhrm-web), reads the one-time codes from
Mailpit and checks the tokens. Creates three throw-away users and deletes them at the end.

  python3 infra/docker/keycloak/verify-sp8.py

Scenarios:
  1. employee, plain login                          -> acr "basic", no code asked
  2. employee, acr_values=step-up + max_age=0       -> password + e-mail code -> acr "step-up", fresh auth_time
     (a wrong code first: the form says so and the right code still works)
  3. MFA required by role (yhrm_mfa_required=true)  -> password + e-mail code on a plain login
  4. former employee (yhrm_login_mode=EMAIL_OTP,    -> login_hint pre-fills the personal e-mail, code only,
     no password)                                      no password form
"""
import base64
import hashlib
import html
import json
import re
import secrets
import sys
import time
import urllib.parse

import requests

KC = "http://localhost:8180"
REALM = "yourhrm"
CLIENT = "yourhrm-web"
REDIRECT = "http://localhost:5173/bff/callback"
MAILPIT = "http://localhost:8025"
PASSWORD = "Sp8_dev_pass1"

failures = []


def check(label, condition, detail=""):
    print(("  ok   " if condition else "  FAIL ") + label + ("" if condition else f"  ({detail})"))
    if not condition:
        failures.append(label)


def admin():
    t = requests.post(f"{KC}/realms/master/protocol/openid-connect/token",
                      data={"client_id": "admin-cli", "username": "admin", "password": "admin_dev",
                            "grant_type": "password"}).json()["access_token"]
    return {"Authorization": "Bearer " + t}


def make_user(h, username, email, attributes, password=True):
    base = f"{KC}/admin/realms/{REALM}/users"
    for u in requests.get(base, headers=h, params={"username": username, "exact": "true"}).json():
        requests.delete(f"{base}/{u['id']}", headers=h)
    r = requests.post(base, headers=h, json={"username": username, "email": email, "emailVerified": True,
                                            "enabled": True, "firstName": "SP8", "lastName": username,
                                            "attributes": attributes})
    r.raise_for_status()
    uid = r.headers["Location"].rsplit("/", 1)[1]
    if password:
        requests.put(f"{base}/{uid}/reset-password", headers=h,
                     json={"type": "password", "value": PASSWORD, "temporary": False}).raise_for_status()
    back = requests.get(f"{base}/{uid}", headers=h).json().get("attributes", {})
    for k, v in attributes.items():
        if back.get(k) != v:
            sys.exit(f"Keycloak dropped attribute {k} of {username}: unmanaged attributes disabled? {back}")
    return uid


def form_action(page):
    m = re.search(r'<form[^>]*id="(?:kc-form-login|kc-otp-login-form)"[^>]*action="([^"]+)"', page) \
        or re.search(r'<form[^>]*action="([^"]+)"', page)
    if not m:
        raise AssertionError("no form on page:\n" + page[:1500])
    return html.unescape(m.group(1))


def mail_code(to, after):
    for _ in range(30):
        msgs = requests.get(f"{MAILPIT}/api/v1/search", params={"query": f"to:{to}"}).json().get("messages", [])
        fresh = [m for m in msgs if m["Created"] > after]
        if fresh:
            text = requests.get(f"{MAILPIT}/api/v1/message/{fresh[0]['ID']}").json()["Text"]
            return re.search(r"\b(\d{6})\b", text).group(1)
        time.sleep(0.5)
    raise AssertionError(f"no code e-mail to {to}")


def now_iso():
    return time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime())


class Login:
    def __init__(self, **extra):
        self.s = requests.Session()
        self.verifier = secrets.token_urlsafe(48)
        challenge = base64.urlsafe_b64encode(hashlib.sha256(self.verifier.encode()).digest()).rstrip(b"=").decode()
        q = {"response_type": "code", "client_id": CLIENT, "redirect_uri": REDIRECT, "scope": "openid",
             "state": "s", "code_challenge": challenge, "code_challenge_method": "S256", **extra}
        self.page = self.s.get(f"{KC}/realms/{REALM}/protocol/openid-connect/auth", params=q).text
        self._insecure()
        self.code = None
        self.pages = [self.page]

    def _insecure(self):
        # Keycloak marks its cookies Secure; browsers send them to http://localhost (a secure context), requests
        # does not, so the dev check clears the flag.
        for c in self.s.cookies:
            c.secure = False

    def post(self, data):
        r = self.s.post(form_action(self.page), data=data, allow_redirects=False)
        self._insecure()
        if r.status_code in (302, 303) and r.headers["Location"].startswith(REDIRECT):
            self.code = urllib.parse.parse_qs(urllib.parse.urlparse(r.headers["Location"]).query)["code"][0]
            self.page = ""
        elif r.status_code in (302, 303):
            self.page = self.s.get(urllib.parse.urljoin(KC, r.headers["Location"])).text
            self._insecure()
        else:
            self.page = r.text
        self.pages.append(self.page)
        return self

    def token(self):
        assert self.code, "no authorization code; last page:\n" + self.page[:1500]
        t = requests.post(f"{KC}/realms/{REALM}/protocol/openid-connect/token",
                          data={"grant_type": "authorization_code", "client_id": CLIENT, "code": self.code,
                                "redirect_uri": REDIRECT, "code_verifier": self.verifier}).json()
        part = t["access_token"].split(".")[1]
        return json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4)))


def has_otp_form(page):
    return 'name="code"' in page and "yhrm-otp" in page


def main():
    h = admin()
    run = secrets.token_hex(3)
    emp_mail, mfa_mail, leaver_mail = (f"sp8.{n}.{run}@demo.local" for n in ("employee", "mfa", "leaver"))
    users = [make_user(h, f"sp8.employee.{run}", emp_mail, {}),
             make_user(h, f"sp8.mfa.{run}", mfa_mail, {"yhrm_mfa_required": ["true"]}),
             make_user(h, f"sp8.leaver.{run}", leaver_mail, {"yhrm_login_mode": ["EMAIL_OTP"]}, password=False)]
    try:
        print("1. plain login")
        l1 = Login().post({"username": f"sp8.employee.{run}"}).post({"password": PASSWORD})
        c1 = l1.token()
        check("no one-time code asked", not any(has_otp_form(p) for p in l1.pages))
        check("acr is basic", c1.get("acr") == "basic", c1.get("acr"))

        print("2. step-up (acr_values=step-up, max_age=0)")
        t0 = now_iso()
        l2 = Login(acr_values="step-up", max_age="0").post({"username": f"sp8.employee.{run}"})
        l2.post({"password": PASSWORD})
        check("e-mail code form shown after the password", has_otp_form(l2.page))
        check("address is masked on the form", "s****@demo.local" in l2.page, "mask")
        code = mail_code(emp_mail, t0)
        wrong = "000000" if code != "000000" else "111111"
        l2.post({"code": wrong})
        check("a wrong code is refused", has_otp_form(l2.page) and ("not correct" in l2.page
                                                                     or "không đúng" in l2.page))
        l2.post({"code": code})
        c2 = l2.token()
        check("acr is step-up", c2.get("acr") == "step-up", c2.get("acr"))
        check("auth_time is fresh", abs(time.time() - c2.get("auth_time", 0)) < 60, c2.get("auth_time"))

        print("3. MFA required by role")
        t0 = now_iso()
        l3 = Login().post({"username": f"sp8.mfa.{run}"}).post({"password": PASSWORD})
        check("code asked after the password", has_otp_form(l3.page))
        l3.post({"code": mail_code(mfa_mail, t0)})
        check("signed in with the code", "sub" in l3.token())

        print("4. former employee by personal e-mail")
        t0 = now_iso()
        l4 = Login(login_hint=leaver_mail)
        check("login_hint pre-fills the e-mail", leaver_mail in l4.page)
        l4.post({"username": leaver_mail})
        check("no password form, code asked", has_otp_form(l4.page) and 'name="password"' not in l4.page)
        l4.post({"code": mail_code(leaver_mail, t0)})
        c4 = l4.token()
        check("signed in as the former employee", c4.get("preferred_username") == f"sp8.leaver.{run}",
              c4.get("preferred_username"))
    finally:
        for uid in users:
            requests.delete(f"{KC}/admin/realms/{REALM}/users/{uid}", headers=h)
    print("PASSED" if not failures else f"FAILED: {failures}")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
