"""
Comprehensive End-to-End Test Suite for MAHAKAL Backend Server (backend/server.py).
Uses an in-memory SQLite database behind a PostgreSQL-compatible pool adapter
to simulate the exact string-typed row behavior of PgConnectionPool without
requiring live production Supabase credentials.
"""

import contextlib
import json
import os
import re
import sqlite3
import sys
import threading
import time
import urllib.error
import urllib.request
from http.server import ThreadingHTTPServer

ROOT_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
if ROOT_DIR not in sys.path:
    sys.path.insert(0, ROOT_DIR)

from backend import server as srv

with open(os.path.join(ROOT_DIR, "backend", "migrations", "V1__Initial_Schema.sql"), "r") as f:
    V1_SQL = f.read()
with open(os.path.join(ROOT_DIR, "backend", "migrations", "V3__Game_Api_Link_And_Hardening.sql"), "r") as f:
    V3_SQL = f.read()


def pg_to_sqlite_ddl(sql_text):
    lines = []
    for line in sql_text.splitlines():
        if "CREATE EXTENSION" in line:
            continue
        line = line.replace("DOUBLE PRECISION", "REAL")
        lines.append(line)
    return "\n".join(lines)


def pg_to_sqlite_query(sql):
    # Strip PostgreSQL FOR UPDATE row locks for SQLite simulation
    s = re.sub(r"\s+FOR\s+UPDATE\b", "", sql, flags=re.IGNORECASE)
    # Translate boolean literals and UPPER compatibility
    s = re.sub(r"\bTRUE\b", "1", s)
    s = re.sub(r"\bFALSE\b", "0", s)
    # Translate Postgres ALTER TABLE ADD COLUMN IF NOT EXISTS -> ignore if already handled
    return s


class SqliteMockPool:
    """Mimics PgConnectionPool by returning all non-NULL values as strings (exact wire-protocol behavior)."""

    def __init__(self):
        self.conn = sqlite3.connect(":memory:", check_same_thread=False)
        self.conn.isolation_level = None  # manual transaction control
        self._lock = threading.RLock()
        self.conn.executescript(pg_to_sqlite_ddl(V1_SQL))
        # Apply V3 api_link column manually for SQLite
        self.conn.execute("ALTER TABLE games ADD COLUMN api_link TEXT NOT NULL DEFAULT '';")
        self.conn.execute("CREATE INDEX IF NOT EXISTS idx_games_status_deadline ON games(status, entry_deadline);")

    def _run(self, sql):
        q = pg_to_sqlite_query(sql)
        cur = self.conn.execute(q)
        if cur.description:
            cols = [d[0] for d in cur.description]
            rows = []
            for r in cur.fetchall():
                rows.append({
                    cols[i]: (None if r[i] is None else str(r[i]))
                    for i in range(len(cols))
                })
            return rows
        return []

    def execute(self, sql):
        if "ALTER TABLE games ADD COLUMN IF NOT EXISTS" in sql:
            return []
        with self._lock:
            return self._run(sql)

    @contextlib.contextmanager
    def transaction(self):
        with self._lock:
            self.conn.execute("BEGIN IMMEDIATE;")
            try:
                yield _SqliteTxConn(self)
                self.conn.execute("COMMIT;")
            except Exception:
                try:
                    self.conn.execute("ROLLBACK;")
                except Exception:
                    pass
                raise

    def close(self):
        self.conn.close()


class _SqliteTxConn:
    def __init__(self, pool):
        self.pool = pool

    def execute(self, sql):
        return self.pool._run(sql)


def start_test_server():
    pool = SqliteMockPool()
    srv.pg_pool = pool
    srv._has_api_link_col = True
    os.environ["BOOTSTRAP_ADMIN_PASSWORD"] = "AdminStrongPass@2026"
    srv.bootstrap_initial_accounts(pool)
    httpd = ThreadingHTTPServer(("127.0.0.1", 0), srv.MahakalApiHandler)
    port = httpd.server_address[1]
    t = threading.Thread(target=httpd.serve_forever, daemon=True)
    t.start()
    return httpd, port, pool


