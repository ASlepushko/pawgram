"""Pawgram device approvals. Run behind the loopback-only nginx proxy."""
import html
import json
import os
import re
import sqlite3
import time
from contextlib import closing
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from urllib.parse import parse_qs

ORIGIN = "https://paw.pawsoft.ru"
PREFIX = "/telegram"
REQUEST_TTL = 7 * 86400
PHONE = re.compile(r"\+[1-9][0-9]{6,14}")
DIGEST = re.compile(r"[a-f0-9]{64}")


def connect(path):
    database = sqlite3.connect(path, timeout=3)
    database.row_factory = sqlite3.Row
    return database


def initialize(path):
    with closing(connect(path)) as db, db:
        db.execute("""CREATE TABLE IF NOT EXISTS requests (
            digest TEXT PRIMARY KEY, phone TEXT NOT NULL, created INTEGER NOT NULL,
            state TEXT NOT NULL CHECK(state IN ('pending', 'approved', 'revoked'))
        )""")
        db.execute("""CREATE TABLE IF NOT EXISTS allowed_phones (
            phone TEXT PRIMARY KEY, created INTEGER NOT NULL
        )""")
        owner = os.environ.get("PAWGRAM_ADMIN_PHONE")
        if owner and PHONE.fullmatch(owner):
            db.execute("INSERT OR IGNORE INTO allowed_phones VALUES (?,?)", (owner, int(time.time())))
        if not any(row["name"] == "label" for row in db.execute("PRAGMA table_info(requests)")):
            db.execute("ALTER TABLE requests ADD COLUMN label TEXT NOT NULL DEFAULT ''")


