"""Tiko end-to-end API scenario against the running Docker Compose stack.

    python scripts/e2e/scenario.py

Two organizations A and B, an administrator each, one agent and one citizen. A is configured from
its administrator's API (the calls the admin screens make), the citizen enrols at A, books, checks
in twice, the agent serves the ticket, and the citizen's A data stays out of reach from B. E-mail goes
through the local SMTP server (Mailpit): notices, invitation, and a citizen's self-registration.
Identities are suffixed with a run id; the accounts are written to .env.e2e-accounts.json
(gitignored). Exit code 0 only when every check passed.
"""
from __future__ import annotations

import datetime as dt
import re
import urllib.parse
import secrets
import sys
import time
import uuid

from tiko import FRONTEND, Api, Checks, SseListener, ensure_identity, kcadm, login, mails_to, psql, register, save_accounts, env_value

# Africa/Casablanca is UTC+1 outside Ramadan (no tzdata on Windows Python by default)
ZONE = dt.timezone(dt.timedelta(hours=1))
RUN = time.strftime("%m%d%H%M") + secrets.token_hex(2)
PASSWORD = "E2e-" + secrets.token_urlsafe(12)
c = Checks()
anonymous = Api()


def signup(label: str, color_hint: str) -> dict:
    email = f"e2e-{label.lower()}-admin-{RUN}@example.test"
    status, created = anonymous.post("/api/platform/signup", {
        "organizationName": f"E2E {label} {RUN}", "type": "agency", "plan": "PRO",
        "adminName": f"Admin {label}", "email": email, "password": PASSWORD})
    c.check(f"signup {label} created", 201, status)
    sid, stoken = created["signupId"], created["signupToken"]
    hdr = {"X-Signup-Token": stoken}
    _, mails = anonymous.get(f"/api/platform/signup/{sid}/emails", headers=hdr)
    token = next((m["body"].split("token=")[1].split()[0] for m in (mails or []) if "token=" in m["body"]), None)
    c.check(f"signup {label}: verification e-mail in the simulated outbox", True, token is not None)
    c.check(f"signup {label}: e-mail verified", 200, anonymous.post("/api/platform/signup/verify", {"token": token})[0])
    status, checkout = anonymous.post(f"/api/platform/signup/{sid}/checkout", headers=hdr)
    session = checkout["redirectUrl"].split("session=")[1].split("&")[0]
    c.check(f"signup {label}: fake payment applied", "APPLIED",
            anonymous.post("/api/platform/payments/fake/complete", {"session": session})[1].get("outcome"))
    _, st = anonymous.get(f"/api/platform/signup/{sid}", headers=hdr)
    c.check(f"organization {label} ACTIVE", "ACTIVE", st["status"])
    return {"id": created["organizationId"], "email": email, "label": label}