def http_req(base, path, method="GET", data=None, raw_body=None, token=None, idem_key=None):
    url = f"{base}{path}"
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if idem_key:
        headers["Idempotency-Key"] = idem_key
    body = raw_body if raw_body is not None else (json.dumps(data).encode("utf-8") if data is not None else None)
    req = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read().decode("utf-8"))


def run_all():
    httpd, port, pool = start_test_server()
    base = f"http://127.0.0.1:{port}"
    try:
        print("1. Health, Readiness & malformed JSON")
        s, body = http_req(base, "/health")
        assert s == 200 and body["status"] == "OK", body
        s, body = http_req(base, "/readiness")
        assert s == 200 and body["ready"] is True, body
        s, body = http_req(base, "/v1/auth/login", method="POST", raw_body=b"{not-json")
        assert s == 400 and body["errorCode"] == "INVALID_JSON", body
        s, body = http_req(base, "/v1/auth/me")
        assert s == 401 and body["errorCode"] == "UNAUTHORIZED", body

        print("2. Admin login, mustChangePassword, numeric types, and SQL injection resistance")
        s, sqli = http_req(base, "/v1/auth/login", method="POST", data={"loginId": "admin' OR '1'='1", "password": "wrong"})
        assert s == 401 and sqli["errorCode"] == "INVALID_CREDENTIALS", sqli
        s, login = http_req(base, "/v1/auth/login", method="POST", data={"loginId": "admin", "password": "AdminStrongPass@2026"})
        assert s == 200 and login["data"]["user"]["mustChangePassword"] is True, login
        admin_tok = login["data"]["accessToken"]
        admin_ref = login["data"]["refreshToken"]
        admin_id = login["data"]["user"]["id"]
        assert isinstance(login["data"]["expiresIn"], int)

        s, w = http_req(base, "/v1/wallets/me", token=admin_tok)
        assert s == 200 and isinstance(w["data"]["balance"], int) and w["data"]["balance"] == 1_000_000, w

        print("3. Refresh token rotation & reuse detection")
        s, ref1 = http_req(base, "/v1/auth/refresh", method="POST", data={"refreshToken": admin_ref})
        assert s == 200, ref1
        new_tok = ref1["data"]["accessToken"]
        new_ref = ref1["data"]["refreshToken"]
        assert new_tok != admin_tok and new_ref != admin_ref
        # Old access token must be invalid now
        s, _ = http_req(base, "/v1/auth/me", token=admin_tok)
        assert s == 401
        # New access token works
        s, me = http_req(base, "/v1/auth/me", token=new_tok)
        assert s == 200 and me["data"]["role"] == "ADMIN", me
        # Replaying old refresh token triggers TOKEN_REUSE_DETECTED and revokes ALL sessions
        s, reuse = http_req(base, "/v1/auth/refresh", method="POST", data={"refreshToken": admin_ref})
        assert s == 401 and reuse["errorCode"] == "TOKEN_REUSE_DETECTED", reuse
        s, _ = http_req(base, "/v1/auth/me", token=new_tok)
        assert s == 401

        print("4. Re-login and change password clears mustChangePassword")
        s, login = http_req(base, "/v1/auth/login", method="POST", data={"loginId": "admin", "password": "AdminStrongPass@2026"})
        assert s == 200
        admin_tok = login["data"]["accessToken"]
        s, cp = http_req(base, "/v1/auth/change-password", method="POST", token=admin_tok, data={
            "currentPassword": "AdminStrongPass@2026",
            "newPassword": "NewAdminPassword@2026",
        })
        assert s == 200, cp
        s, me = http_req(base, "/v1/auth/me", token=admin_tok)
        assert s == 200 and me["data"]["mustChangePassword"] is False, me

        print("5. Brute-force lockout on repeated failed logins")
        for i in range(5):
            s, r = http_req(base, "/v1/auth/login", method="POST", data={"loginId": "ghost_user", "password": "bad"})
            assert s == 401
        s, locked = http_req(base, "/v1/auth/login", method="POST", data={"loginId": "ghost_user", "password": "bad"})
        assert s == 429 and locked["errorCode"] == "RATE_LIMIT_EXCEEDED", locked

        print("6. Admin creates 2 agents & RBAC rejects non-admins")
        s, a1 = http_req(base, "/v1/admin/agents", method="POST", token=admin_tok, data={
            "loginId": "agent1", "fullName": "Agent One", "password": "AgentPassword@1"
        })
        assert s == 201 and a1["data"]["balance"] == 0, a1
        a1_id = a1["data"]["agentId"]
        s, a2 = http_req(base, "/v1/admin/agents", method="POST", token=admin_tok, data={
            "loginId": "agent2", "fullName": "Agent Two", "password": "AgentPassword@2"
        })
        assert s == 201, a2
        a2_id = a2["data"]["agentId"]

        # Admin transfers coins to Agent 1 with idempotency
        s, tx1 = http_req(base, "/v1/wallets/transfer", method="POST", token=admin_tok, idem_key="idem-a1-1", data={
            "destinationAccountId": a1_id, "amount": 50000, "reason": "Float allocation"
        })
        assert s == 200 and tx1["data"]["balanceAfterSource"] == 950000 and tx1["data"]["balanceAfterDestination"] == 50000, tx1
        # Replay idempotency key does NOT double-spend
        s, tx1r = http_req(base, "/v1/wallets/transfer", method="POST", token=admin_tok, idem_key="idem-a1-1", data={
            "destinationAccountId": a1_id, "amount": 50000, "reason": "Duplicate"
        })
        assert s == 200 and tx1r["data"]["transactionId"] == tx1["data"]["transactionId"], tx1r

        # Check notification role is AGENT (not hardcoded USER)
        s, a1_login = http_req(base, "/v1/auth/login", method="POST", data={"loginId": "agent1", "password": "AgentPassword@1"})
        assert s == 200
        a1_tok = a1_login["data"]["accessToken"]
        s, a1_notifs = http_req(base, "/v1/notifications", token=a1_tok)
        assert s == 200 and len(a1_notifs["data"]) == 1 and a1_notifs["data"][0]["recipient_role"] == "AGENT", a1_notifs
        assert "50000" in a1_notifs["data"][0]["body"]

        # Agent marks notification read
        s, _ = http_req(base, "/v1/notifications/mark-read", method="POST", token=a1_tok, data={"notificationId": a1_notifs["data"][0]["notification_id"]})
        assert s == 200
        s, a1_notifs2 = http_req(base, "/v1/notifications", token=a1_tok)
        assert a1_notifs2["data"][0]["status"] == "READ"

        # Agent cannot access admin endpoints
        s, _ = http_req(base, "/v1/admin/agents", token=a1_tok)
        assert s == 403
        s, _ = http_req(base, "/v1/admin/analytics", token=a1_tok)
        assert s == 403

        print("7. Agent creates users & strict tenant isolation")
        s, u1 = http_req(base, "/v1/agent/users", method="POST", token=a1_tok, data={
            "loginId": "player1", "fullName": "Player One", "password": "PlayerPassword@1"
        })
        assert s == 201 and u1["data"]["parentId"] == a1_id, u1
        u1_id = u1["data"]["userId"]

        s, a2_login = http_req(base, "/v1/auth/login", method="POST", data={"loginId": "agent2", "password": "AgentPassword@2"})
        a2_tok = a2_login["data"]["accessToken"]
        s, u2 = http_req(base, "/v1/agent/users", method="POST", token=a2_tok, data={
            "loginId": "player2", "fullName": "Player Two", "password": "PlayerPassword@2"
        })
        assert s == 201 and u2["data"]["parentId"] == a2_id, u2
        u2_id = u2["data"]["userId"]

        # Cross-tenant transfer and deduction MUST be blocked (403)
        s, cross_t = http_req(base, "/v1/wallets/transfer", method="POST", token=a1_tok, idem_key="cross-1", data={
            "destinationAccountId": u2_id, "amount": 100, "reason": "Attack"
        })
        assert s == 403, cross_t
        s, cross_d = http_req(base, "/v1/wallets/deduct", method="POST", token=a1_tok, idem_key="cross-2", data={
            "targetAccountId": u2_id, "amount": 100, "reason": "Attack"
        })
        assert s == 403, cross_d

        # Agent 1 funds Player 1 and deducts a portion
        s, _ = http_req(base, "/v1/wallets/transfer", method="POST", token=a1_tok, idem_key="a1-u1-1", data={
            "destinationAccountId": u1_id, "amount": 10000, "reason": "Initial stake"
        })
        assert s == 200
        s, ded = http_req(base, "/v1/wallets/deduct", method="POST", token=a1_tok, idem_key="a1-u1-ded", data={
            "targetAccountId": u1_id, "amount": 2000, "reason": "Adjustment"
        })
        assert s == 200 and ded["data"]["balanceAfterSource"] == 8000 and ded["data"]["balanceAfterDestination"] == 42000, ded

        # Admin also funds Player 2
        s, _ = http_req(base, "/v1/wallets/transfer", method="POST", token=admin_tok, idem_key="adm-u2-1", data={
            "destinationAccountId": u2_id, "amount": 5000, "reason": "Bonus"
        })
        assert s == 200

        # Enriched transactions return owner IDs and names as strings & numeric ints
        s, tx_list = http_req(base, "/v1/wallets/transactions", token=admin_tok)
        assert s == 200 and len(tx_list["data"]) >= 4, tx_list
        assert all(isinstance(t["amount"], int) for t in tx_list["data"])
        assert any(t["destination_owner_id"] == u1_id and t["source_owner_id"] == a1_id for t in tx_list["data"]), tx_list

        print("8. Game creation with custom limits, multiplier, options & apiLink")
        s, g_res = http_req(base, "/v1/admin/games/create", method="POST", token=admin_tok, data={
            "title": "Kalyan Starline",
            "gameType": "COLOR_WHEEL",
            "minCoins": 100,
            "maxCoins": 5000,
            "rewardMultiplier": 3.0,
            "apiLink": "https://stream.mahakal.example/live",
        })
        assert s == 201, g_res
        gid = g_res["data"]["gameId"]
        assert g_res["data"]["status"] == "OPEN"
        assert g_res["data"]["minCoins"] == 100
        assert g_res["data"]["maxCoins"] == 5000
        assert g_res["data"]["rewardMultiplier"] == 3.0
        assert len(g_res["data"]["options"]) == 3
        opt_codes = {o["option_code"] for o in g_res["data"]["options"]}
        assert opt_codes == {"RED", "GREEN", "BLUE"}, opt_codes

        # Edit game & config-api preserves description separately from api_link
        s, _ = http_req(base, "/v1/admin/games/config-api", method="POST", token=admin_tok, data={
            "gameId": gid, "apiLink": "https://api.mahakal.example/v2/feed"
        })
        assert s == 200
        s, games = http_req(base, "/v1/games", token=admin_tok)
        target_g = [g for g in games["data"] if g["game_id"] == gid][0]
        assert target_g["api_link"] == "https://api.mahakal.example/v2/feed"
        assert target_g["description"] != "https://api.mahakal.example/v2/feed"
        assert isinstance(target_g["min_coins"], int) and isinstance(target_g["reward_multiplier"], float)
        red_opt_id = [o["option_id"] for o in target_g["options"] if o["option_code"] == "RED"][0]

        print("9. Players enter OPEN game by optionCode AND optionId")
        u1_tok = http_req(base, "/v1/auth/login", method="POST", data={"loginId": "player1", "password": "PlayerPassword@1"})[1]["data"]["accessToken"]
        u2_tok = http_req(base, "/v1/auth/login", method="POST", data={"loginId": "player2", "password": "PlayerPassword@2"})[1]["data"]["accessToken"]

        # Below minCoins rejected
        s, low = http_req(base, "/v1/games/enter", method="POST", token=u1_tok, idem_key="ent-low", data={
            "gameId": gid, "optionCode": "RED", "amount": 50
        })
        assert s == 422 and low["errorCode"] == "INVALID_COIN_AMOUNT", low

        # Invalid option rejected
        s, bad_opt = http_req(base, "/v1/games/enter", method="POST", token=u1_tok, idem_key="ent-bad", data={
            "gameId": gid, "optionCode": "PURPLE", "amount": 500
        })
        assert s == 422 and bad_opt["errorCode"] == "INVALID_GAME_OPTION", bad_opt

        # Player 1 enters via optionCode ("RED")
        s, e1 = http_req(base, "/v1/games/enter", method="POST", token=u1_tok, idem_key="ent-u1-1", data={
            "gameId": gid, "optionCode": "RED", "amount": 1000
        })
        assert s == 200 and e1["data"]["balanceAfter"] == 7000 and e1["data"]["potentialPayout"] == 3000, e1

        # Player 2 enters via optionId (for BLUE)
        blue_opt_id = [o["option_id"] for o in target_g["options"] if o["option_code"] == "BLUE"][0]
        s, e2 = http_req(base, "/v1/games/enter", method="POST", token=u2_tok, idem_key="ent-u2-1", data={
            "gameId": gid, "optionId": blue_opt_id, "amount": 500
        })
        assert s == 200 and e2["data"]["balanceAfter"] == 4500, e2

        # Replay idempotency key does NOT deduct again
        s, e1r = http_req(base, "/v1/games/enter", method="POST", token=u1_tok, idem_key="ent-u1-1", data={
            "gameId": gid, "optionCode": "RED", "amount": 1000
        })
        assert s == 200 and e1r["data"]["entry_id"] == e1["data"]["entryId"], e1r

        print("10. Finalize game using optionCode & verify idempotent payout + notifications")
        s, fin = http_req(base, "/v1/admin/games/finalize-result", method="POST", token=admin_tok, data={
            "gameId": gid, "winningOptionCode": "RED"
        })
        assert s == 200 and fin["data"]["winnersCount"] == 1 and fin["data"]["losersCount"] == 1 and fin["data"]["totalRewardPaid"] == 3000, fin

        # Duplicate finalization returns alreadyFinalized without double payout
        s, fin2 = http_req(base, "/v1/admin/games/finalize-result", method="POST", token=admin_tok, data={
            "gameId": gid, "winningOptionId": red_opt_id
        })
        assert s == 200 and fin2["data"].get("alreadyFinalized") is True, fin2

        # Verify balances: u1 = 7000 + 3000 = 10000; u2 = 4500
        assert http_req(base, "/v1/wallets/me", token=u1_tok)[1]["data"]["balance"] == 10000
        assert http_req(base, "/v1/wallets/me", token=u2_tok)[1]["data"]["balance"] == 4500

        # Verify my-entries enriched with game_title and option_code
        s, u1_entries = http_req(base, "/v1/games/my-entries", token=u1_tok)
        assert s == 200 and u1_entries["data"][0]["status"] == "WON" and u1_entries["data"][0]["reward_amount"] == 3000
        assert u1_entries["data"][0]["game_title"] == "Kalyan Starline"
        assert u1_entries["data"][0]["option_code"] == "RED"

        # Verify winner received notification
        s, u1_notifs = http_req(base, "/v1/notifications", token=u1_tok)
        assert any(n["type"] == "GAME_WIN" for n in u1_notifs["data"]), u1_notifs

        print("11. Game cancel automatically refunds confirmed entries")
        s, g2 = http_req(base, "/v1/admin/games/create", method="POST", token=admin_tok, data={
            "title": "Dice Test", "gameType": "LUCKY_DICE", "minCoins": 100, "maxCoins": 1000, "rewardMultiplier": 5.0
        })
        gid2 = g2["data"]["gameId"]
        s, _ = http_req(base, "/v1/games/enter", method="POST", token=u1_tok, idem_key="ent-refund-1", data={
            "gameId": gid2, "optionCode": "4", "amount": 500
        })
        assert s == 200
        assert http_req(base, "/v1/wallets/me", token=u1_tok)[1]["data"]["balance"] == 9500
        s, can = http_req(base, "/v1/admin/games/cancel", method="POST", token=admin_tok, data={"gameId": gid2, "reason": "Feed offline"})
        assert s == 200 and can["data"]["refundedCount"] == 1, can
        assert http_req(base, "/v1/wallets/me", token=u1_tok)[1]["data"]["balance"] == 10000

        print("12. Admin Analytics, Reconciliation, Audit Logs & Security Dashboard")
        s, analytics = http_req(base, "/v1/admin/analytics", token=admin_tok)
        assert s == 200 and analytics["data"]["totalGames"] == 2 and analytics["data"]["totalEntries"] == 3, analytics
        assert analytics["data"]["totalStakedCoins"] == 2000 and analytics["data"]["totalRewardsPaid"] == 3500, analytics

        s, rec = http_req(base, "/v1/admin/reports/reconciliation", token=admin_tok)
        assert s == 200 and rec["data"]["status"] == "BALANCED_HEALTHY" and rec["data"]["negativeBalanceWallets"] == 0, rec
        assert rec["data"]["adminBalance"] == 945000 and rec["data"]["agentBalance"] == 42000 and rec["data"]["userBalance"] == 14500, rec

        s, logs = http_req(base, "/v1/admin/audit-logs", token=admin_tok)
        assert s == 200 and len(logs["data"]) > 5 and all("id" in l and isinstance(l["created_at"], int) for l in logs["data"]), logs
        s, logs_alias = http_req(base, "/v1/audit/logs", token=admin_tok)
        assert s == 200 and len(logs_alias["data"]) == len(logs["data"])

        s, sec = http_req(base, "/v1/admin/security/dashboard", token=admin_tok)
        assert s == 200 and isinstance(sec["data"]["activeSessionsCount"], int) and len(sec["data"]["recentEvents"]) >= 2, sec

        print("13. Account suspension revokes active sessions immediately")
        s, _ = http_req(base, "/v1/admin/accounts/status", method="POST", token=admin_tok, data={
            "accountId": admin_id, "status": "DISABLED"
        })
        assert s == 422  # Admin cannot disable self
        s, _ = http_req(base, "/v1/admin/accounts/status", method="POST", token=admin_tok, data={
            "accountId": u2_id, "status": "SUSPENDED"
        })
        assert s == 200
        s, _ = http_req(base, "/v1/auth/me", token=u2_tok)
        assert s == 401

        print("14. Static Web Control Console & path-traversal protection")
        import http.client
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
        try:
            conn.request("GET", "/")
            r = conn.getresponse()
            body = r.read().decode("utf-8")
            assert r.status == 200 and "MAHAKAL" in body
            assert r.getheader("X-Frame-Options") == "DENY"
            assert "default-src 'self'" in (r.getheader("Content-Security-Policy") or "")
            assert r.getheader("X-Content-Type-Options") == "nosniff"

            conn.request("GET", "/static/app.js")
            r = conn.getresponse()
            js_body = r.read().decode("utf-8")
            assert r.status == 200 and "javascript" in (r.getheader("Content-Type") or "") and len(js_body) > 500

            conn.request("GET", "/static/styles.css")
            r = conn.getresponse()
            assert r.status == 200 and "text/css" in (r.getheader("Content-Type") or "")
            r.read()

            conn.request("GET", "/static/../server.py")
            r = conn.getresponse()
            assert r.status == 404, f"Path traversal should be 404, got {r.status}"
            r.read()

            conn.request("GET", "/static/%2e%2e/server.py")
            r = conn.getresponse()
            assert r.status == 404, f"Encoded path traversal should be 404, got {r.status}"
            r.read()
        finally:
            conn.close()

        print("15. Admin game entries endpoint & RBAC enforcement")
        s, g_entries = http_req(base, f"/v1/admin/games/entries?gameId={gid}", token=admin_tok)
        assert s == 200 and len(g_entries["data"]) == 2, g_entries
        assert all("user_login_id" in e and "option_code" in e and "game_title" in e for e in g_entries["data"]), g_entries
        s, denied = http_req(base, f"/v1/admin/games/entries?gameId={gid}", token=a1_tok)
        assert s == 403, denied

        print("16. Admin password reset revokes sessions & enforces mustChangePassword")
        s, self_rst = http_req(base, "/v1/admin/accounts/reset-password", method="POST", token=admin_tok, data={
            "accountId": admin_id, "newPassword": "NewAdminPassword@99"
        })
        assert s == 422, self_rst
        s, denied_rst = http_req(base, "/v1/admin/accounts/reset-password", method="POST", token=u1_tok, data={
            "accountId": a1_id, "newPassword": "HackedPassword@99"
        })
        assert s == 403, denied_rst
        s, rst = http_req(base, "/v1/admin/accounts/reset-password", method="POST", token=admin_tok, data={
            "accountId": u1_id, "newPassword": "TempResetPassword@1"
        })
        assert s == 200 and rst["data"]["mustChangePassword"] is True, rst
        assert http_req(base, "/v1/auth/me", token=u1_tok)[0] == 401
        s, u1_relogin = http_req(base, "/v1/auth/login", method="POST", data={
            "loginId": "player1", "password": "TempResetPassword@1"
        })
        assert s == 200 and u1_relogin["data"]["user"]["mustChangePassword"] is True, u1_relogin
        u1_tok = u1_relogin["data"]["accessToken"]

        print("17. Agent tenant-isolated user status & password reset")
        # Agent 1 CANNOT manage Player 2 (owned by Agent 2)
        s, xt_st = http_req(base, "/v1/agent/users/status", method="POST", token=a1_tok, data={
            "userId": u2_id, "status": "ACTIVE"
        })
        assert s == 403, xt_st
        s, xt_pw = http_req(base, "/v1/agent/users/reset-password", method="POST", token=a1_tok, data={
            "userId": u2_id, "newPassword": "CrossTenantReset@1"
        })
        assert s == 403, xt_pw

        # Agent 1 CAN disable/enable & reset password for Player 1
        s, ag_dis = http_req(base, "/v1/agent/users/status", method="POST", token=a1_tok, data={
            "userId": u1_id, "status": "DISABLED"
        })
        assert s == 200 and ag_dis["data"]["status"] == "DISABLED", ag_dis
        assert http_req(base, "/v1/auth/me", token=u1_tok)[0] == 401

        s, ag_en = http_req(base, "/v1/agent/users/status", method="POST", token=a1_tok, data={
            "userId": u1_id, "status": "ACTIVE"
        })
        assert s == 200 and ag_en["data"]["status"] == "ACTIVE", ag_en

        s, ag_pw = http_req(base, "/v1/agent/users/reset-password", method="POST", token=a1_tok, data={
            "userId": u1_id, "newPassword": "AgentIssuedPass@1"
        })
        assert s == 200 and ag_pw["data"]["mustChangePassword"] is True, ag_pw
        s, u1_after = http_req(base, "/v1/auth/login", method="POST", data={
            "loginId": "player1", "password": "AgentIssuedPass@1"
        })
        assert s == 200 and u1_after["data"]["user"]["mustChangePassword"] is True, u1_after

        # Verify TENANT_ISOLATION_VIOLATION logged in security_events
        sec_after = http_req(base, "/v1/admin/security/dashboard", token=admin_tok)[1]["data"]
        assert any(ev.get("event_type") == "TENANT_ISOLATION_VIOLATION" for ev in sec_after["recentEvents"]), sec_after

        print("18. CORS allowlist & PgConnectionPool dead-socket liveness check")
        old_cors = os.environ.get("CORS_ALLOWED_ORIGINS")
        os.environ["CORS_ALLOWED_ORIGINS"] = "https://console.mahakal.example,https://admin.mahakal.example"
        try:
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
            try:
                conn.request("OPTIONS", "/health", headers={"Origin": "https://admin.mahakal.example"})
                r = conn.getresponse()
                assert r.status == 200
                assert r.getheader("Access-Control-Allow-Origin") == "https://admin.mahakal.example"
                r.read()

                conn.request("OPTIONS", "/health", headers={"Origin": "https://evil.example"})
                r = conn.getresponse()
                assert r.getheader("Access-Control-Allow-Origin") == "https://console.mahakal.example"
                r.read()
            finally:
                conn.close()
        finally:
            if old_cors is None:
                os.environ.pop("CORS_ALLOWED_ORIGINS", None)
            else:
                os.environ["CORS_ALLOWED_ORIGINS"] = old_cors

        class _DeadSocket:
            def __init__(self):
                self.closed = False
            def gettimeout(self):
                return 5.0
            def settimeout(self, t):
                pass
            def sendall(self, data):
                raise BrokenPipeError("simulated disconnect")
            def close(self):
                self.closed = True

        dummy_pool = srv.PgConnectionPool.__new__(srv.PgConnectionPool)
        dead = _DeadSocket()
        assert dummy_pool._is_socket_alive(dead) is False and dead.closed is True

        print("19. Case-insensitive login, URL-encoded DB URL, treasury mint, game bounds & expired reopen")
        # URL-encoded DATABASE_URL decoding
        test_pool = srv.PgConnectionPool("  postgresql://user%40proj:p%40ss%23word%21@db.example.com:6543/my%2Ddb?sslmode=require  ")
        assert test_pool.user == "user@proj" and test_pool.pwd == "p@ss#word!" and test_pool.dbname == "my-db" and test_pool.port == 6543

        # Case-insensitive login ("Admin" matches "admin") + duplicate collision check
        s, cap_login = http_req(base, "/v1/auth/login", method="POST", data={
            "loginId": "Admin", "password": "NewAdminPassword@2026"
        })
        assert s == 200 and cap_login["data"]["user"]["loginId"] == "admin", cap_login
        admin_tok = cap_login["data"]["accessToken"]
        s, dup_ag = http_req(base, "/v1/admin/agents", method="POST", token=admin_tok, data={
            "loginId": "AGENT1", "fullName": "Duplicate Case", "password": "StrongPassword@1"
        })
        assert s == 409, dup_ag

        # Admin-only idempotent treasury mint
        s, deny_mint = http_req(base, "/v1/admin/wallets/mint", method="POST", token=a1_tok, idem_key="mint-bad", data={"amount": 5000})
        assert s == 403, deny_mint
        s, mint1 = http_req(base, "/v1/admin/wallets/mint", method="POST", token=admin_tok, idem_key="mint-ok-1", data={"amount": 50000, "reason": "Top up"})
        assert s == 200 and mint1["data"]["balanceAfterDestination"] == 995000, mint1
        s, mint2 = http_req(base, "/v1/admin/wallets/mint", method="POST", token=admin_tok, idem_key="mint-ok-1", data={"amount": 50000, "reason": "Top up"})
        assert s == 200 and mint2["data"]["balanceAfterDestination"] == 995000, mint2

        # Game edit min/max cross-validation + JODI_PAIR includes "66" + expired reopen extends deadline
        s, jg = http_req(base, "/v1/admin/games/create", method="POST", token=admin_tok, data={
            "title": "Jodi Live", "gameType": "JODI_PAIR", "minCoins": 100, "maxCoins": 1000,
            "entryDeadline": int(time.time() * 1000) - 60_000,
        })
        assert s == 201, jg
        jgid = jg["data"]["gameId"]
        assert "66" in {o["option_code"] for o in jg["data"]["options"]}
        s, bad_edit = http_req(base, "/v1/admin/games/edit", method="POST", token=admin_tok, data={
            "gameId": jgid, "minCoins": 5000
        })
        assert s == 422, bad_edit
        games_list = http_req(base, "/v1/games", token=admin_tok)[1]["data"]
        j_row = [x for x in games_list if x["game_id"] == jgid][0]
        assert j_row["is_expired"] is True and j_row["is_entry_open"] is False, j_row
        s, reopen = http_req(base, "/v1/admin/games/status", method="POST", token=admin_tok, data={
            "gameId": jgid, "status": "OPEN"
        })
        assert s == 200 and reopen["data"]["entryDeadline"] > int(time.time() * 1000), reopen
        games_list2 = http_req(base, "/v1/games", token=admin_tok)[1]["data"]
        j_row2 = [x for x in games_list2 if x["game_id"] == jgid][0]
        assert j_row2["is_expired"] is False and j_row2["is_entry_open"] is True, j_row2

        print("\n==============================================")
        print("ALL 19 FULL E2E BACKEND TEST GROUPS PASSED!")
        print("==============================================")
    finally:
        httpd.shutdown()
        httpd.server_close()
        pool.close()


if __name__ == "__main__":
    run_all()