class EnrollmentHandler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        # The reverse proxy logs HTTP metadata. Never log enrollment payloads.
        pass

    def send_content(self, status, content, content_type):
        data = content.encode()
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'")
        self.end_headers()
        self.wfile.write(data)

    def json(self, status, state):
        self.send_content(status, json.dumps({"state": state}), "application/json")

    def read_body(self, mime):
        if self.headers.get_content_type() != mime:
            raise ValueError("Invalid content type")
        length = int(self.headers.get("Content-Length", "0"))
        if not 0 < length <= 512:
            raise ValueError("Invalid body length")
        return self.rfile.read(length).decode()

    def do_GET(self):
        if self.path != PREFIX + "/admin":
            return self.json(404, "not_found")
        with closing(connect(self.server.database)) as db:
            rows = db.execute("""SELECT digest, phone, created, state, label FROM requests
                WHERE state = 'approved' OR (state = 'pending' AND created >= ?)
                ORDER BY state DESC, created DESC LIMIT 300""", (int(time.time()) - REQUEST_TTL,)).fetchall()
        entries = []
        for row in rows:
            pending = row["state"] == "pending"
            choices = (("approve", "Одобрить"), ("revoke", "Отклонить")) if pending else (("revoke", "Отозвать"),)
            buttons = "".join(f'<button name="action" value="{action}">{label}</button>' for action, label in choices)
            date = time.strftime("%Y-%m-%d %H:%M UTC", time.gmtime(row["created"]))
            status = "Ожидает" if pending else "Одобрена"
            entries.append(f"""<tr><td>{html.escape(row["label"] or row["phone"])}</td><td>{date}</td><td>{status}</td><td>
                <form method="post" action="{PREFIX}/admin"><input type="hidden" name="digest" value="{html.escape(row["digest"])}">{buttons}</form>
                </td></tr>""")
        if not entries:
            entries.append('<tr><td colspan="4">Заявок пока нет</td></tr>')
        self.send_content(200, f"""<!doctype html><html lang="ru"><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1"><title>Заявки Pawgram</title>
            <style>body{{margin:2rem auto;padding:0 1rem;max-width:65rem;color:#fbf5ff;background:#120c1c;font:16px system-ui}}
            table{{border-collapse:collapse;width:100%}}td,th{{text-align:left;padding:.6rem;border-bottom:1px solid #473356}}
            button{{color:white;background:#7c17be;border:0;border-radius:.4rem;padding:.45rem;margin:.2rem;cursor:pointer}}
            @media(max-width:600px){{td,th{{padding:.3rem;font-size:.82rem}}}}</style>
            <h1>Заявки Pawgram</h1><table><thead><tr><th>Номер или устройство</th><th>Получена</th><th>Статус</th><th>Действие</th></tr></thead>
            <tbody>{''.join(entries)}</tbody></table></html>""", "text/html; charset=utf-8")

    def do_POST(self):
        try:
            if self.path == PREFIX + "/admin":
                return self.admin_action()
            if self.path == PREFIX + "/api/phones":
                return self.phone_admin()
            if self.path not in (PREFIX + "/api/enroll/request", PREFIX + "/api/enroll/status"):
                return self.json(404, "not_found")
            payload = json.loads(self.read_body("application/json"))
            if not isinstance(payload, dict) or not valid(payload.get("digest"), DIGEST):
                raise ValueError("Invalid digest")
            return self.public_action(payload)
        except (ValueError, UnicodeError):
            return self.json(400, "invalid")
        except sqlite3.Error:
            return self.json(503, "unavailable")

    def phone_admin(self):
        owner = os.environ.get("PAWGRAM_ADMIN_PHONE")
        if not owner or not self.headers.get("X-Pawgram-Admin") or self.headers.get("Origin"):
            return self.json(403, "forbidden")
        data = json.loads(self.read_body("application/json"))
        if not isinstance(data, dict):
            raise ValueError()
        phone, action = data.get("phone"), data.get("action")
        now = int(time.time())
        if action != "list" and not valid(phone, PHONE):
            raise ValueError()
        with closing(connect(self.server.database)) as db, db:
            if action == "allow":
                db.execute("INSERT OR IGNORE INTO allowed_phones VALUES (?,?)", (phone, now))
                db.execute("UPDATE requests SET state='approved' WHERE phone=? AND state='pending' AND created>=?",
                           (phone, now - REQUEST_TTL))
            elif action in ("remove", "reject"):
                if phone == owner:
                    return self.json(403, "forbidden")
                if action == "remove":
                    db.execute("DELETE FROM allowed_phones WHERE phone=?", (phone,))
                db.execute("""UPDATE requests SET state='revoked', phone='', label=''
                    WHERE phone=? AND (state='pending' OR ?='remove')""", (phone, action))
            elif action != "list":
                raise ValueError()
            rows = db.execute("""SELECT phone, MAX(allowed) AS allowed FROM (
                SELECT phone, 1 AS allowed FROM allowed_phones
                UNION ALL SELECT phone, 0 FROM requests WHERE state='pending' AND created>=?
            ) WHERE phone<>? GROUP BY phone ORDER BY allowed, phone""", (now - REQUEST_TTL, owner))
            numbers = [dict(phone=r["phone"], allowed=bool(r["allowed"])) for r in rows if PHONE.fullmatch(r["phone"])]
        self.send_content(200, json.dumps({"numbers": numbers}), "application/json")

    def admin_action(self):
        if self.headers.get("Origin") != ORIGIN:
            return self.json(403, "forbidden")
        form = parse_qs(self.read_body("application/x-www-form-urlencoded"))
        digest, action = (form.get(name, [""])[0] for name in ("digest", "action"))
        if not valid(digest, DIGEST) or action not in ("approve", "revoke"):
            raise ValueError("Invalid action")
        with closing(connect(self.server.database)) as db, db:
            if action == "approve":
                db.execute("""UPDATE requests SET state='approved' WHERE digest=? AND state='pending' AND created>=?""",
                           (digest, int(time.time()) - REQUEST_TTL))
            else:
                db.execute("UPDATE requests SET state='revoked', phone='', label='' WHERE digest=?", (digest,))
        self.send_response(303)
        self.send_header("Location", PREFIX + "/admin")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def public_action(self, payload):
        digest = payload["digest"]
        now = int(time.time())
        with closing(connect(self.server.database)) as db, db:
            row = db.execute("SELECT state, created, phone FROM requests WHERE digest=?", (digest,)).fetchone()
            if self.path.endswith("/request"):
                phone = payload.get("phone")
                if not valid(phone, PHONE):
                    raise ValueError("Invalid phone")
                if row and row["phone"] and row["phone"] != phone:
                    return self.json(409, "conflict")
                if db.execute("SELECT 1 FROM allowed_phones WHERE phone=?", (phone,)).fetchone():
                    if row is None:
                        db.execute("INSERT INTO requests (digest,phone,created,state) VALUES (?,?,?,'approved')",
                                   (digest, phone, now))
                        return self.json(200, "approved")
                    if row["state"] == "pending":
                        db.execute("UPDATE requests SET state='approved' WHERE digest=?", (digest,))
                        return self.json(200, "approved")
                if row is None:
                    db.execute("UPDATE requests SET state='revoked', phone='' WHERE state='pending' AND created<?", (now - REQUEST_TTL,))
                    count = db.execute("SELECT count(*) FROM requests WHERE state='pending'").fetchone()[0]
                    if count >= 200:
                        return self.json(429, "busy")
                    db.execute("INSERT INTO requests (digest, phone, created, state) VALUES (?, ?, ?, 'pending')", (digest, phone, now))
                    return self.json(200, "pending")
            state = "not_found" if row is None else row["state"]
            if state == "pending" and row["created"] < now - REQUEST_TTL:
                state = "expired"
            return self.json(200, state)


def valid(value, pattern):
    return isinstance(value, str) and pattern.fullmatch(value) is not None


if __name__ == "__main__":
    os.umask(0o077)
    database = Path(os.environ["PAWGRAM_ENROLLMENT_DB"])
    initialize(database)
    with HTTPServer(("127.0.0.1", 18445), EnrollmentHandler) as server:
        server.database = database
        server.serve_forever()