def main() -> int:
    print(f"Tiko E2E scenario, run {RUN}")
    print("1. two organizations")
    A, B = signup("A", "#123456"), signup("B", "#654321")
    admin_a = Api(login(A["email"], PASSWORD))
    admin_b = Api(login(B["email"], PASSWORD))
    status, me = admin_a.get("/api/platform/me")
    c.check("admin A /me", 200, status)
    c.check("admin A role ORG_ADMIN", "ORG_ADMIN", (me or {}).get("user", {}).get("role"))
    accounts = {"run": RUN, "password": PASSWORD, "adminA": A["email"], "adminB": B["email"]}
    save_accounts(accounts)

    print("2. administrator A configures the organization")
    status, site = admin_a.post("/api/onboarding/workspace")
    c.check("onboarding: workspace provisioned through onboarding-service", 200, status)
    site_id = (site or {}).get("id")
    c.check("onboarding: same site on a repeated provisioning (idempotent)", site_id,
            admin_a.post("/api/onboarding/workspace")[1].get("id"))
    _, profile = admin_a.get("/api/platform/workspace")
    color, logo = "#7b2cbf", "https://example.test/logo-a.png"
    status, _ = admin_a.put("/api/platform/workspace", {**{k: profile[k] for k in (
        "contactEmail", "contactPhone", "address", "opensAt", "closesAt")},
        "name": f"Espace A {RUN}", "logoUrl": logo, "color": color})
    c.check("workspace: name, logo and color saved", 200, status)
    for step in (1, 2):
        admin_a.put("/api/platform/workspace/onboarding", {"step": step})
    # interrupted wizard: a fresh session (new token) resumes at the recorded step
    resumed = Api(login(A["email"], PASSWORD))
    c.check("onboarding: a new session resumes at step 2", 2, resumed.get("/api/platform/workspace/onboarding")[1].get("step"))
    c.check("onboarding: step 3 recorded", 3, resumed.put("/api/platform/workspace/onboarding", {"step": 3})[1].get("step"))

    status, service = admin_a.post("/api/platform/workspace/services", {
        "code": "E2E15", "name": "Prestation 15 min", "description": "E2E", "prefix": "E",
        "durationMinutes": 15, "appointmentEnabled": True, "walkInEnabled": True, "active": True, "queueCode": None})
    c.check("service of 15 minutes created", lambda s: s in (200, 201), status)
    sid = service["id"]
    counters = []
    for code in ("G1", "G2"):
        status, counter = admin_a.post("/api/platform/workspace/counters", {
            "code": code, "name": f"Guichet {code}", "active": True, "maintenance": False, "serviceIds": [sid]})
        c.check(f"counter {code} created with the service", lambda s: s in (200, 201), status)
        counters.append(counter["id"])
    status, service = admin_a.post(f"/api/platform/workspace/services/{sid}/queue")
    c.check("queue opened for the service", lambda s: s in (200, 201), status)
    queue_code = (service or {}).get("queueCode")
    c.check("the service has a public queue code", True, bool(queue_code))
    every_day = [{"dayOfWeek": d, "opensAt": "00:00", "closesAt": "23:59"} for d in range(1, 8)]
    c.check("site weekly hours saved", 200, admin_a.put(f"/api/site-hours/{site_id}", {"intervals": every_day})[0])
    c.check("service hours saved", lambda s: s in (200, 204),
            admin_a.put(f"/api/platform/workspace/resource-hours/services/{sid}", {"opensAt": "00:00", "closesAt": "23:59"})[0])

    agent_email = f"e2e-agent-{RUN}@example.test"
    ensure_identity(agent_email, PASSWORD, "Agent", "A")
    c.check("invitation sent", 204, admin_a.post("/api/platform/workspace/invitations", {
        "name": "Agent A", "email": agent_email, "role": "AGENT", "siteIds": [site_id]})[0])
    body = psql("platform", f"SELECT body FROM email_outbox WHERE recipient='{agent_email}' ORDER BY created_at DESC LIMIT 1")
    invite = body.split("token=")[1].split()[0] if "token=" in body else None
    c.check("invitation e-mail queued with a join link", True, invite is not None)
    c.check("the invitation opened with another signed-in account says so", (403, "INVITATION_OTHER_ACCOUNT"),
            (lambda r: (r[0], (r[1] or {}).get("code")))(admin_a.post("/api/platform/invitations/accept", {"token": invite})))
    agent = Api(login(agent_email, PASSWORD))
    status, accepted = agent.post("/api/platform/invitations/accept", {"token": invite})
    c.check("agent accepts the invitation", 200, status)
    c.check("invitation cannot be replayed", (403, "FORBIDDEN"),
            (lambda r: (r[0], (r[1] or {}).get("code")))(agent.post("/api/platform/invitations/accept", {"token": invite})))
    _, agents = admin_a.get("/api/platform/workspace/agents")
    agent_row = next((a for a in agents or [] if a["name"] == "Agent A"), None)
    c.check("agent listed for assignment", True, agent_row is not None)
    status, _ = admin_a.put(f"/api/platform/workspace/agents/{agent_row['id']}/assignments",
                            {"serviceIds": [sid], "counterIds": counters})
    c.check("agent assigned to the service and both counters", 200, status)

    print("3. reload: what really persisted")
    fresh = Api(login(A["email"], PASSWORD))
    _, ws = fresh.get("/api/platform/workspace")
    c.check("reload: color", color, ws.get("color"))
    c.check("reload: logo", logo, ws.get("logoUrl"))
    c.check("reload: name", f"Espace A {RUN}", ws.get("name"))
    _, services = fresh.get("/api/platform/workspace/services")
    row = next(s for s in services if s["id"] == sid)
    c.check("reload: duration 15", 15, row["durationMinutes"])
    c.check("reload: service hours", ("00:00", "23:59"), (str(row.get("opensAt"))[:5], str(row.get("closesAt"))[:5]))
    _, stored = fresh.get("/api/platform/workspace/counters")
    c.check("reload: two counters linked to the service", 2, sum(1 for x in stored if sid in x["serviceIds"]))
    _, agents = fresh.get("/api/platform/workspace/agents")
    row = next(a for a in agents if a["id"] == agent_row["id"])
    c.check("reload: agent assignments", (1, 2), (len(row["assignments"]["serviceIds"]), len(row["assignments"]["counterIds"])))
    c.check("reload: site hours", 7, len(fresh.get(f"/api/site-hours/{site_id}")[1] or []))
    _, public = anonymous.get(f"/api/public/organizations/{ws['tenantSlug']}")
    c.check("public page of A shows the new color and logo", (color, logo), ((public or {}).get("color"), (public or {}).get("logoUrl")))
    # left pending, for the browser test that opens it while signed in as A's administrator
    invited_email = f"e2e-invited-{RUN}@example.test"
    ensure_identity(invited_email, PASSWORD, "Invite", "A")
    c.check("a second invitation sent, left pending", 204, admin_a.post("/api/platform/workspace/invitations", {
        "name": "Invite A", "email": invited_email, "role": "AGENT", "siteIds": [site_id]})[0])
    body = psql("platform", f"SELECT body FROM email_outbox WHERE recipient='{invited_email}' ORDER BY created_at DESC LIMIT 1")
    pending_invite = body.split("token=")[1].split()[0] if "token=" in body else None
    # and one for an address that has no account yet (the person creates it from the invitation)
    unregistered_email = f"e2e-unregistered-{RUN}@example.test"
    c.check("an invitation to an address without account, left pending", 204, admin_a.post("/api/platform/workspace/invitations", {
        "name": "Nouvel agent A", "email": unregistered_email, "role": "AGENT", "siteIds": [site_id]})[0])
    body = psql("platform", f"SELECT body FROM email_outbox WHERE recipient='{unregistered_email}' ORDER BY created_at DESC LIMIT 1")
    unregistered_invite = body.split("token=")[1].split()[0] if "token=" in body else None
    accounts.update(agent=agent_email, queueCode=queue_code, organizationA=A["id"], organizationB=B["id"],
                    slugA=ws["tenantSlug"], invited=invited_email, pendingInvite=pending_invite,
                    unregistered=unregistered_email, unregisteredInvite=unregistered_invite)
    save_accounts(accounts)

    print("4. citizen at A: enrolment, booking, arrival")
    citizen_email = f"e2e-citizen-{RUN}@example.test"
    ensure_identity(citizen_email, PASSWORD, "Citoyen", "E2E")
    citizen = Api(login(citizen_email, PASSWORD))
    accounts.update(citizen=citizen_email)
    save_accounts(accounts)
    c.check("citizen at A before enrolment: 403", 403, citizen.get("/api/citizen/appointments", organization=A["id"])[0])
    c.check("citizen enrols at A", 204, citizen.post("/api/citizen/enrollment", organization=A["id"])[0])
    c.check("enrolment again is harmless", 204, citizen.post("/api/citizen/enrollment", organization=A["id"])[0])
    c.check("citizen at A after enrolment: 200", 200, citizen.get("/api/citizen/appointments", organization=A["id"])[0])
    c.check("still 403 at B", 403, citizen.get("/api/citizen/appointments", organization=B["id"])[0])

    today = dt.datetime.now(ZONE).date().isoformat()
    _, slots = anonymous.get(f"/api/public/appointments/queues/{queue_code}/slots?day={today}")
    available = (slots or {}).get("available") or []
    c.check("slots offered today", True, len(available) > 0)
    first = available[0]
    step = (dt.datetime.fromisoformat(available[1].replace("Z", "+00:00")) - dt.datetime.fromisoformat(first.replace("Z", "+00:00"))).seconds // 60 if len(available) > 1 else None
    c.check("slots follow the 15 minute duration", 15, step)
    as_citizen = Api(citizen.token, A["id"])
    status, booked = as_citizen.post(f"/api/citizen/appointments/queues/{queue_code}", {
        "startsAt": first, "name": "Citoyen E2E", "email": citizen_email, "reason": "E2E"})
    c.check("citizen books the first slot", 201, status)
    appointment = booked["id"]
    # arrival is accepted from 15 minutes before the appointment: late in the day the first free slot
    # can be further away (earlier runs took the nearer ones), so it is brought to now, like the
    # call expiry further down, instead of waiting
    starts = dt.datetime.fromisoformat(first.replace("Z", "+00:00"))
    if starts - dt.datetime.now(dt.timezone.utc) > dt.timedelta(minutes=10):
        psql(env_value("APPOINTMENTS_DB_NAME", "appointments"),
             f"UPDATE appointment SET starts_at = date_trunc('minute', now()) WHERE id = '{appointment}'")
    c.check("no ticket before the arrival", None, booked.get("ticketId"))
    c.check("no ticket in the citizen space before the arrival", 0, len(as_citizen.get("/api/citizen/tickets")[1] or []))
    _, arrival = admin_a.get("/api/platform/workspace/arrival-code")
    proof = (arrival or {}).get("proof")
    c.check("dynamic entrance QR available to the admin", True, bool(proof))
    c.check("check-in with a forged proof refused", lambda s: s in (400, 403, 409),
            as_citizen.post(f"/api/citizen/appointments/{appointment}/check-in", {"proof": "forged"})[0])

    import concurrent.futures
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        both = list(pool.map(lambda _: as_citizen.post(f"/api/citizen/appointments/{appointment}/check-in", {"proof": proof}), range(2)))
    c.check("two simultaneous check-ins both answer 200", [200, 200], [s for s, _ in both])
    tickets = {b.get("ticketId") for _, b in both}
    c.check("both check-ins return the same ticket", 1, len(tickets))
    ticket_id = tickets.pop()
    status, again = as_citizen.post(f"/api/citizen/appointments/{appointment}/check-in", {"proof": proof})
    c.check("a third check-in returns the same ticket", ticket_id, (again or {}).get("ticketId"))
    queue_db = env_value("QUEUE_DB_NAME", "tiko")
    c.check("exactly one ticket in Queue for this appointment", "1",
            psql(queue_db, f"SELECT count(*) FROM ticket WHERE appointment_id = '{appointment}'"))
    _, mine = as_citizen.get("/api/citizen/tickets")
    c.check("the citizen space shows the ticket", [ticket_id], [t["id"] for t in mine or []])
    _, followed = anonymous.get(f"/api/public/tickets/{ticket_id}")
    c.check("the citizen follows the ticket: waiting, with a position", ("WAITING", True),
            ((followed or {}).get("status"), (followed or {}).get("position") is not None))

    print("5. agent: desk, call, start, end, next assignment")
    walk_in = Api(citizen.token, A["id"]).post(f"/api/citizen/tickets/{queue_code}",
                                               {"name": "Sans RDV", "proof": proof, "requestId": str(uuid.uuid4())})
    c.check("a walk-in ticket joins the same queue", 200, walk_in[0])
    second = (walk_in[1] or {}).get("id")
    agent = Api(agent.token)
    citizen_live = SseListener(f"/api/public/live/tickets/{ticket_id}")
    c.check("citizen opens the live stream of the ticket (SSE)", 200, citizen_live.status)
    staff_live = SseListener("/api/live/organization", agent.token)
    c.check("agent opens the organization live stream (SSE)", 200, staff_live.status)
    initial = len(citizen_live.wait_for(1, 3))
    status, desk = agent.post("/api/queues/agent-desk", {"counterId": counters[0], "paused": False, "release": False})
    c.check("agent opens the desk on G1", 200, status)
    current = (desk or {}).get("current") or {}
    c.check("the appointment ticket is assigned to the desk", ticket_id, current.get("id"))
    _, waiting = anonymous.get(f"/api/public/tickets/{second}")
    c.check("with an agent at an open desk, the waiting ticket gets a wait estimate", True,
            isinstance((waiting or {}).get("estimatedWaitMinutes"), int))
    _, followed = anonymous.get(f"/api/public/tickets/{ticket_id}")
    c.check("the citizen sees the call and the counter", ("CALLED", True),
            ((followed or {}).get("status"), bool((followed or {}).get("counter"))))
    c.check("agent starts the service", 200, agent.post(f"/api/tickets/{ticket_id}/start")[0])
    c.check("citizen sees IN_SERVICE", "IN_SERVICE", anonymous.get(f"/api/public/tickets/{ticket_id}")[1].get("status"))
    c.check("agent ends the service", 200, agent.post(f"/api/tickets/{ticket_id}/served")[0])
    c.check("citizen sees SERVED", "SERVED", anonymous.get(f"/api/public/tickets/{ticket_id}")[1].get("status"))
    pushed = citizen_live.wait_for(initial + 3, 10)
    c.check("the citizen stream was pushed the call, start and end (RabbitMQ -> SSE)", True, len(pushed) - initial >= 3)
    c.check("the agent stream received changes", True, len(staff_live.wait_for(3, 5)) >= 3)
    citizen_live.close(); staff_live.close()
    status, desk = agent.post("/api/queues/agent-desk", {"counterId": counters[0], "paused": False, "release": False})
    c.check("the next ticket is assigned to the freed desk", second, ((desk or {}).get("current") or {}).get("id"))
    c.check("pausing with a called ticket is refused (409)", 409,
            agent.post("/api/queues/agent-desk", {"counterId": counters[0], "paused": True, "release": False})[0])
    agent.post(f"/api/tickets/{second}/start")
    c.check("agent ends the second service", 200, agent.post(f"/api/tickets/{second}/served")[0])
    status, desk = agent.post("/api/queues/agent-desk", {"counterId": counters[0], "paused": True, "release": False})
    c.check("agent pauses the free desk", (200, "PAUSED"), (status, (desk or {}).get("state")))
    third = as_citizen.post(f"/api/citizen/tickets/{queue_code}", {"name": "Pendant la pause", "proof": proof,
                                                                  "requestId": str(uuid.uuid4())})[1].get("id")
    _, desk = agent.post("/api/queues/agent-desk", {"counterId": counters[0], "paused": True, "release": False})
    c.check("no assignment while paused", None, (desk or {}).get("current"))
    c.check("no estimate while the only desk is paused", None,
            (anonymous.get(f"/api/public/tickets/{third}")[1] or {}).get("estimatedWaitMinutes"))
    _, desk = agent.post("/api/queues/agent-desk", {"counterId": counters[0], "paused": False, "release": False})
    c.check("resuming assigns the waiting ticket", third, ((desk or {}).get("current") or {}).get("id"))
    # an unanswered call expires (the delay is shortened here instead of waiting two minutes)
    psql(queue_db, f"UPDATE ticket SET call_expires_at = now() - interval '1 second' WHERE id = '{third}'")
    expired = None
    for _ in range(30):
        expired = psql(queue_db, f"SELECT status FROM ticket WHERE id = '{third}'")
        if expired != "CALLED":
            break
        time.sleep(1)
    c.check("an expired call is closed by the expiry job (no-show)", "NO_SHOW", expired)
    _, desk = agent.post("/api/queues/agent-desk", {"counterId": counters[0], "paused": False, "release": False})
    c.check("the desk is free again after the expiry", None, (desk or {}).get("current"))

    print("6. A stays out of reach from B")
    c.check("citizen enrols at B", 204, citizen.post("/api/citizen/enrollment", organization=B["id"])[0])
    as_b = Api(citizen.token, B["id"])
    _, at_b = as_b.get("/api/citizen/appointments")
    c.check("B lists none of A's appointments", [], [x["id"] for x in at_b or []])
    _, tickets_b = as_b.get("/api/citizen/tickets")
    c.check("B lists none of A's tickets", [], [x["id"] for x in tickets_b or []])
    c.check("A's appointment cannot be checked in from B", lambda s: s in (403, 404),
            as_b.post(f"/api/citizen/appointments/{appointment}/check-in", {"proof": proof})[0])
    c.check("A's appointment cannot be cancelled from B", lambda s: s in (403, 404),
            as_b.post(f"/api/citizen/appointments/{appointment}/cancel")[0])
    c.check("A's appointment slots are not readable from B", lambda s: s in (403, 404),
            as_b.get(f"/api/citizen/appointments/{appointment}/slots?day={today}")[0])
    c.check("A's queue cannot be booked as a citizen of B", lambda s: s in (403, 404),
            as_b.post(f"/api/citizen/appointments/queues/{queue_code}", {
                "startsAt": available[-1], "name": "x", "email": citizen_email, "reason": ""})[0])
    c.check("admin B cannot select organization A", 403, Api(admin_b.token, A["id"]).get("/api/platform/workspace/services")[0])
    _, b_services = admin_b.get("/api/platform/workspace/services")
    c.check("admin B sees none of A's services", [], [s["id"] for s in b_services or []])
    c.check("admin B cannot touch A's agent", lambda s: s in (403, 404),
            admin_b.put(f"/api/platform/workspace/agents/{agent_row['id']}/assignments", {"serviceIds": [], "counterIds": []})[0])
    c.check("the agent of A cannot act as a citizen of A without enrolling", 403,
            Api(agent.token, A["id"]).get("/api/citizen/appointments")[0])

    print("7. the organization's own address: services, sign-in and booking there, no directory")
    c.check("no public directory of the organizations", 404, anonymous.get("/api/public/organizations")[0])
    status, address = admin_a.get("/api/platform/workspace/address")
    c.check("A has a readable address", True, status == 200 and bool(re.fullmatch(r"[a-z0-9][a-z0-9-]{1,38}[a-z0-9]", address["handle"])))
    handle = f"e2e-{RUN}".lower()
    status, address = admin_a.put("/api/platform/workspace/address", {"handle": handle})
    c.check("admin A renames the address", (200, handle), (status, (address or {}).get("handle")))
    c.check("the address is <handle>.<tenant domain>", True, (address or {}).get("url", "").startswith(f"http://{handle}.localhost"))
    c.check("B cannot take A's address", (409, "HANDLE_TAKEN"),
            (lambda r: (r[0], (r[1] or {}).get("code")))(admin_b.put("/api/platform/workspace/address", {"handle": handle})))
    c.check("a reserved name is refused", 400, admin_b.put("/api/platform/workspace/address", {"handle": "www"})[0])
    origin = address["url"]
    host = urllib.parse.urlparse(origin).netloc
    at_a = Api(host=host)
    status, tenant = at_a.get("/api/public/tenant")
    c.check("the address resolves to A", (200, A["id"]), (status, (tenant or {}).get("tenantId")))
    c.check("an unknown address resolves to nothing", 404, Api(host=f"nobody-{RUN}.localhost:3000").get("/api/public/tenant")[0])
    c.check("A's address lists A's services", True, any(q["code"] == queue_code for q in at_a.get(f"/api/public/organizations/{ws['tenantSlug']}/queues")[1] or []))
    c.check("A's address does not serve B's page", 404, at_a.get(f"/api/public/organizations/org-{B['id']}")[0])

    # Keycloak follows PostgreSQL: the new address becomes a valid sign-in return within seconds
    deadline = time.time() + 60
    while time.time() < deadline and f"{origin}/auth/return" not in kcadm(
            "/opt/keycloak/bin/kcadm.sh get clients -r tiko -q clientId=frontend --fields redirectUris --config /tmp/e2e.config"):
        time.sleep(3)
    resident_email = f"e2e-resident-{RUN}@example.test"
    ensure_identity(resident_email, PASSWORD, "Usager", "Domaine")
    try:
        token = login(resident_email, PASSWORD, origin)
    except RuntimeError as refused:
        token = None
        print("   ", refused)
    c.check("the citizen signs in from the organization's address", True, token is not None)
    resident = Api(token, host=host)
    accounts.update(resident=resident_email, residentAddress=origin)
    save_accounts(accounts)
    _, refused = resident.get("/api/citizen/appointments")
    c.check("no booking before enrolling there", "ENROLLMENT_REQUIRED", (refused or {}).get("code"))
    c.check("the citizen enrols at the address (no organization to choose)", 204, resident.post("/api/citizen/enrollment")[0])
    c.check("another organization cannot be chosen on A's address", 403,
            resident.get("/api/citizen/appointments", organization=B["id"])[0])
    status, booked = resident.post(f"/api/citizen/appointments/queues/{queue_code}", {
        "startsAt": available[-1], "name": "Usager Domaine", "email": resident_email, "reason": "E2E domaine"})
    c.check("the citizen books at A from A's address", 201, status)
    c.check("the booking is in the citizen's space", True,
            any(x["id"] == (booked or {}).get("id") for x in resident.get("/api/citizen/appointments")[1] or []))
    admin_b = Api(login(B["email"], PASSWORD))  # access tokens last 5 minutes: a fresh one, so the refusal is about the address
    c.check("staff of B is refused on A's address", 403, Api(admin_b.token, host=host).get("/api/platform/workspace/services")[0])

    # role mirror: tenants/<handle>/CITIZEN holds the enrolled citizen
    found = ""
    deadline = time.time() + 60
    while time.time() < deadline:
        found = kcadm(
            "G=$(/opt/keycloak/bin/kcadm.sh get groups -r tiko -q search=tenants -q exact=true --fields id --format csv --noquotes --config /tmp/e2e.config | head -n1); "
            f"O=$(/opt/keycloak/bin/kcadm.sh get groups/$G/children -r tiko -q search={handle} -q exact=true --fields id --format csv --noquotes --config /tmp/e2e.config | head -n1); "
            "for R in $(/opt/keycloak/bin/kcadm.sh get groups/$O/children -r tiko --fields id --format csv --noquotes --config /tmp/e2e.config); do "
            "echo \"$(/opt/keycloak/bin/kcadm.sh get groups/$R -r tiko --fields name --format csv --noquotes --config /tmp/e2e.config):"
            "$(/opt/keycloak/bin/kcadm.sh get groups/$R/members -r tiko --fields email --format csv --noquotes --config /tmp/e2e.config | tr '\\n' ',')\"; done")
        if resident_email in found:
            break
        time.sleep(3)
    mirror = dict(line.split(":", 1) for line in found.splitlines() if ":" in line)
    c.check("Keycloak mirror: the enrolled citizen is in CITIZEN", True, resident_email in mirror.get("CITIZEN", ""))
    c.check("Keycloak mirror: the admin is in ORG_ADMIN", True, A["email"] in mirror.get("ORG_ADMIN", ""))
    c.check("Keycloak mirror: the agent is in AGENT", True, agent_email in mirror.get("AGENT", ""))

    print("8. e-mail through the SMTP server (Mailpit)")
    invitations = mails_to(agent_email)
    c.check("the invitation reached the SMTP server with its join link", True,
            any(invite and invite in m.get("Text", "") for m in invitations))
    c.check("the outbox records the SMTP acceptance", "t",
            psql("platform", f"SELECT bool_and(smtp_accepted_at IS NOT NULL) FROM email_outbox WHERE recipient='{agent_email}'"))
    notices = [m for m in mails_to(citizen_email) if m["Subject"] == "C'est votre tour"]
    c.check("the citizen was told it is their turn", True, bool(notices))
    c.check("the notice comes from the organization's name", f"Espace A {RUN}", notices[0]["From"]["Name"] if notices else None)
    c.check("no notice to the citizen names the provider", [], [m["Subject"] for m in mails_to(citizen_email, 0)
                                                              if "tiko" in (m["Subject"] + m["From"]["Name"]).lower()])
    newcomer = f"e2e-newcomer-{RUN}@example.test"
    joined = register(newcomer, PASSWORD, "Nouvel", "Usager", origin)
    c.check("self-registration form from the organization's address", True, joined["form"])
    c.check("Keycloak asks to confirm the e-mail", True, joined["verify_page"])
    c.check("the verification e-mail reached the SMTP server", True, joined["mail"] is not None)
    c.check("the password is chosen after the confirmation", True, joined["password_step"])
    c.check("the new citizen is signed in and back on the organization's address", True, joined["token"] is not None)
    c.check("the new citizen enrols at A from A's address", 204,
            Api(joined["token"], host=host).post("/api/citizen/enrollment")[0] if joined["token"] else None)
    elsewhere = register(f"e2e-elsewhere-{RUN}@example.test", PASSWORD, "Autre", "Navigateur", origin, other_browser=True)
    c.check("a verification link opened in another browser returns to the application, not to Keycloak",
            f"{FRONTEND}/auth/return", elsewhere["returned_to"])
    accounts.update(newcomer=newcomer)
    save_accounts(accounts)

    print("9. an organization that skipped the setup wizard (B, no site) adds a service")
    admin_b = Api(login(B["email"], PASSWORD))  # access tokens last 5 minutes; the browser refreshes them
    status, service_b = admin_b.post("/api/platform/workspace/services", {
        "code": "DEPOT", "name": f"Dépôt B {RUN}", "description": "", "prefix": "D", "durationMinutes": 15,
        "appointmentEnabled": True, "walkInEnabled": True, "active": True, "queueCode": None})
    c.check("B creates a service", 201, status)
    status, opened = admin_b.post(f"/api/platform/workspace/services/{(service_b or {}).get('id')}/queue")
    c.check("its queue opens, with B's first site created on the way", (200, True), (status, bool((opened or {}).get("queueCode"))))
    _, listed = anonymous.get(f"/api/public/organizations/org-{B['id']}/queues")
    shown = next((q for q in listed or [] if q.get("code") == (opened or {}).get("queueCode")), None)
    c.check("citizens see B's new service", True, shown is not None)
    c.check("it is open", True, bool(shown) and shown.get("open", shown.get("isOpen")) is not False)
    # left for the browser test (frontend/tests/admin-services-repair.spec.ts): a service saved
    # without a queue, as the screens did before the fix; the administrator's visit must open it
    unlinked = f"Récupération B {RUN}"
    status, _ = admin_b.post("/api/platform/workspace/services", {
        "code": "RECUP", "name": unlinked, "description": "", "prefix": "R", "durationMinutes": 15,
        "appointmentEnabled": True, "walkInEnabled": True, "active": True, "queueCode": None})
    c.check("a second service of B saved without a queue (for the browser test)", 201, status)
    accounts.update(organizationB=B["id"], unlinkedServiceB=unlinked)
    save_accounts(accounts)
    return c.summary()


if __name__ == "__main__":
    sys.exit(main())
