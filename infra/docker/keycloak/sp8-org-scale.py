#!/usr/bin/env python3
"""
SP-8 Organizations scale check (ADR-0005: one Organization per tenant, target 500): in a throw-away realm `sp8-scale`
creates N Organizations as the provisioning adapter does (alias, synthetic domain, yhrm_tenant_id attribute), times
the creation, the attribute lookup the identity adapter does on every call (`q=yhrm_tenant_id:<id>&exact=true`),
paging the catalogue, and adding a member; then deletes the realm.

  python3 infra/docker/keycloak/sp8-org-scale.py [--count 500]
"""
import argparse
import statistics
import time
import uuid

import requests

KC = "http://localhost:8180"
REALM = "sp8-scale"


def admin():
    t = requests.post(f"{KC}/realms/master/protocol/openid-connect/token",
                      data={"client_id": "admin-cli", "username": "admin", "password": "admin_dev",
                            "grant_type": "password"}).json()["access_token"]
    return {"Authorization": "Bearer " + t}


def pct(values, p):
    s = sorted(values)
    return s[min(len(s) - 1, int(len(s) * p))] * 1000


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--count", type=int, default=500)
    n = ap.parse_args().count
    h = admin()
    base = f"{KC}/admin/realms/{REALM}"
    requests.delete(base, headers=h)
    requests.post(f"{KC}/admin/realms", headers=h,
                  json={"realm": REALM, "enabled": True, "organizationsEnabled": True}).raise_for_status()
    try:
        tenants, create = [], []
        started = time.time()
        for i in range(n):
            if i and i % 100 == 0:
                h = admin()                                  # admin tokens live 60 s
            t = str(uuid.uuid4())
            t0 = time.time()
            r = requests.post(f"{base}/organizations", headers=h, json={
                "name": f"Tenant {i:04d}", "alias": f"tenant-{i:04d}", "enabled": True,
                "domains": [{"name": f"tenant-{i:04d}.tenants.yourhrm.invalid", "verified": False}],
                "attributes": {"yhrm_tenant_id": [t]}})
            r.raise_for_status()
            create.append(time.time() - t0)
            tenants.append((t, r.headers["Location"].rsplit("/", 1)[1]))
        total = time.time() - started
        h = admin()
        lookup = []
        for t, org in tenants[:: max(1, n // 50)]:
            t0 = time.time()
            found = requests.get(f"{base}/organizations", headers=h,
                                 params={"q": f"yhrm_tenant_id:{t}", "exact": "true",
                                         "briefRepresentation": "false"}).json()
            lookup.append(time.time() - t0)
            assert len(found) == 1 and found[0]["id"] == org, found
        t0 = time.time()
        seen, first = 0, 0
        while True:
            page = requests.get(f"{base}/organizations", headers=h, params={"first": first, "max": 100}).json()
            seen += len(page)
            if len(page) < 100:
                break
            first += 100
        paging = time.time() - t0
        u = requests.post(f"{base}/users", headers=h, json={"username": "member", "enabled": True})
        uid = u.headers["Location"].rsplit("/", 1)[1]
        t0 = time.time()
        requests.post(f"{base}/organizations/{tenants[-1][1]}/members", headers=h, json=uid).raise_for_status()
        member = time.time() - t0
        print(f"organizations created : {n} in {total:.1f} s "
              f"(p50 {pct(create, .5):.0f} ms, p95 {pct(create, .95):.0f} ms, max {max(create) * 1000:.0f} ms)")
        print(f"lookup by attribute   : {len(lookup)} lookups, p50 {pct(lookup, .5):.0f} ms, "
              f"p95 {pct(lookup, .95):.0f} ms, mean {statistics.mean(lookup) * 1000:.0f} ms")
        print(f"catalogue paging      : {seen} organizations in {paging * 1000:.0f} ms (pages of 100)")
        print(f"add member            : {member * 1000:.0f} ms")
    finally:
        requests.delete(base, headers=admin())


if __name__ == "__main__":
    main()
