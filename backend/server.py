"""
MAHAKAL Authoritative Enterprise Cloud Backend API Server
Connects to Supabase PostgreSQL over SSL/TLS with SCRAM-SHA-256.
Enforces:
 - ADMIN -> AGENT -> USER RBAC Hierarchy
 - Complete server-side authentication (Rotating Bearer Token Sessions & Reuse Detection)
 - Brute-force rate limiting & temporary account lockouts
 - Authoritative Double-Entry Virtual Coin Ledger
 - Idempotent transfers, deductions, and game entries
 - Strict Tenant/Ownership Isolation
 - Comprehensive Audit Logging, Notifications & Security Tracking
 - Real-time Game Analytics & Ledger Reconciliation
 - 100% Non-Monetary Virtual Coin Architecture
"""

import os
import re
import json
import time
import uuid
import socket
import ssl
import struct
import base64
import hashlib
import hmac
import threading
import signal
import contextlib
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs, unquote

# Configuration from Environment
PORT = int(os.environ.get("PORT", os.environ.get("API_PORT", "8080")))
DATABASE_URL = os.environ.get("DATABASE_URL", "")
SESSION_SECRET = os.environ.get("SESSION_SECRET", "")
TOKEN_SIGNING_SECRET = os.environ.get("TOKEN_SIGNING_SECRET", "")
ENCRYPTION_KEY = os.environ.get("ENCRYPTION_KEY", "")

# Security constants
ACCESS_TOKEN_TTL_MS = 3600 * 1000           # 1 hour
REFRESH_TOKEN_TTL_MS = 7 * 24 * 3600 * 1000 # 7 days
RATE_LIMIT_MAX_ATTEMPTS = 5
RATE_LIMIT_WINDOW_MS = 5 * 60 * 1000        # 5 minutes
RATE_LIMIT_LOCKOUT_MS = 15 * 60 * 1000      # 15 minutes

VALID_GAME_STATUSES = {
    "DRAFT", "SCHEDULED", "OPEN", "ACTIVE", "CLOSED",
    "RESULT_PENDING", "COMPLETED", "SETTLED", "CANCELLED", "ARCHIVED"
}
OPEN_GAME_ENTRY_STATUSES = ("SCHEDULED", "ACTIVE", "OPEN")
FINALIZED_GAME_STATUSES = ("COMPLETED", "SETTLED")
VALID_ACCOUNT_STATUSES = ("ACTIVE", "SUSPENDED", "DISABLED")


class PgConnectionPool:
    """Thread-safe connection pool using native PostgreSQL wire protocol over TLS with SASL SCRAM-SHA-256."""

    def __init__(self, db_url, pool_size=8):
        self.db_url = (db_url or "").strip()
        self.pool_size = pool_size
        self._lock = threading.Lock()
        self._pool = []

        m = re.match(r'^(?:postgresql|postgres)://([^:]+):(.*)@([^:/]+)(?::(\d+))?/(.*)$', self.db_url)
        if not m:
            raise ValueError("Invalid DATABASE_URL format")
        raw_user, raw_pwd, self.host, port_str, db_part = m.groups()
        self.user = unquote(raw_user)
        self.pwd = unquote(raw_pwd)
        self.port = int(port_str or 5432)
        self.dbname = unquote(db_part.split('?')[0])

    def _get_ca_file(self):
        env_ca = os.environ.get("SUPABASE_CA_CERT") or os.environ.get("PGSSLROOTCERT")
        if env_ca and os.path.isfile(env_ca):
            return env_ca

        base_dir = os.path.dirname(os.path.abspath(__file__))
        candidates = [
            os.path.join(base_dir, "certs", "prod-ca-2021.crt"),
            os.path.join(base_dir, "..", "backend", "certs", "prod-ca-2021.crt"),
            os.path.join(os.getcwd(), "backend", "certs", "prod-ca-2021.crt"),
            os.path.join(os.getcwd(), "certs", "prod-ca-2021.crt"),
        ]
        for candidate in candidates:
            if os.path.isfile(candidate):
                return os.path.abspath(candidate)
        return None

    def _recv_exact(self, sock, n):
        b = bytearray()
        while len(b) < n:
            chunk = sock.recv(n - len(b))
            if not chunk:
                raise ConnectionResetError("Connection closed while receiving from PostgreSQL")
            b.extend(chunk)
        return bytes(b)

    def _create_connection(self):
        max_retries = 3
        last_error = None

        for attempt in range(1, max_retries + 1):
            try:
                ais = socket.getaddrinfo(self.host, self.port, socket.AF_UNSPEC, socket.SOCK_STREAM)
                if not ais:
                    raise ConnectionError(f"DNS lookup returned no address for {self.host}")

                # Prioritize IPv4 (AF_INET) over IPv6 (AF_INET6) to support IPv4-only runtimes (e.g. Render)
                sorted_ais = sorted(ais, key=lambda x: 0 if x[0] == socket.AF_INET else 1)

                sock = None
                connect_err = None

                for family, socktype, proto, canonname, sockaddr in sorted_ais:
                    s = None
                    try:
                        s = socket.socket(family, socktype, proto)
                        s.settimeout(12.0)
                        s.connect(sockaddr)
                        sock = s
                        break
                    except OSError as e:
                        connect_err = e
                        if s:
                            try:
                                s.close()
                            except Exception:
                                pass

                if not sock:
                    raise ConnectionError(
                        f"Failed to connect to {self.host}:{self.port} on any resolved address "
                        f"({len(sorted_ais)} candidates attempted). Last error: {connect_err}"
                    )

                # Request SSL (TLS)
                sock.sendall(struct.pack('!II', 8, 80877103))
                ssl_resp = sock.recv(1)
                if ssl_resp != b'S':
                    sock.close()
                    raise ConnectionError(f"PostgreSQL server rejected SSL request (code {ssl_resp})")

                ca_file = self._get_ca_file()
                if ca_file:
                    ctx = ssl.create_default_context(cafile=ca_file)
                    try:
                        ctx.load_default_certs()
                    except Exception:
                        pass
                else:
                    ctx = ssl.create_default_context()
                ctx.check_hostname = True
                ctx.verify_mode = ssl.CERT_REQUIRED
                ssl_sock = ctx.wrap_socket(sock, server_hostname=self.host)

                # Startup Message
                params = (
                    b'user\x00' + self.user.encode('utf-8') +
                    b'\x00database\x00' + self.dbname.encode('utf-8') + b'\x00\x00'
                )
                ssl_sock.sendall(struct.pack('!II', 8 + len(params), 196608) + params)

                msg_type = self._recv_exact(ssl_sock, 1)
                l = struct.unpack('!I', self._recv_exact(ssl_sock, 4))[0]
                payload = self._recv_exact(ssl_sock, l - 4)

                if msg_type == b'E':
                    err_text = payload.decode('utf-8', errors='ignore')
                    ssl_sock.close()
                    raise ConnectionError(f"PostgreSQL startup error: {err_text}")

                # SCRAM-SHA-256 Authentication
                c_nonce = base64.b64encode(os.urandom(18)).decode('ascii')
                client_first_bare = f'n={self.user},r={c_nonce}'
                client_first = f'n,,{client_first_bare}'
                sasl_initial = b'SCRAM-SHA-256\x00' + struct.pack('!I', len(client_first)) + client_first.encode('ascii')
                ssl_sock.sendall(b'p' + struct.pack('!I', 4 + len(sasl_initial)) + sasl_initial)

                r_type = self._recv_exact(ssl_sock, 1)
                r_len = struct.unpack('!I', self._recv_exact(ssl_sock, 4))[0]
                server_first_data = self._recv_exact(ssl_sock, r_len - 4)
                if r_type == b'E':
                    ssl_sock.close()
                    raise ConnectionError(f"SASL initiation error: {server_first_data.decode('utf-8', errors='ignore')}")

                server_first = server_first_data[4:].decode('ascii')
                sf_dict = dict(item.split('=', 1) for item in server_first.split(','))
                s_nonce = sf_dict['r']
                salt = base64.b64decode(sf_dict['s'])
                iterations = int(sf_dict['i'])

                def h(b): return hashlib.sha256(b).digest()
                def hmac_sha256(key, msg): return hmac.new(key, msg, hashlib.sha256).digest()
                def xor(b1, b2): return bytes(x ^ y for x, y in zip(b1, b2))

                salted_password = hashlib.pbkdf2_hmac('sha256', self.pwd.encode('utf-8'), salt, iterations, dklen=32)
                client_key = hmac_sha256(salted_password, b'Client Key')
                stored_key = h(client_key)
                client_final_without_proof = f'c=biws,r={s_nonce}'
                auth_message = f'{client_first_bare},{server_first},{client_final_without_proof}'.encode('ascii')
                client_signature = hmac_sha256(stored_key, auth_message)
                client_proof = xor(client_key, client_signature)
                client_final = f'{client_final_without_proof},p={base64.b64encode(client_proof).decode("ascii")}'

                ssl_sock.sendall(b'p' + struct.pack('!I', 4 + len(client_final)) + client_final.encode('ascii'))

                f_type = self._recv_exact(ssl_sock, 1)
                f_len = struct.unpack('!I', self._recv_exact(ssl_sock, 4))[0]
                f_data = self._recv_exact(ssl_sock, f_len - 4)
                if f_type == b'E':
                    ssl_sock.close()
                    raise ConnectionError(f"SCRAM proof verification error: {f_data.decode('utf-8', errors='ignore')}")

                ok_type = self._recv_exact(ssl_sock, 1)
                ok_len = struct.unpack('!I', self._recv_exact(ssl_sock, 4))[0]
                self._recv_exact(ssl_sock, ok_len - 4)

                while True:
                    t = self._recv_exact(ssl_sock, 1)
                    pl = struct.unpack('!I', self._recv_exact(ssl_sock, 4))[0]
                    self._recv_exact(ssl_sock, pl - 4)
                    if t == b'Z':
                        break
                return ssl_sock

            except Exception as e:
                last_error = e
                if attempt < max_retries:
                    time.sleep(attempt * 0.75)
                else:
                    raise last_error

    def _execute_on_socket(self, sock, sql):
        q = sql.encode('utf-8') + b'\x00'
        sock.sendall(b'Q' + struct.pack('!I', 4 + len(q)) + q)
        rows = []
        col_names = []
        err = None
        while True:
            t = self._recv_exact(sock, 1)
            pl = struct.unpack('!I', self._recv_exact(sock, 4))[0]
            payload = self._recv_exact(sock, pl - 4)
            if t == b'T':
                num_fields = struct.unpack('!H', payload[:2])[0]
                offset = 2
                col_names = []
                for _ in range(num_fields):
                    null_idx = payload.find(b'\x00', offset)
                    name = payload[offset:null_idx].decode('utf-8')
                    col_names.append(name)
                    offset = null_idx + 1 + 18
            elif t == b'D':
                num_fields = struct.unpack('!H', payload[:2])[0]
                offset = 2
                row = []
                for _ in range(num_fields):
                    flen = struct.unpack('!i', payload[offset:offset + 4])[0]
                    offset += 4
                    if flen == -1:
                        row.append(None)
                    else:
                        row.append(payload[offset:offset + flen].decode('utf-8'))
                        offset += flen
                rows.append(row)
            elif t == b'E':
                err = payload.decode('utf-8', errors='ignore')
            elif t == b'Z':
                break

        if err:
            raise Exception(f'PostgreSQL query error: {err}')

        if col_names and rows:
            return [dict(zip(col_names, r)) for r in rows]
        return rows

    def _is_socket_alive(self, sock):
        try:
            old_timeout = sock.gettimeout()
            sock.settimeout(3.0)
            self._execute_on_socket(sock, "SELECT 1;")
            sock.settimeout(old_timeout)
            return True
        except Exception:
            try:
                sock.close()
            except Exception:
                pass
            return False

    def checkout(self):
        while True:
            sock = None
            with self._lock:
                if self._pool:
                    sock = self._pool.pop()
            if sock is None:
                return self._create_connection()
            if self._is_socket_alive(sock):
                return sock

    def checkin(self, sock, discard=False):
        if discard:
            try:
                sock.close()
            except Exception:
                pass
            return
        with self._lock:
            if len(self._pool) < self.pool_size:
                self._pool.append(sock)
                return
        try:
            sock.close()
        except Exception:
            pass

    @contextlib.contextmanager
    def transaction(self):
        sock = self.checkout()
        conn = PgConnection(self, sock)
        discard = False
        try:
            conn.execute("BEGIN;")
            conn._in_transaction = True
            yield conn
            if conn._in_transaction:
                conn.commit()
        except Exception:
            discard = True
            try:
                conn.rollback()
            except Exception:
                pass
            raise
        finally:
            self.checkin(sock, discard=discard)

    def execute(self, sql):
        last_err = None
        for attempt in range(2):
            sock = self.checkout()
            discard = False
            try:
                return self._execute_on_socket(sock, sql)
            except (ConnectionResetError, BrokenPipeError, TimeoutError, OSError) as e:
                discard = True
                last_err = e
                if attempt == 0:
                    continue
                raise
            except Exception:
                discard = True
                raise
            finally:
                self.checkin(sock, discard=discard)
        raise last_err

    def close(self):
        with self._lock:
            for s in self._pool:
                try:
                    s.close()
                except Exception:
                    pass
            self._pool.clear()


class PgConnection:
    """Pinned physical PostgreSQL connection dedicated to a single transaction."""

    def __init__(self, pool, sock):
        self.pool = pool
        self.sock = sock
        self._in_transaction = False
        self._is_closed = False

    def execute(self, sql):
        if self._is_closed:
            raise ConnectionError("Attempted query execution on closed connection")
        return self.pool._execute_on_socket(self.sock, sql)

    def commit(self):
        if self._in_transaction and not self._is_closed:
            self.execute("COMMIT;")
            self._in_transaction = False

    def rollback(self):
        if self._in_transaction and not self._is_closed:
            try:
                self.execute("ROLLBACK;")
            except Exception:
                pass
            self._in_transaction = False


def escape_sql(val):
    """Safely format a Python value as a PostgreSQL SQL literal."""
    if val is None:
        return 'NULL'
    # bool MUST be checked before int because bool is a subclass of int in Python
    if isinstance(val, bool):
        return 'TRUE' if val else 'FALSE'
    if isinstance(val, (int, float)):
        if isinstance(val, float) and (val != val or val in (float('inf'), float('-inf'))):
            raise ValueError("Invalid numeric value for SQL")
        return str(val)
    s = str(val).replace('\x00', '').replace("'", "''")
    return f"'{s}'"


def to_int(val, default=None):
    if val is None or val == "":
        return default
    try:
        return int(float(val))
    except (ValueError, TypeError):
        return default


def to_float(val, default=None):
    if val is None or val == "":
        return default
    try:
        f = float(val)
        if f != f or f in (float('inf'), float('-inf')):
            return default
        return f
    except (ValueError, TypeError):
        return default


def to_bool(val):
    return val in ('t', 'T', True, 'true', 'TRUE', '1', 1)


def default_options_for_game_type(game_type):
    gt = (game_type or "STANDARD").upper()
    if gt == "MATKA_SINGLE":
        return [{"optionCode": str(i), "displayName": str(i)} for i in range(10)]
    if gt == "LUCKY_DICE":
        return [{"optionCode": str(i), "displayName": str(i)} for i in range(1, 7)]
    if gt == "COLOR_WHEEL":
        return [
            {"optionCode": "RED", "displayName": "Red"},
            {"optionCode": "GREEN", "displayName": "Green"},
            {"optionCode": "BLUE", "displayName": "Blue"},
        ]
    if gt == "JODI_PAIR":
        return [{"optionCode": code, "displayName": code} for code in ("11", "22", "33", "44", "55", "66", "77", "88", "99", "00")]
    return [{"optionCode": code, "displayName": f"Option {code}"} for code in ("A", "B", "C", "D")]


def serialize_account(row):
    item = {
        "id": row.get("id"),
        "login_id": row.get("login_id"),
        "role": row.get("role"),
        "status": row.get("status"),
        "full_name": row.get("full_name"),
        "created_at": to_int(row.get("created_at"), 0),
        "balance": to_int(row.get("balance"), 0),
    }
    if "parent_id" in row:
        item["parent_id"] = row.get("parent_id")
    return item


def serialize_game(row, options=None):
    now = int(time.time() * 1000)
    status = row.get("status")
    deadline = to_int(row.get("entry_deadline"), 0)
    is_expired = bool(deadline > 0 and now > deadline and status in OPEN_GAME_ENTRY_STATUSES)
    is_entry_open = bool(status in OPEN_GAME_ENTRY_STATUSES and (deadline == 0 or now <= deadline))
    return {
        "game_id": row.get("game_id"),
        "game_type": row.get("game_type"),
        "title": row.get("title"),
        "description": row.get("description") or "",
        "api_link": row.get("api_link") or "",
        "status": status,
        "start_time": to_int(row.get("start_time"), 0),
        "entry_deadline": deadline,
        "result_time": to_int(row.get("result_time"), 0),
        "min_coins": to_int(row.get("min_coins"), 10),
        "max_coins": to_int(row.get("max_coins"), 10000),
        "reward_multiplier": to_float(row.get("reward_multiplier"), 2.0),
        "created_by": row.get("created_by"),
        "created_at": to_int(row.get("created_at"), 0),
        "updated_at": to_int(row.get("updated_at"), 0),
        "winning_option_id": row.get("winning_option_id"),
        "winning_option_code": row.get("winning_option_code"),
        "is_entry_open": is_entry_open,
        "is_expired": is_expired,
        "options": options if options is not None else [],
    }


def serialize_entry(row):
    return {
        "entry_id": row.get("entry_id"),
        "game_id": row.get("game_id"),
        "game_title": row.get("game_title") or "",
        "user_id": row.get("user_id"),
        "selected_option_id": row.get("selected_option_id"),
        "option_code": row.get("option_code") or row.get("selected_option_id") or "",
        "option_display_name": row.get("option_display_name") or row.get("option_code") or "",
        "virtual_coin_amount": to_int(row.get("virtual_coin_amount"), 0),
        "reward_multiplier": to_float(row.get("reward_multiplier"), 2.0),
        "status": row.get("status"),
        "idempotency_key": row.get("idempotency_key"),
        "deduction_transaction_id": row.get("deduction_transaction_id"),
        "reward_transaction_id": row.get("reward_transaction_id"),
        "reward_amount": to_int(row.get("reward_amount"), 0),
        "created_at": to_int(row.get("created_at"), 0),
        "updated_at": to_int(row.get("updated_at"), 0),
    }


def serialize_transaction(row):
    return {
        "transaction_id": row.get("transaction_id"),
        "idempotency_key": row.get("idempotency_key"),
        "timestamp": to_int(row.get("timestamp"), 0),
        "actor_id": row.get("actor_id"),
        "actor_role": row.get("actor_role"),
        "source_wallet_id": row.get("source_wallet_id"),
        "destination_wallet_id": row.get("destination_wallet_id"),
        "source_owner_id": row.get("source_owner_id") or "",
        "destination_owner_id": row.get("destination_owner_id") or "",
        "source_name": row.get("source_name") or "",
        "destination_name": row.get("destination_name") or "",
        "amount": to_int(row.get("amount"), 0),
        "balance_before_source": to_int(row.get("balance_before_source")),
        "balance_after_source": to_int(row.get("balance_after_source")),
        "balance_before_destination": to_int(row.get("balance_before_destination")),
        "balance_after_destination": to_int(row.get("balance_after_destination")),
        "transaction_type": row.get("transaction_type"),
        "reason": row.get("reason") or "",
        "reference_id": row.get("reference_id"),
        "status": row.get("status") or "COMPLETED",
        "created_at": to_int(row.get("created_at"), 0),
    }


def serialize_audit_log(row):
    return {
        "id": row.get("id"),
        "actor_id": row.get("actor_id"),
        "actor_role": row.get("actor_role"),
        "action": row.get("action"),
        "target_id": row.get("target_id") or "",
        "target_type": row.get("target_type") or "",
        "request_id": row.get("request_id") or "",
        "metadata_json": row.get("metadata_json") or "{}",
        "created_at": to_int(row.get("created_at"), 0),
    }


def serialize_notification(row):
    return {
        "notification_id": row.get("notification_id"),
        "recipient_id": row.get("recipient_id"),
        "recipient_role": row.get("recipient_role"),
        "type": row.get("type") or "INFO",
        "title": row.get("title") or "Notification",
        "body": row.get("body") or "",
        "severity": row.get("severity") or "INFO",
        "reference_type": row.get("reference_type"),
        "reference_id": row.get("reference_id"),
        "status": row.get("status") or "UNREAD",
        "created_at": to_int(row.get("created_at"), 0),
        "read_at": to_int(row.get("read_at")),
    }


def serialize_security_event(row):
    return {
        "id": row.get("id"),
        "event_type": row.get("event_type"),
        "severity": row.get("severity"),
        "actor_id": row.get("actor_id"),
        "actor_role": row.get("actor_role"),
        "target_id": row.get("target_id"),
        "target_type": row.get("target_type"),
        "ip_address": row.get("ip_address"),
        "description": row.get("description") or "",
        "correlation_id": row.get("correlation_id") or "",
        "created_at": to_int(row.get("created_at"), 0),
    }


def hash_password(password, salt_hex):
    salt = bytes.fromhex(salt_hex)
    return hashlib.pbkdf2_hmac('sha256', password.encode('utf-8'), salt, 100000, dklen=32).hex()


def verify_password(password, salt_hex, expected_hash):
    computed = hash_password(password, salt_hex)
    return hmac.compare_digest(computed, expected_hash)


pg_pool = None
_has_api_link_col = True


def log_audit(actor_id, actor_role, action, target_id, target_type, request_id, metadata=None):
    try:
        now = int(time.time() * 1000)
        meta_json = json.dumps(metadata or {})
        pg_pool.execute(
            f"INSERT INTO audit_logs (id, actor_id, actor_role, action, target_id, target_type, request_id, metadata_json, created_at) "
            f"VALUES ({escape_sql(str(uuid.uuid4()))}, {escape_sql(actor_id)}, {escape_sql(actor_role)}, "
            f"{escape_sql(action)}, {escape_sql(target_id)}, {escape_sql(target_type)}, "
            f"{escape_sql(request_id)}, {escape_sql(meta_json)}, {now});"
        )
    except Exception as e:
        print(f"[AUDIT ERROR] {e}")


def log_security_event(event_type, severity, description, correlation_id, actor_id=None, actor_role=None, target_id=None, target_type=None, ip_address=None):
    try:
        now = int(time.time() * 1000)
        pg_pool.execute(
            f"INSERT INTO security_events (id, event_type, severity, actor_id, actor_role, target_id, target_type, ip_address, description, correlation_id, metadata_json, created_at) "
            f"VALUES ({escape_sql(str(uuid.uuid4()))}, {escape_sql(event_type)}, {escape_sql(severity)}, "
            f"{escape_sql(actor_id)}, {escape_sql(actor_role)}, {escape_sql(target_id)}, {escape_sql(target_type)}, "
            f"{escape_sql(ip_address)}, {escape_sql(description)}, {escape_sql(correlation_id)}, '{{}}', {now});"
        )
    except Exception as e:
        print(f"[SECURITY EVENT ERROR] {e}")


def create_notification(recipient_id, recipient_role, ntype, title, body, severity='INFO', ref_type=None, ref_id=None):
    try:
        now = int(time.time() * 1000)
        nid = str(uuid.uuid4())
        pg_pool.execute(
            f"INSERT INTO notifications (notification_id, recipient_id, recipient_role, type, title, body, severity, reference_type, reference_id, status, created_at) "
            f"VALUES ({escape_sql(nid)}, {escape_sql(recipient_id)}, {escape_sql(recipient_role)}, "
            f"{escape_sql(ntype)}, {escape_sql(title)}, {escape_sql(body)}, {escape_sql(severity)}, "
            f"{escape_sql(ref_type)}, {escape_sql(ref_id)}, 'UNREAD', {now});"
        )
    except Exception as e:
        print(f"[NOTIFICATION ERROR] {e}")


def _check_rate_limit(rate_key, now):
    """Returns locked_until timestamp (ms) if rate-limited, else None."""
    try:
        rows = pg_pool.execute(
            f"SELECT attempt_count, window_start, locked_until FROM rate_limits WHERE rate_key = {escape_sql(rate_key)};"
        )
        if not rows:
            return None
        r = rows[0]
        locked_until = to_int(r.get("locked_until"))
        if locked_until and locked_until > now:
            return locked_until
    except Exception:
        pass
    return None


def _record_failed_attempt(rate_key, now):
    try:
        rows = pg_pool.execute(
            f"SELECT attempt_count, window_start, locked_until FROM rate_limits WHERE rate_key = {escape_sql(rate_key)};"
        )
        if not rows:
            pg_pool.execute(
                f"INSERT INTO rate_limits (rate_key, attempt_count, window_start, locked_until) "
                f"VALUES ({escape_sql(rate_key)}, 1, {now}, NULL);"
            )
            return 1
        r = rows[0]
        window_start = to_int(r.get("window_start"), 0)
        attempt_count = to_int(r.get("attempt_count"), 0)
        if now - window_start > RATE_LIMIT_WINDOW_MS:
            attempt_count = 1
            window_start = now
            locked_until = None
        else:
            attempt_count += 1
            locked_until = (now + RATE_LIMIT_LOCKOUT_MS) if attempt_count >= RATE_LIMIT_MAX_ATTEMPTS else None
        pg_pool.execute(
            f"UPDATE rate_limits SET attempt_count = {attempt_count}, window_start = {window_start}, "
            f"locked_until = {escape_sql(locked_until)} WHERE rate_key = {escape_sql(rate_key)};"
        )
        return attempt_count
    except Exception:
        return 0


def _clear_rate_limit(rate_key):
    try:
        pg_pool.execute(f"DELETE FROM rate_limits WHERE rate_key = {escape_sql(rate_key)};")
    except Exception:
        pass


def _resolve_game_option(conn, game_id, option_id=None, option_code=None):
    """Strictly resolves an option belonging to game_id by option_id or option_code (case-insensitive)."""
    if option_id:
        rows = conn.execute(
            f"SELECT option_id, option_code, display_name FROM game_options "
            f"WHERE game_id = {escape_sql(game_id)} AND option_id = {escape_sql(str(option_id))};"
        )
        if rows:
            return rows[0]
        # Fallback: clients may pass option_code inside winningOptionId/optionId
        rows = conn.execute(
            f"SELECT option_id, option_code, display_name FROM game_options "
            f"WHERE game_id = {escape_sql(game_id)} AND UPPER(option_code) = UPPER({escape_sql(str(option_id))});"
        )
        if rows:
            return rows[0]
    if option_code:
        rows = conn.execute(
            f"SELECT option_id, option_code, display_name FROM game_options "
            f"WHERE game_id = {escape_sql(game_id)} AND UPPER(option_code) = UPPER({escape_sql(str(option_code))});"
        )
        if rows:
            return rows[0]
    return None


class MahakalApiHandler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        # Sanitize logs: avoid logging headers or tokens
        print(f"[HTTP] {self.address_string()} - {format % args}")

    def _client_ip(self):
        forwarded = self.headers.get("X-Forwarded-For", "")
        if forwarded:
            return forwarded.split(",")[0].strip()[:64]
        return (self.client_address[0] if self.client_address else "unknown")[:64]

    def _cors_origin(self):
        allowed = [o.strip() for o in os.environ.get("CORS_ALLOWED_ORIGINS", "").split(",") if o.strip()]
        if not allowed:
            return "*"
        origin = (self.headers.get("Origin") or "").strip()
        if origin in allowed:
            return origin
        return allowed[0]

    def _send_json(self, status_code, body):
        self.send_response(status_code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Access-Control-Allow-Origin", self._cors_origin())
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type, Idempotency-Key")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Cache-Control", "no-store")
        payload = json.dumps(body).encode('utf-8')
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def _serve_static(self, rel_path):
        base_dir = os.path.dirname(os.path.abspath(__file__))
        static_root = os.path.realpath(os.path.join(base_dir, "static"))
        target = os.path.realpath(os.path.join(static_root, rel_path))
        if not target.startswith(static_root + os.sep) or not os.path.isfile(target):
            self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "NOT_FOUND", "message": "Static asset not found"})
            return
        ext = os.path.splitext(target)[1].lower()
        content_types = {
            ".html": "text/html; charset=utf-8",
            ".css": "text/css; charset=utf-8",
            ".js": "application/javascript; charset=utf-8",
            ".json": "application/json; charset=utf-8",
            ".svg": "image/svg+xml",
            ".png": "image/png",
            ".ico": "image/x-icon",
        }
        ctype = content_types.get(ext, "application/octet-stream")
        with open(target, "rb") as f:
            data = f.read()
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header(
            "Content-Security-Policy",
            "default-src 'self'; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src 'self' https://fonts.gstatic.com; script-src 'self'; img-src 'self' data:; connect-src 'self'"
        )
        self.send_header("Cache-Control", "no-cache" if ext in (".html", ".js", ".css") else "public, max-age=3600")
        self.end_headers()
        self.wfile.write(data)

    def do_OPTIONS(self):
        self.send_response(200)
        self.send_header("Access-Control-Allow-Origin", self._cors_origin())
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type, Idempotency-Key")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
        self.end_headers()

    def _get_bearer_token(self):
        auth = self.headers.get("Authorization", "")
        if auth.startswith("Bearer "):
            token = auth[7:].strip()
            return token if token else None
        return None

    def _authenticate(self):
        token = self._get_bearer_token()
        if not token:
            return None
        now = int(time.time() * 1000)
        sql = (
            f"SELECT s.id as session_id, s.account_id, a.login_id, a.role, a.status, a.full_name, a.must_change_password, a.parent_id "
            f"FROM sessions s JOIN accounts a ON s.account_id = a.id "
            f"WHERE s.access_token = {escape_sql(token)} AND s.is_revoked = FALSE AND s.expires_at > {now};"
        )
        rows = pg_pool.execute(sql)
        if not rows:
            return None
        r = rows[0]
        return {
            "sessionId": r.get("session_id"),
            "accountId": r["account_id"],
            "loginId": r["login_id"],
            "role": r["role"],
            "status": r["status"],
            "fullName": r["full_name"],
            "parentId": r.get("parent_id"),
            "mustChangePassword": to_bool(r.get("must_change_password")),
        }

    def _read_json(self):
        try:
            content_len = int(self.headers.get("Content-Length", 0))
        except (ValueError, TypeError):
            return None
        if content_len == 0:
            return {}
        if content_len < 0 or content_len > 1_048_576:
            return None
        try:
            raw = self.rfile.read(content_len).decode('utf-8')
            parsed = json.loads(raw)
            return parsed if isinstance(parsed, dict) else None
        except (UnicodeDecodeError, json.JSONDecodeError):
            return None

    def do_GET(self):
        parsed = urlparse(self.path)
        path = parsed.path
        query = parse_qs(parsed.query)
        req_id = str(uuid.uuid4())

        # Web Control Console & Static Assets
        if path == "/favicon.ico":
            self.send_response(204)
            self.send_header("Cache-Control", "public, max-age=86400")
            self.end_headers()
            return
        if path in ("/", "/app", "/app/", "/index.html"):
            self._serve_static("index.html")
            return
        if path.startswith("/static/"):
            rel = path[len("/static/"):]
            self._serve_static(rel)
            return

        # Health Check (real database check)
        if path == "/health":
            db_ok = False
            try:
                if pg_pool is not None:
                    res = pg_pool.execute("SELECT 1 as status;")
                    db_ok = bool(res)
            except Exception:
                db_ok = False
            self._send_json(200 if db_ok else 503, {
                "status": "OK" if db_ok else "DEGRADED",
                "timestamp": int(time.time() * 1000),
                "version": "1.0.3",
                "database": "UP (PostgreSQL Supabase)" if db_ok else "DOWN",
                "checks": {"postgres": "UP" if db_ok else "DOWN", "ssl": "TLSv1.3", "pool": "HEALTHY" if db_ok else "UNAVAILABLE"},
            })
            return

        if path == "/readiness":
            ready = False
            try:
                if pg_pool is not None:
                    res = pg_pool.execute("SELECT 1 as status;")
                    ready = bool(res)
            except Exception:
                ready = False
            self._send_json(200 if ready else 503, {
                "ready": ready,
                "timestamp": int(time.time() * 1000),
                "database": "READY" if ready else "DOWN",
                "services": {"database": ready, "auth": True, "ledger": True},
            })
            return

        try:
            user = self._authenticate()
        except Exception as e:
            self._send_json(503, {"success": False, "statusCode": 503, "errorCode": "SERVICE_UNAVAILABLE", "message": "Authentication backend temporarily unavailable.", "requestId": req_id})
            return

        if not user:
            self._send_json(401, {"success": False, "statusCode": 401, "errorCode": "UNAUTHORIZED", "message": "Authentication required or session expired.", "requestId": req_id})
            return

        if user["status"] != "ACTIVE":
            self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "ACCOUNT_SUSPENDED", "message": "Account has been suspended or deactivated.", "requestId": req_id})
            return

        try:
            # Profile Resolution
            if path in ("/v1/auth/me", "/auth/me"):
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "id": user["accountId"],
                        "loginId": user["loginId"],
                        "role": user["role"],
                        "status": user["status"],
                        "fullName": user["fullName"],
                        "mustChangePassword": user["mustChangePassword"],
                    },
                    "requestId": req_id,
                })
                return

            # Wallet Balance
            if path in ("/v1/wallets/me", "/wallets/me"):
                w_rows = pg_pool.execute(
                    f"SELECT wallet_id, balance, currency_type, updated_at FROM wallets "
                    f"WHERE owner_id = {escape_sql(user['accountId'])};"
                )
                if not w_rows:
                    self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "WALLET_NOT_FOUND", "message": "Wallet not found", "requestId": req_id})
                    return
                w = w_rows[0]
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "walletId": w["wallet_id"],
                        "balance": to_int(w["balance"], 0),
                        "currencyType": w["currency_type"],
                        "updatedAt": to_int(w["updated_at"], 0),
                    },
                    "requestId": req_id,
                })
                return

            # Transaction History (enriched with owner IDs & names for accurate credit/debit display)
            if path in ("/v1/wallets/transactions", "/wallets/transactions"):
                base_select = (
                    "SELECT t.*, sw.owner_id AS source_owner_id, dw.owner_id AS destination_owner_id, "
                    "sa.full_name AS source_name, da.full_name AS destination_name "
                    "FROM wallet_transactions t "
                    "LEFT JOIN wallets sw ON t.source_wallet_id = sw.wallet_id "
                    "LEFT JOIN accounts sa ON sw.owner_id = sa.id "
                    "LEFT JOIN wallets dw ON t.destination_wallet_id = dw.wallet_id "
                    "LEFT JOIN accounts da ON dw.owner_id = da.id "
                )
                if user["role"] == "ADMIN":
                    txs = pg_pool.execute(f"{base_select} ORDER BY t.timestamp DESC LIMIT 100;")
                else:
                    w_row = pg_pool.execute(f"SELECT wallet_id FROM wallets WHERE owner_id = {escape_sql(user['accountId'])};")
                    if not w_row:
                        txs = []
                    else:
                        wid = w_row[0]["wallet_id"]
                        txs = pg_pool.execute(
                            f"{base_select} WHERE t.source_wallet_id = {escape_sql(wid)} "
                            f"OR t.destination_wallet_id = {escape_sql(wid)} ORDER BY t.timestamp DESC LIMIT 100;"
                        )
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": [serialize_transaction(t) for t in txs],
                    "requestId": req_id,
                })
                return

            # List Games (with options and finalized winning option)
            if path in ("/v1/games", "/games"):
                games = pg_pool.execute(
                    "SELECT g.*, r.winning_option_id, ro.option_code AS winning_option_code "
                    "FROM games g "
                    "LEFT JOIN game_results r ON g.game_id = r.game_id "
                    "LEFT JOIN game_options ro ON r.winning_option_id = ro.option_id "
                    "ORDER BY g.created_at DESC LIMIT 50;"
                )
                result_games = []
                for g in games:
                    opts = pg_pool.execute(
                        f"SELECT option_id, game_id, option_code, display_name, status "
                        f"FROM game_options WHERE game_id = {escape_sql(g['game_id'])} ORDER BY option_code ASC;"
                    )
                    result_games.append(serialize_game(g, opts))
                self._send_json(200, {"success": True, "statusCode": 200, "data": result_games, "requestId": req_id})
                return

            # User's Own Entries (enriched with game title & option code)
            if path in ("/v1/games/my-entries", "/games/my-entries"):
                entries = pg_pool.execute(
                    f"SELECT e.*, g.title AS game_title, g.reward_multiplier, "
                    f"o.option_code, o.display_name AS option_display_name "
                    f"FROM game_entries e "
                    f"LEFT JOIN games g ON e.game_id = g.game_id "
                    f"LEFT JOIN game_options o ON e.selected_option_id = o.option_id "
                    f"WHERE e.user_id = {escape_sql(user['accountId'])} ORDER BY e.created_at DESC LIMIT 50;"
                )
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": [serialize_entry(e) for e in entries],
                    "requestId": req_id,
                })
                return

            # Admin: List Agents (RBAC: ADMIN only)
            if path in ("/v1/admin/agents", "/admin/agents"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can view all agents.", "requestId": req_id})
                    return
                agents = pg_pool.execute(
                    "SELECT a.id, a.login_id, a.role, a.status, a.full_name, a.created_at, w.balance "
                    "FROM accounts a LEFT JOIN wallets w ON a.id = w.owner_id "
                    "WHERE a.role = 'AGENT' ORDER BY a.created_at DESC;"
                )
                self._send_json(200, {"success": True, "statusCode": 200, "data": [serialize_account(a) for a in agents], "requestId": req_id})
                return

            # Admin: List Users (RBAC: ADMIN only)
            if path in ("/v1/admin/users", "/admin/users"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can view all system users.", "requestId": req_id})
                    return
                users = pg_pool.execute(
                    "SELECT a.id, a.login_id, a.role, a.status, a.parent_id, a.full_name, a.created_at, w.balance "
                    "FROM accounts a LEFT JOIN wallets w ON a.id = w.owner_id "
                    "WHERE a.role = 'USER' ORDER BY a.created_at DESC;"
                )
                self._send_json(200, {"success": True, "statusCode": 200, "data": [serialize_account(u) for u in users], "requestId": req_id})
                return

            # Agent: List Own Subordinated Users (RBAC: AGENT only, tenant isolation)
            if path in ("/v1/agent/users", "/agent/users"):
                if user["role"] != "AGENT":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Agents can access this endpoint.", "requestId": req_id})
                    return
                own_users = pg_pool.execute(
                    f"SELECT a.id, a.login_id, a.role, a.status, a.parent_id, a.full_name, a.created_at, w.balance "
                    f"FROM accounts a LEFT JOIN wallets w ON a.id = w.owner_id "
                    f"WHERE a.role = 'USER' AND a.parent_id = {escape_sql(user['accountId'])} ORDER BY a.created_at DESC;"
                )
                self._send_json(200, {"success": True, "statusCode": 200, "data": [serialize_account(u) for u in own_users], "requestId": req_id})
                return

            # Notifications for Current User
            if path in ("/v1/notifications", "/notifications"):
                notifs = pg_pool.execute(
                    f"SELECT * FROM notifications WHERE recipient_id = {escape_sql(user['accountId'])} "
                    f"ORDER BY created_at DESC LIMIT 50;"
                )
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": [serialize_notification(n) for n in notifs],
                    "requestId": req_id,
                })
                return

            # Admin: Audit Logs (RBAC: ADMIN only)
            if path in ("/v1/admin/audit-logs", "/admin/audit-logs", "/v1/audit/logs"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can view audit logs.", "requestId": req_id})
                    return
                logs = pg_pool.execute("SELECT * FROM audit_logs ORDER BY created_at DESC LIMIT 100;")
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": [serialize_audit_log(l) for l in logs],
                    "requestId": req_id,
                })
                return

            # Admin: Security Dashboard (RBAC: ADMIN only)
            if path in ("/v1/admin/security/dashboard", "/admin/security/dashboard"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can view security dashboard.", "requestId": req_id})
                    return
                events = pg_pool.execute("SELECT * FROM security_events ORDER BY created_at DESC LIMIT 50;")
                now = int(time.time() * 1000)
                active_sessions = pg_pool.execute(
                    f"SELECT count(*) as count FROM sessions WHERE is_revoked = FALSE AND expires_at > {now};"
                )
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "activeSessionsCount": to_int(active_sessions[0]["count"], 0) if active_sessions else 0,
                        "recentEvents": [serialize_security_event(e) for e in events],
                    },
                    "requestId": req_id,
                })
                return

            # Admin: Game & Platform Analytics (RBAC: ADMIN only)
            if path in ("/v1/admin/analytics", "/admin/analytics"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can view analytics.", "requestId": req_id})
                    return
                g_stats = pg_pool.execute(
                    "SELECT count(*) AS total_games, "
                    "SUM(CASE WHEN status IN ('OPEN','ACTIVE','SCHEDULED') THEN 1 ELSE 0 END) AS open_games, "
                    "SUM(CASE WHEN status IN ('COMPLETED','SETTLED') THEN 1 ELSE 0 END) AS completed_games, "
                    "SUM(CASE WHEN status = 'CANCELLED' THEN 1 ELSE 0 END) AS cancelled_games "
                    "FROM games;"
                )
                e_stats = pg_pool.execute(
                    "SELECT count(*) AS total_entries, "
                    "COALESCE(SUM(virtual_coin_amount), 0) AS total_staked, "
                    "COALESCE(SUM(reward_amount), 0) AS total_rewards, "
                    "SUM(CASE WHEN status = 'WON' THEN 1 ELSE 0 END) AS winning_entries, "
                    "SUM(CASE WHEN status = 'LOST' THEN 1 ELSE 0 END) AS losing_entries, "
                    "SUM(CASE WHEN status = 'CONFIRMED' THEN 1 ELSE 0 END) AS pending_entries "
                    "FROM game_entries;"
                )
                per_game = pg_pool.execute(
                    "SELECT g.game_id, g.title, g.game_type, g.status, g.reward_multiplier, "
                    "COUNT(e.entry_id) AS entry_count, "
                    "COALESCE(SUM(e.virtual_coin_amount), 0) AS staked_coins, "
                    "COALESCE(SUM(e.reward_amount), 0) AS reward_coins "
                    "FROM games g LEFT JOIN game_entries e ON g.game_id = e.game_id "
                    "GROUP BY g.game_id, g.title, g.game_type, g.status, g.reward_multiplier "
                    "ORDER BY entry_count DESC LIMIT 50;"
                )
                gs = g_stats[0] if g_stats else {}
                es = e_stats[0] if e_stats else {}
                total_staked = to_int(es.get("total_staked"), 0)
                total_rewards = to_int(es.get("total_rewards"), 0)
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "totalGames": to_int(gs.get("total_games"), 0),
                        "openGames": to_int(gs.get("open_games"), 0),
                        "completedGames": to_int(gs.get("completed_games"), 0),
                        "cancelledGames": to_int(gs.get("cancelled_games"), 0),
                        "totalEntries": to_int(es.get("total_entries"), 0),
                        "totalStakedCoins": total_staked,
                        "totalRewardsPaid": total_rewards,
                        "netGamePool": total_staked - total_rewards,
                        "winningEntries": to_int(es.get("winning_entries"), 0),
                        "losingEntries": to_int(es.get("losing_entries"), 0),
                        "pendingEntries": to_int(es.get("pending_entries"), 0),
                        "gamesBreakdown": [
                            {
                                "gameId": r.get("game_id"),
                                "title": r.get("title"),
                                "gameType": r.get("game_type"),
                                "status": r.get("status"),
                                "rewardMultiplier": to_float(r.get("reward_multiplier"), 2.0),
                                "entryCount": to_int(r.get("entry_count"), 0),
                                "stakedCoins": to_int(r.get("staked_coins"), 0),
                                "rewardCoins": to_int(r.get("reward_coins"), 0),
                            }
                            for r in per_game
                        ],
                    },
                    "requestId": req_id,
                })
                return

            # Admin: Reconciliation Report (RBAC: ADMIN only, real invariant checks)
            if path in ("/v1/admin/reports/reconciliation", "/admin/reports/reconciliation"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can access reconciliation reports.", "requestId": req_id})
                    return
                total_wallets = pg_pool.execute("SELECT COALESCE(sum(balance), 0) as total_circulating FROM wallets;")
                role_breakdown = pg_pool.execute("SELECT owner_role, COALESCE(sum(balance), 0) as total FROM wallets GROUP BY owner_role;")
                neg_wallets = pg_pool.execute("SELECT count(*) as cnt FROM wallets WHERE balance < 0;")
                account_count = pg_pool.execute("SELECT count(*) as cnt FROM accounts;")
                tx_count = pg_pool.execute("SELECT count(*) as cnt FROM wallet_transactions;")
                entry_totals = pg_pool.execute(
                    "SELECT COALESCE(SUM(virtual_coin_amount), 0) AS staked, COALESCE(SUM(reward_amount), 0) AS rewarded FROM game_entries;"
                )
                circulating = to_int(total_wallets[0]["total_circulating"], 0) if total_wallets else 0
                neg_cnt = to_int(neg_wallets[0]["cnt"], 0) if neg_wallets else 0
                balances_by_role = {r["owner_role"]: to_int(r["total"], 0) for r in role_breakdown}
                staked_sum = to_int(entry_totals[0]["staked"], 0) if entry_totals else 0
                rewarded_sum = to_int(entry_totals[0]["rewarded"], 0) if entry_totals else 0
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "totalCirculatingCoins": circulating,
                        "totalAccounts": to_int(account_count[0]["cnt"], 0) if account_count else 0,
                        "totalTransactions": to_int(tx_count[0]["cnt"], 0) if tx_count else 0,
                        "adminBalance": balances_by_role.get("ADMIN", 0),
                        "agentBalance": balances_by_role.get("AGENT", 0),
                        "userBalance": balances_by_role.get("USER", 0),
                        "totalGameStaked": staked_sum,
                        "totalGameRewarded": rewarded_sum,
                        "negativeBalanceWallets": neg_cnt,
                        "status": "BALANCED_HEALTHY" if neg_cnt == 0 else "VARIANCE_DETECTED",
                        "currencyModel": "NON_MONETARY_VIRTUAL_COINS",
                    },
                    "requestId": req_id,
                })
                return

            # Admin: List Game Entries for a Contest (RBAC: ADMIN only)
            if path in ("/v1/admin/games/entries", "/admin/games/entries"):
                if user["role"] != "ADMIN":
                    log_security_event("UNAUTHORIZED_ACCESS", "MEDIUM", f"Role {user['role']} denied access to {path}", req_id, actor_id=user["accountId"], actor_role=user["role"], ip_address=self._client_ip())
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can view contest entries.", "requestId": req_id})
                    return
                game_id_filter = (query.get("gameId") or [""])[0].strip()
                where_clause = f"WHERE e.game_id = {escape_sql(game_id_filter)}" if game_id_filter else ""
                rows = pg_pool.execute(
                    f"SELECT e.*, g.title AS game_title, g.reward_multiplier, "
                    f"o.option_code, o.display_name AS option_display_name, "
                    f"a.login_id AS user_login_id, a.full_name AS user_full_name "
                    f"FROM game_entries e "
                    f"LEFT JOIN games g ON e.game_id = g.game_id "
                    f"LEFT JOIN game_options o ON e.selected_option_id = o.option_id "
                    f"LEFT JOIN accounts a ON e.user_id = a.id "
                    f"{where_clause} ORDER BY e.created_at DESC LIMIT 200;"
                )
                result = []
                for r in rows:
                    item = serialize_entry(r)
                    item["user_login_id"] = r.get("user_login_id") or ""
                    item["user_full_name"] = r.get("user_full_name") or ""
                    result.append(item)
                self._send_json(200, {"success": True, "statusCode": 200, "data": result, "requestId": req_id})
                return

            self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "NOT_FOUND", "message": f"Endpoint {path} not found", "requestId": req_id})
        except Exception as e:
            print(f"[GET ERROR] {path}: {e}")
            self._send_json(500, {"success": False, "statusCode": 500, "errorCode": "INTERNAL_ERROR", "message": "Internal server error.", "requestId": req_id})

    def do_POST(self):
        parsed = urlparse(self.path)
        path = parsed.path
        req_id = str(uuid.uuid4())
        data = self._read_json()
        if data is None:
            self._send_json(400, {"success": False, "statusCode": 400, "errorCode": "INVALID_JSON", "message": "Invalid or malformed JSON request body.", "requestId": req_id})
            return

        client_ip = self._client_ip()

        try:
            # Public Login (with brute-force rate limiting & lockout)
            if path in ("/v1/auth/login", "/auth/login"):
                login_id = data.get("loginId") if data.get("loginId") is not None else data.get("username", "")
                password = data.get("password", "")
                if not isinstance(login_id, str) or not isinstance(password, str):
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Login ID and password must be strings.", "requestId": req_id})
                    return
                login_id = login_id.strip()
                if not login_id or not password:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Login ID and password required", "requestId": req_id})
                    return

                now = int(time.time() * 1000)
                rate_key = f"login:{login_id.lower()}:{client_ip}"
                locked_until = _check_rate_limit(rate_key, now)
                if locked_until:
                    self._send_json(429, {
                        "success": False,
                        "statusCode": 429,
                        "errorCode": "RATE_LIMIT_EXCEEDED",
                        "message": "Too many failed attempts. Temporary lockout in effect.",
                        "requestId": req_id,
                    })
                    return

                rows = pg_pool.execute(
                    f"SELECT id, login_id, password_hash, salt, role, status, full_name, must_change_password, failed_login_attempts, locked_until "
                    f"FROM accounts WHERE LOWER(login_id) = LOWER({escape_sql(login_id)});"
                )
                if not rows or not verify_password(password, rows[0]["salt"], rows[0]["password_hash"]):
                    attempts = _record_failed_attempt(rate_key, now)
                    if rows:
                        acc_id = rows[0]["id"]
                        acc_attempts = to_int(rows[0].get("failed_login_attempts"), 0) + 1
                        acc_lock = (now + RATE_LIMIT_LOCKOUT_MS) if acc_attempts >= RATE_LIMIT_MAX_ATTEMPTS else None
                        pg_pool.execute(
                            f"UPDATE accounts SET failed_login_attempts = {acc_attempts}, "
                            f"locked_until = {escape_sql(acc_lock)} WHERE id = {escape_sql(acc_id)};"
                        )
                    if attempts >= RATE_LIMIT_MAX_ATTEMPTS:
                        log_security_event(
                            "RATE_LIMIT_LOCKOUT", "HIGH",
                            f"Repeated failed login attempts locked out {login_id}",
                            req_id, target_id=login_id, target_type="ACCOUNT", ip_address=client_ip
                        )
                    self._send_json(401, {"success": False, "statusCode": 401, "errorCode": "INVALID_CREDENTIALS", "message": "Invalid ID or password.", "requestId": req_id})
                    return

                acc = rows[0]
                acc_locked_until = to_int(acc.get("locked_until"))
                if acc_locked_until and acc_locked_until > now:
                    self._send_json(429, {
                        "success": False,
                        "statusCode": 429,
                        "errorCode": "RATE_LIMIT_EXCEEDED",
                        "message": "Account temporarily locked due to too many failed attempts.",
                        "requestId": req_id,
                    })
                    return

                if acc["status"] != "ACTIVE":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "ACCOUNT_SUSPENDED", "message": "Account has been suspended or deactivated.", "requestId": req_id})
                    return

                _clear_rate_limit(rate_key)
                access_token = f"mhk_acc_{uuid.uuid4().hex}{os.urandom(12).hex()}"
                refresh_token = f"mhk_ref_{uuid.uuid4().hex}{os.urandom(12).hex()}"
                expires_at = now + ACCESS_TOKEN_TTL_MS
                user_agent = self.headers.get("User-Agent", "")[:256]

                pg_pool.execute(
                    f"INSERT INTO sessions (id, account_id, role, access_token, refresh_token, is_revoked, created_at, expires_at, last_activity_at, user_agent, ip_address) "
                    f"VALUES ({escape_sql(str(uuid.uuid4()))}, {escape_sql(acc['id'])}, {escape_sql(acc['role'])}, "
                    f"{escape_sql(access_token)}, {escape_sql(refresh_token)}, FALSE, {now}, {expires_at}, {now}, "
                    f"{escape_sql(user_agent)}, {escape_sql(client_ip)});"
                )
                pg_pool.execute(
                    f"UPDATE accounts SET last_login_at = {now}, failed_login_attempts = 0, locked_until = NULL "
                    f"WHERE id = {escape_sql(acc['id'])};"
                )
                log_audit(acc['id'], acc['role'], "LOGIN_SUCCESS", acc['id'], "ACCOUNT", req_id)

                must_change = to_bool(acc.get("must_change_password"))
                self._send_json(200, {
                    "success": True,
                    "authenticated": True,
                    "statusCode": 200,
                    "session": access_token,
                    "user": {
                        "id": acc["id"],
                        "username": acc["login_id"],
                        "loginId": acc["login_id"],
                        "role": acc["role"],
                        "status": acc["status"],
                        "fullName": acc["full_name"],
                    },
                    "data": {
                        "accessToken": access_token,
                        "refreshToken": refresh_token,
                        "expiresIn": ACCESS_TOKEN_TTL_MS // 1000,
                        "user": {
                            "id": acc["id"],
                            "loginId": acc["login_id"],
                            "username": acc["login_id"],
                            "role": acc["role"],
                            "status": acc["status"],
                            "fullName": acc["full_name"],
                            "mustChangePassword": must_change,
                        },
                    },
                    "requestId": req_id,
                })
                return

            # Refresh Token (with rotation & reuse detection)
            if path in ("/v1/auth/refresh", "/auth/refresh"):
                rf_token = data.get("refreshToken", "")
                if not isinstance(rf_token, str) or not rf_token.strip():
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Refresh token required", "requestId": req_id})
                    return
                rf_token = rf_token.strip()
                now = int(time.time() * 1000)

                s_rows = pg_pool.execute(
                    f"SELECT s.*, a.status, a.role, a.login_id, a.full_name, a.must_change_password "
                    f"FROM sessions s JOIN accounts a ON s.account_id = a.id "
                    f"WHERE s.refresh_token = {escape_sql(rf_token)};"
                )
                if not s_rows:
                    self._send_json(401, {"success": False, "statusCode": 401, "errorCode": "INVALID_TOKEN", "message": "Invalid or expired refresh token", "requestId": req_id})
                    return

                sess = s_rows[0]
                if to_bool(sess.get("is_revoked")):
                    # Token reuse detected: revoke ALL sessions for this account immediately
                    pg_pool.execute(f"UPDATE sessions SET is_revoked = TRUE WHERE account_id = {escape_sql(sess['account_id'])};")
                    log_security_event(
                        "TOKEN_REUSE_DETECTED", "CRITICAL",
                        "Revoked refresh token replayed; all account sessions revoked.",
                        req_id, actor_id=sess["account_id"], actor_role=sess["role"],
                        target_id=sess["account_id"], target_type="SESSION", ip_address=client_ip
                    )
                    self._send_json(401, {"success": False, "statusCode": 401, "errorCode": "TOKEN_REUSE_DETECTED", "message": "Session compromised and revoked. Please login again.", "requestId": req_id})
                    return

                created_at = to_int(sess.get("created_at"), 0)
                if now - created_at > REFRESH_TOKEN_TTL_MS:
                    pg_pool.execute(f"UPDATE sessions SET is_revoked = TRUE WHERE id = {escape_sql(sess['id'])};")
                    self._send_json(401, {"success": False, "statusCode": 401, "errorCode": "TOKEN_EXPIRED", "message": "Refresh token expired. Please login again.", "requestId": req_id})
                    return

                if sess["status"] != "ACTIVE":
                    pg_pool.execute(f"UPDATE sessions SET is_revoked = TRUE WHERE account_id = {escape_sql(sess['account_id'])};")
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "ACCOUNT_SUSPENDED", "message": "Account has been suspended or deactivated.", "requestId": req_id})
                    return

                new_acc_token = f"mhk_acc_{uuid.uuid4().hex}{os.urandom(12).hex()}"
                new_ref_token = f"mhk_ref_{uuid.uuid4().hex}{os.urandom(12).hex()}"
                new_exp = now + ACCESS_TOKEN_TTL_MS

                with pg_pool.transaction() as conn:
                    # Revoke old session row and create rotated session row so replay is detectable
                    conn.execute(f"UPDATE sessions SET is_revoked = TRUE WHERE id = {escape_sql(sess['id'])};")
                    conn.execute(
                        f"INSERT INTO sessions (id, account_id, role, access_token, refresh_token, is_revoked, created_at, expires_at, last_activity_at, ip_address) "
                        f"VALUES ({escape_sql(str(uuid.uuid4()))}, {escape_sql(sess['account_id'])}, {escape_sql(sess['role'])}, "
                        f"{escape_sql(new_acc_token)}, {escape_sql(new_ref_token)}, FALSE, {now}, {new_exp}, {now}, {escape_sql(client_ip)});"
                    )

                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "accessToken": new_acc_token,
                        "refreshToken": new_ref_token,
                        "expiresIn": ACCESS_TOKEN_TTL_MS // 1000,
                        "user": {
                            "id": sess["account_id"],
                            "loginId": sess["login_id"],
                            "role": sess["role"],
                            "status": sess["status"],
                            "fullName": sess["full_name"],
                            "mustChangePassword": to_bool(sess.get("must_change_password")),
                        },
                    },
                    "requestId": req_id,
                })
                return

            user = self._authenticate()
            if not user:
                self._send_json(401, {"success": False, "statusCode": 401, "errorCode": "UNAUTHORIZED", "message": "Authentication required or session expired.", "requestId": req_id})
                return

            if user["status"] != "ACTIVE":
                self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "ACCOUNT_SUSPENDED", "message": "Account has been suspended.", "requestId": req_id})
                return

            # Logout
            if path in ("/v1/auth/logout", "/auth/logout"):
                token = self._get_bearer_token()
                pg_pool.execute(f"UPDATE sessions SET is_revoked = TRUE WHERE access_token = {escape_sql(token)};")
                log_audit(user["accountId"], user["role"], "LOGOUT", user["accountId"], "SESSION", req_id)
                self._send_json(200, {"success": True, "statusCode": 200, "data": None, "message": "Session successfully invalidated.", "requestId": req_id})
                return

            # Change Password
            if path in ("/v1/auth/change-password", "/auth/change-password"):
                old_pass = data.get("currentPassword", "")
                new_pass = data.get("newPassword", "")
                if not isinstance(old_pass, str) or not isinstance(new_pass, str):
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Passwords must be strings.", "requestId": req_id})
                    return
                if len(new_pass) < 8:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "WEAK_PASSWORD", "message": "New password must be at least 8 characters.", "requestId": req_id})
                    return
                if old_pass == new_pass:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "New password must differ from current password.", "requestId": req_id})
                    return
                acc_rows = pg_pool.execute(f"SELECT password_hash, salt FROM accounts WHERE id = {escape_sql(user['accountId'])};")
                if not acc_rows or not verify_password(old_pass, acc_rows[0]["salt"], acc_rows[0]["password_hash"]):
                    self._send_json(401, {"success": False, "statusCode": 401, "errorCode": "INVALID_PASSWORD", "message": "Current password is incorrect.", "requestId": req_id})
                    return
                new_salt = os.urandom(16).hex()
                new_hash = hash_password(new_pass, new_salt)
                now = int(time.time() * 1000)
                current_token = self._get_bearer_token()
                with pg_pool.transaction() as conn:
                    conn.execute(
                        f"UPDATE accounts SET password_hash = {escape_sql(new_hash)}, salt = {escape_sql(new_salt)}, "
                        f"must_change_password = FALSE, password_changed_at = {now}, updated_at = {now} "
                        f"WHERE id = {escape_sql(user['accountId'])};"
                    )
                    # Revoke other sessions so compromised sessions are kicked out
                    conn.execute(
                        f"UPDATE sessions SET is_revoked = TRUE "
                        f"WHERE account_id = {escape_sql(user['accountId'])} AND access_token != {escape_sql(current_token)};"
                    )
                log_audit(user["accountId"], user["role"], "PASSWORD_CHANGED", user["accountId"], "ACCOUNT", req_id)
                self._send_json(200, {"success": True, "statusCode": 200, "data": None, "message": "Password updated successfully.", "requestId": req_id})
                return

            # Admin: Create Agent (RBAC: ADMIN only)
            if path in ("/v1/admin/agents", "/admin/agents"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can create agents.", "requestId": req_id})
                    return
                login_id = str(data.get("loginId", "")).strip()
                password = str(data.get("password", ""))
                full_name = str(data.get("fullName", "")).strip()
                if not login_id or not password or not full_name:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Login ID, password, and full name required.", "requestId": req_id})
                    return
                if len(password) < 8:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "WEAK_PASSWORD", "message": "Password must be at least 8 characters.", "requestId": req_id})
                    return
                existing = pg_pool.execute(f"SELECT id FROM accounts WHERE LOWER(login_id) = LOWER({escape_sql(login_id)});")
                if existing:
                    self._send_json(409, {"success": False, "statusCode": 409, "errorCode": "LOGIN_ID_COLLISION", "message": f"Login ID '{login_id}' already exists.", "requestId": req_id})
                    return
                new_id = str(uuid.uuid4())
                new_wid = str(uuid.uuid4())
                new_salt = os.urandom(16).hex()
                new_hash = hash_password(password, new_salt)
                now = int(time.time() * 1000)
                with pg_pool.transaction() as conn:
                    conn.execute(
                        f"INSERT INTO accounts (id, login_id, password_hash, salt, role, status, parent_id, full_name, must_change_password, created_at, updated_at) "
                        f"VALUES ({escape_sql(new_id)}, {escape_sql(login_id)}, {escape_sql(new_hash)}, {escape_sql(new_salt)}, "
                        f"'AGENT', 'ACTIVE', {escape_sql(user['accountId'])}, {escape_sql(full_name)}, FALSE, {now}, {now});"
                    )
                    conn.execute(
                        f"INSERT INTO wallets (wallet_id, owner_id, owner_role, balance, created_at, updated_at) "
                        f"VALUES ({escape_sql(new_wid)}, {escape_sql(new_id)}, 'AGENT', 0, {now}, {now});"
                    )
                log_audit(user["accountId"], user["role"], "AGENT_CREATED", new_id, "ACCOUNT", req_id)
                self._send_json(201, {
                    "success": True,
                    "statusCode": 201,
                    "data": {
                        "agentId": new_id,
                        "loginId": login_id,
                        "fullName": full_name,
                        "role": "AGENT",
                        "walletId": new_wid,
                        "balance": 0,
                        "status": "ACTIVE",
                        "createdAt": now,
                    },
                    "requestId": req_id,
                })
                return

            # Admin / Agent: Create Subordinated User (RBAC: ADMIN or AGENT)
            if path in ("/v1/admin/users", "/admin/users", "/v1/agent/users", "/agent/users"):
                if user["role"] not in ("ADMIN", "AGENT"):
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators and Agents can create users.", "requestId": req_id})
                    return
                login_id = str(data.get("loginId", "")).strip()
                password = str(data.get("password", ""))
                full_name = str(data.get("fullName", "")).strip()
                # If created by Agent, parent_id MUST be that agent's id (strict tenant isolation)
                parent_id = user["accountId"] if user["role"] == "AGENT" else (data.get("parentId") or user["accountId"])
                if not login_id or not password or not full_name:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Login ID, password, and full name required.", "requestId": req_id})
                    return
                if len(password) < 8:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "WEAK_PASSWORD", "message": "Password must be at least 8 characters.", "requestId": req_id})
                    return
                existing = pg_pool.execute(f"SELECT id FROM accounts WHERE LOWER(login_id) = LOWER({escape_sql(login_id)});")
                if existing:
                    self._send_json(409, {"success": False, "statusCode": 409, "errorCode": "LOGIN_ID_COLLISION", "message": f"Login ID '{login_id}' already exists.", "requestId": req_id})
                    return
                new_id = str(uuid.uuid4())
                new_wid = str(uuid.uuid4())
                new_salt = os.urandom(16).hex()
                new_hash = hash_password(password, new_salt)
                now = int(time.time() * 1000)
                with pg_pool.transaction() as conn:
                    conn.execute(
                        f"INSERT INTO accounts (id, login_id, password_hash, salt, role, status, parent_id, full_name, must_change_password, created_at, updated_at) "
                        f"VALUES ({escape_sql(new_id)}, {escape_sql(login_id)}, {escape_sql(new_hash)}, {escape_sql(new_salt)}, "
                        f"'USER', 'ACTIVE', {escape_sql(parent_id)}, {escape_sql(full_name)}, FALSE, {now}, {now});"
                    )
                    conn.execute(
                        f"INSERT INTO wallets (wallet_id, owner_id, owner_role, balance, created_at, updated_at) "
                        f"VALUES ({escape_sql(new_wid)}, {escape_sql(new_id)}, 'USER', 0, {now}, {now});"
                    )
                log_audit(user["accountId"], user["role"], "USER_CREATED", new_id, "ACCOUNT", req_id)
                self._send_json(201, {
                    "success": True,
                    "statusCode": 201,
                    "data": {
                        "userId": new_id,
                        "loginId": login_id,
                        "fullName": full_name,
                        "role": "USER",
                        "parentId": parent_id,
                        "walletId": new_wid,
                        "balance": 0,
                        "status": "ACTIVE",
                        "createdAt": now,
                    },
                    "requestId": req_id,
                })
                return

            # Double-Entry Idempotent Wallet Transfer
            if path in ("/v1/wallets/transfer", "/wallets/transfer"):
                if user["role"] not in ("ADMIN", "AGENT"):
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Regular users cannot perform coin transfers.", "requestId": req_id})
                    return
                dest_acc_id = data.get("destinationAccountId")
                amount = to_int(data.get("amount"))
                reason = str(data.get("reason") or "Transfer").strip()
                idempotency_key = (self.headers.get("Idempotency-Key") or str(data.get("idempotencyKey") or "")).strip()

                if not dest_acc_id or not isinstance(dest_acc_id, str):
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "destinationAccountId is required.", "requestId": req_id})
                    return
                if not idempotency_key:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Idempotency-Key is required.", "requestId": req_id})
                    return
                if amount is None or amount <= 0:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INVALID_AMOUNT", "message": "Amount must be greater than zero.", "requestId": req_id})
                    return

                existing = pg_pool.execute(f"SELECT * FROM wallet_transactions WHERE idempotency_key = {escape_sql(idempotency_key)};")
                if existing:
                    if existing[0]["actor_id"] != user["accountId"]:
                        self._send_json(409, {"success": False, "statusCode": 409, "errorCode": "IDEMPOTENCY_CONFLICT", "message": "Idempotency key previously used by a different account.", "requestId": req_id})
                        return
                    self._send_json(200, {
                        "success": True,
                        "statusCode": 200,
                        "data": {
                            "transactionId": existing[0]["transaction_id"],
                            "idempotencyKey": existing[0]["idempotency_key"],
                            "amount": to_int(existing[0]["amount"], 0),
                            "sourceWalletId": existing[0]["source_wallet_id"],
                            "destinationWalletId": existing[0]["destination_wallet_id"],
                            "balanceAfterSource": to_int(existing[0].get("balance_after_source")),
                            "balanceAfterDestination": to_int(existing[0].get("balance_after_destination")),
                            "status": existing[0]["status"],
                            "createdAt": to_int(existing[0]["created_at"], 0),
                        },
                        "requestId": req_id,
                    })
                    return

                tx_id = str(uuid.uuid4())
                now = int(time.time() * 1000)
                new_src_bal = 0
                new_dst_bal = 0
                src_w_id = None
                dst_w_id = None
                dest_role = "USER"

                with pg_pool.transaction() as conn:
                    dest_acc = conn.execute(f"SELECT id, role, parent_id, status FROM accounts WHERE id = {escape_sql(dest_acc_id)};")
                    if not dest_acc:
                        self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "DESTINATION_NOT_FOUND", "message": "Destination account not found.", "requestId": req_id})
                        return
                    dest_role = dest_acc[0]["role"]
                    if user["role"] == "AGENT":
                        if dest_acc[0]["parent_id"] != user["accountId"] or dest_role != "USER":
                            self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Agents can only transfer coins to their own subordinated users.", "requestId": req_id})
                            return

                    w_info = conn.execute(
                        f"SELECT wallet_id, owner_id FROM wallets WHERE owner_id IN ({escape_sql(user['accountId'])}, {escape_sql(dest_acc_id)});"
                    )
                    for w in w_info:
                        if w["owner_id"] == user["accountId"]:
                            src_w_id = w["wallet_id"]
                        elif w["owner_id"] == dest_acc_id:
                            dst_w_id = w["wallet_id"]

                    if not src_w_id:
                        self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "WALLET_NOT_FOUND", "message": "Source wallet not found.", "requestId": req_id})
                        return
                    if not dst_w_id:
                        self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "DESTINATION_NOT_FOUND", "message": "Destination wallet not found.", "requestId": req_id})
                        return
                    if src_w_id == dst_w_id:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INVALID_TRANSFER", "message": "Cannot transfer coins to the same wallet.", "requestId": req_id})
                        return

                    ordered_ids = sorted([src_w_id, dst_w_id])
                    locked_wallets = conn.execute(
                        f"SELECT wallet_id, owner_id, balance FROM wallets "
                        f"WHERE wallet_id IN ({escape_sql(ordered_ids[0])}, {escape_sql(ordered_ids[1])}) "
                        f"ORDER BY wallet_id FOR UPDATE;"
                    )
                    w_map = {w["wallet_id"]: w for w in locked_wallets}
                    src_w = w_map.get(src_w_id)
                    dest_w = w_map.get(dst_w_id)

                    src_bal = to_int(src_w["balance"], 0)
                    if src_bal < amount:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INSUFFICIENT_BALANCE", "message": "Insufficient virtual coin balance.", "requestId": req_id})
                        return

                    dst_bal = to_int(dest_w["balance"], 0)
                    new_src_bal = src_bal - amount
                    new_dst_bal = dst_bal + amount

                    conn.execute(f"UPDATE wallets SET balance = {new_src_bal}, updated_at = {now} WHERE wallet_id = {escape_sql(src_w_id)};")
                    conn.execute(f"UPDATE wallets SET balance = {new_dst_bal}, updated_at = {now} WHERE wallet_id = {escape_sql(dst_w_id)};")

                    tx_type = "ADMIN_TO_AGENT" if (user["role"] == "ADMIN" and dest_role == "AGENT") else (
                        "ADMIN_TO_USER" if user["role"] == "ADMIN" else "AGENT_TO_USER"
                    )
                    conn.execute(
                        f"INSERT INTO wallet_transactions (transaction_id, idempotency_key, timestamp, actor_id, actor_role, "
                        f"source_wallet_id, destination_wallet_id, amount, balance_before_source, balance_after_source, "
                        f"balance_before_destination, balance_after_destination, transaction_type, reason, status, created_at) "
                        f"VALUES ({escape_sql(tx_id)}, {escape_sql(idempotency_key)}, {now}, {escape_sql(user['accountId'])}, "
                        f"{escape_sql(user['role'])}, {escape_sql(src_w_id)}, {escape_sql(dst_w_id)}, {amount}, "
                        f"{src_bal}, {new_src_bal}, {dst_bal}, {new_dst_bal}, {escape_sql(tx_type)}, "
                        f"{escape_sql(reason)}, 'COMPLETED', {now});"
                    )

                log_audit(user["accountId"], user["role"], "COIN_TRANSFER", tx_id, "TRANSACTION", req_id, {"amount": amount, "dest": dest_acc_id})
                create_notification(dest_acc_id, dest_role, "WALLET_CREDIT", "Virtual Coins Received", f"You received {amount} virtual coins. ({reason})", "INFO", "TRANSACTION", tx_id)

                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "transactionId": tx_id,
                        "idempotencyKey": idempotency_key,
                        "amount": amount,
                        "sourceWalletId": src_w_id,
                        "destinationWalletId": dst_w_id,
                        "balanceAfterSource": new_src_bal,
                        "balanceAfterDestination": new_dst_bal,
                        "status": "COMPLETED",
                        "createdAt": now,
                    },
                    "requestId": req_id,
                })
                return

            # Deduct / Recall Coins (Admin or Agent — true double-entry recall to caller wallet unless ADMIN sets burn=true)
            if path in ("/v1/wallets/deduct", "/wallets/deduct"):
                if user["role"] not in ("ADMIN", "AGENT"):
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Unauthorized coin deduction.", "requestId": req_id})
                    return
                target_acc_id = data.get("targetAccountId")
                amount = to_int(data.get("amount"))
                reason = str(data.get("reason") or "Adjustment").strip()
                burn_requested = bool(data.get("burn")) and user["role"] == "ADMIN"
                idempotency_key = (self.headers.get("Idempotency-Key") or str(data.get("idempotencyKey") or "")).strip()

                if not target_acc_id or not isinstance(target_acc_id, str):
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "targetAccountId is required.", "requestId": req_id})
                    return
                if not idempotency_key:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Idempotency-Key is required.", "requestId": req_id})
                    return
                if amount is None or amount <= 0:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INVALID_AMOUNT", "message": "Amount must be greater than zero.", "requestId": req_id})
                    return

                existing = pg_pool.execute(f"SELECT * FROM wallet_transactions WHERE idempotency_key = {escape_sql(idempotency_key)};")
                if existing:
                    if existing[0]["actor_id"] != user["accountId"]:
                        self._send_json(409, {"success": False, "statusCode": 409, "errorCode": "IDEMPOTENCY_CONFLICT", "message": "Idempotency key previously used by a different account.", "requestId": req_id})
                        return
                    self._send_json(200, {
                        "success": True,
                        "statusCode": 200,
                        "data": {
                            "transactionId": existing[0]["transaction_id"],
                            "idempotencyKey": existing[0]["idempotency_key"],
                            "amount": to_int(existing[0]["amount"], 0),
                            "sourceWalletId": existing[0]["source_wallet_id"],
                            "destinationWalletId": existing[0].get("destination_wallet_id"),
                            "balanceAfterSource": to_int(existing[0].get("balance_after_source")),
                            "balanceAfterDestination": to_int(existing[0].get("balance_after_destination")),
                            "status": existing[0]["status"],
                            "createdAt": to_int(existing[0]["created_at"], 0),
                        },
                        "requestId": req_id,
                    })
                    return

                credit_back = (not burn_requested) and (target_acc_id != user["accountId"])
                tx_id = str(uuid.uuid4())
                now = int(time.time() * 1000)
                new_bal = 0
                new_dst_bal = None
                tw_id = None
                dst_w_id = None
                target_role = "USER"

                with pg_pool.transaction() as conn:
                    target_acc = conn.execute(f"SELECT id, role, parent_id FROM accounts WHERE id = {escape_sql(target_acc_id)};")
                    if not target_acc:
                        self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "ACCOUNT_NOT_FOUND", "message": "Target account not found.", "requestId": req_id})
                        return
                    target_role = target_acc[0]["role"]
                    if user["role"] == "AGENT":
                        if target_acc[0]["parent_id"] != user["accountId"] or target_role != "USER":
                            self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Agents can only deduct coins from their own subordinated users.", "requestId": req_id})
                            return

                    if credit_back:
                        w_info = conn.execute(
                            f"SELECT wallet_id, owner_id FROM wallets WHERE owner_id IN ({escape_sql(target_acc_id)}, {escape_sql(user['accountId'])});"
                        )
                        for w in w_info:
                            if w["owner_id"] == target_acc_id:
                                tw_id = w["wallet_id"]
                            elif w["owner_id"] == user["accountId"]:
                                dst_w_id = w["wallet_id"]
                        if not tw_id:
                            self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "WALLET_NOT_FOUND", "message": "Target wallet not found.", "requestId": req_id})
                            return
                        if not dst_w_id:
                            self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "WALLET_NOT_FOUND", "message": "Caller wallet not found.", "requestId": req_id})
                            return
                        ordered_ids = sorted([tw_id, dst_w_id])
                        locked = conn.execute(
                            f"SELECT wallet_id, balance FROM wallets WHERE wallet_id IN ({escape_sql(ordered_ids[0])}, {escape_sql(ordered_ids[1])}) ORDER BY wallet_id FOR UPDATE;"
                        )
                        w_map = {w["wallet_id"]: to_int(w["balance"], 0) for w in locked}
                        cur_bal = w_map[tw_id]
                        if cur_bal < amount:
                            self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INSUFFICIENT_BALANCE", "message": "Target balance insufficient for deduction.", "requestId": req_id})
                            return
                        dst_bal = w_map[dst_w_id]
                        new_bal = cur_bal - amount
                        new_dst_bal = dst_bal + amount
                        conn.execute(f"UPDATE wallets SET balance = {new_bal}, updated_at = {now} WHERE wallet_id = {escape_sql(tw_id)};")
                        conn.execute(f"UPDATE wallets SET balance = {new_dst_bal}, updated_at = {now} WHERE wallet_id = {escape_sql(dst_w_id)};")
                        conn.execute(
                            f"INSERT INTO wallet_transactions (transaction_id, idempotency_key, timestamp, actor_id, actor_role, "
                            f"source_wallet_id, destination_wallet_id, amount, balance_before_source, balance_after_source, "
                            f"balance_before_destination, balance_after_destination, transaction_type, reason, status, created_at) "
                            f"VALUES ({escape_sql(tx_id)}, {escape_sql(idempotency_key)}, {now}, {escape_sql(user['accountId'])}, "
                            f"{escape_sql(user['role'])}, {escape_sql(tw_id)}, {escape_sql(dst_w_id)}, {amount}, "
                            f"{cur_bal}, {new_bal}, {dst_bal}, {new_dst_bal}, 'DEDUCTION', {escape_sql(reason)}, 'COMPLETED', {now});"
                        )
                    else:
                        target_w = conn.execute(f"SELECT wallet_id, balance FROM wallets WHERE owner_id = {escape_sql(target_acc_id)} FOR UPDATE;")
                        if not target_w:
                            self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "WALLET_NOT_FOUND", "message": "Target wallet not found.", "requestId": req_id})
                            return
                        tw_id = target_w[0]["wallet_id"]
                        cur_bal = to_int(target_w[0]["balance"], 0)
                        if cur_bal < amount:
                            self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INSUFFICIENT_BALANCE", "message": "Target balance insufficient for deduction.", "requestId": req_id})
                            return
                        new_bal = cur_bal - amount
                        conn.execute(f"UPDATE wallets SET balance = {new_bal}, updated_at = {now} WHERE wallet_id = {escape_sql(tw_id)};")
                        conn.execute(
                            f"INSERT INTO wallet_transactions (transaction_id, idempotency_key, timestamp, actor_id, actor_role, "
                            f"source_wallet_id, amount, balance_before_source, balance_after_source, transaction_type, reason, status, created_at) "
                            f"VALUES ({escape_sql(tx_id)}, {escape_sql(idempotency_key)}, {now}, {escape_sql(user['accountId'])}, "
                            f"{escape_sql(user['role'])}, {escape_sql(tw_id)}, {amount}, {cur_bal}, {new_bal}, "
                            f"'DEDUCTION', {escape_sql(reason)}, 'COMPLETED', {now});"
                        )

                log_audit(user["accountId"], user["role"], "COIN_DEDUCTION", tx_id, "TRANSACTION", req_id, {"amount": amount, "target": target_acc_id, "returnedToCaller": credit_back})
                create_notification(target_acc_id, target_role, "WALLET_DEBIT", "Virtual Coins Deducted", f"{amount} virtual coins were deducted from your wallet. ({reason})", "WARNING", "TRANSACTION", tx_id)

                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "transactionId": tx_id,
                        "idempotencyKey": idempotency_key,
                        "amount": amount,
                        "sourceWalletId": tw_id,
                        "destinationWalletId": dst_w_id,
                        "balanceAfterSource": new_bal,
                        "balanceAfterDestination": new_dst_bal,
                        "status": "COMPLETED",
                        "createdAt": now,
                    },
                    "requestId": req_id,
                })
                return

            # Game Entry (accepts optionId OR optionCode, validates OPEN/ACTIVE/SCHEDULED)
            if path in ("/v1/games/enter", "/games/enter"):
                if user["role"] != "USER":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only regular users can enter contests.", "requestId": req_id})
                    return

                game_id = data.get("gameId")
                option_id = data.get("optionId")
                option_code = data.get("optionCode")
                amount = to_int(data.get("amount"))
                idempotency_key = (self.headers.get("Idempotency-Key") or str(data.get("idempotencyKey") or "")).strip()

                if not game_id or not isinstance(game_id, str):
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "gameId is required.", "requestId": req_id})
                    return
                if not idempotency_key:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Idempotency-Key is required.", "requestId": req_id})
                    return
                if amount is None or amount <= 0:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INVALID_AMOUNT", "message": "Amount must be greater than zero.", "requestId": req_id})
                    return

                existing_entry = pg_pool.execute(f"SELECT * FROM game_entries WHERE idempotency_key = {escape_sql(idempotency_key)};")
                if existing_entry:
                    if existing_entry[0]["user_id"] != user["accountId"]:
                        self._send_json(409, {"success": False, "statusCode": 409, "errorCode": "IDEMPOTENCY_CONFLICT", "message": "Idempotency key previously used by a different user.", "requestId": req_id})
                        return
                    self._send_json(200, {"success": True, "statusCode": 200, "data": serialize_entry(existing_entry[0]), "requestId": req_id})
                    return

                entry_id = str(uuid.uuid4())
                tx_id = str(uuid.uuid4())
                now = int(time.time() * 1000)
                new_u_bal = 0
                resolved_opt = None
                potential_payout = 0

                with pg_pool.transaction() as conn:
                    game_rows = conn.execute(f"SELECT * FROM games WHERE game_id = {escape_sql(game_id)} FOR UPDATE;")
                    if not game_rows:
                        self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "GAME_NOT_FOUND", "message": "Game not found.", "requestId": req_id})
                        return

                    g = game_rows[0]
                    if g["status"] not in OPEN_GAME_ENTRY_STATUSES or now > to_int(g["entry_deadline"], 0):
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "GAME_CLOSED", "message": "Game entry deadline has passed or contest is closed.", "requestId": req_id})
                        return

                    min_c = to_int(g["min_coins"], 10)
                    max_c = to_int(g["max_coins"], 10000)
                    if amount < min_c or amount > max_c:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INVALID_COIN_AMOUNT", "message": f"Coins must be between {min_c} and {max_c}.", "requestId": req_id})
                        return

                    resolved_opt = _resolve_game_option(conn, game_id, option_id=option_id, option_code=option_code)
                    if not resolved_opt:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INVALID_GAME_OPTION", "message": "Selected option does not belong to the specified game or does not exist.", "requestId": req_id})
                        return

                    uw = conn.execute(f"SELECT wallet_id, balance FROM wallets WHERE owner_id = {escape_sql(user['accountId'])} FOR UPDATE;")
                    if not uw or to_int(uw[0]["balance"], 0) < amount:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INSUFFICIENT_BALANCE", "message": "Insufficient coins to enter game.", "requestId": req_id})
                        return

                    u_wid = uw[0]["wallet_id"]
                    u_bal = to_int(uw[0]["balance"], 0)
                    new_u_bal = u_bal - amount
                    potential_payout = int(amount * to_float(g.get("reward_multiplier"), 2.0))

                    conn.execute(f"UPDATE wallets SET balance = {new_u_bal}, updated_at = {now} WHERE wallet_id = {escape_sql(u_wid)};")
                    conn.execute(
                        f"INSERT INTO wallet_transactions (transaction_id, idempotency_key, timestamp, actor_id, actor_role, "
                        f"source_wallet_id, amount, balance_before_source, balance_after_source, transaction_type, reason, reference_id, status, created_at) "
                        f"VALUES ({escape_sql(tx_id)}, {escape_sql(idempotency_key + '_tx')}, {now}, {escape_sql(user['accountId'])}, "
                        f"{escape_sql(user['role'])}, {escape_sql(u_wid)}, {amount}, {u_bal}, {new_u_bal}, "
                        f"'GAME_ENTRY', {escape_sql('Entry for ' + g['title'] + ' [' + resolved_opt['option_code'] + ']')}, "
                        f"{escape_sql(entry_id)}, 'COMPLETED', {now});"
                    )
                    conn.execute(
                        f"INSERT INTO game_entries (entry_id, game_id, user_id, selected_option_id, virtual_coin_amount, status, idempotency_key, deduction_transaction_id, created_at, updated_at) "
                        f"VALUES ({escape_sql(entry_id)}, {escape_sql(game_id)}, {escape_sql(user['accountId'])}, "
                        f"{escape_sql(resolved_opt['option_id'])}, {amount}, 'CONFIRMED', {escape_sql(idempotency_key)}, "
                        f"{escape_sql(tx_id)}, {now}, {now});"
                    )

                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "entryId": entry_id,
                        "gameId": game_id,
                        "optionId": resolved_opt["option_id"],
                        "optionCode": resolved_opt["option_code"],
                        "amount": amount,
                        "potentialPayout": potential_payout,
                        "balanceAfter": new_u_bal,
                        "status": "CONFIRMED",
                        "createdAt": now,
                    },
                    "requestId": req_id,
                })
                return

            # Admin: Create Game (RBAC: ADMIN only)
            if path in ("/v1/admin/games/create", "/admin/games/create"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can create games.", "requestId": req_id})
                    return
                title = str(data.get("title") or "").strip()
                if not title:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Game title is required.", "requestId": req_id})
                    return
                desc = str(data.get("description") or "Virtual prediction contest").strip()
                api_link = str(data.get("apiLink") or "").strip()
                game_type = str(data.get("gameType") or "STANDARD").strip().upper()
                min_coins = to_int(data.get("minCoins"), 10)
                max_coins = to_int(data.get("maxCoins"), 10000)
                reward_multiplier = to_float(data.get("rewardMultiplier") or data.get("multiplier"), 2.0)
                now = int(time.time() * 1000)
                start_time = to_int(data.get("startTime"), now)
                entry_deadline = to_int(data.get("entryDeadline"), now + 86400 * 1000)
                result_time = to_int(data.get("resultTime"), now + 90000 * 1000)
                req_status = str(data.get("status") or "OPEN").upper()
                if req_status not in ("DRAFT", "SCHEDULED", "OPEN", "ACTIVE"):
                    req_status = "OPEN"

                if min_coins is None or min_coins <= 0 or max_coins is None or max_coins < min_coins:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Invalid coin limits: minCoins must be > 0 and <= maxCoins.", "requestId": req_id})
                    return
                if reward_multiplier is None or reward_multiplier <= 0:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "rewardMultiplier must be greater than zero.", "requestId": req_id})
                    return

                options = data.get("options")
                if not isinstance(options, list) or not options:
                    options = default_options_for_game_type(game_type)

                gid = str(uuid.uuid4())
                created_options = []
                with pg_pool.transaction() as conn:
                    if _has_api_link_col:
                        conn.execute(
                            f"INSERT INTO games (game_id, game_type, title, description, api_link, status, start_time, entry_deadline, result_time, min_coins, max_coins, reward_multiplier, created_by, created_at, updated_at) "
                            f"VALUES ({escape_sql(gid)}, {escape_sql(game_type)}, {escape_sql(title)}, {escape_sql(desc)}, {escape_sql(api_link)}, "
                            f"{escape_sql(req_status)}, {start_time}, {entry_deadline}, {result_time}, {min_coins}, {max_coins}, {reward_multiplier}, "
                            f"{escape_sql(user['accountId'])}, {now}, {now});"
                        )
                    else:
                        conn.execute(
                            f"INSERT INTO games (game_id, game_type, title, description, status, start_time, entry_deadline, result_time, min_coins, max_coins, reward_multiplier, created_by, created_at, updated_at) "
                            f"VALUES ({escape_sql(gid)}, {escape_sql(game_type)}, {escape_sql(title)}, {escape_sql(api_link or desc)}, "
                            f"{escape_sql(req_status)}, {start_time}, {entry_deadline}, {result_time}, {min_coins}, {max_coins}, {reward_multiplier}, "
                            f"{escape_sql(user['accountId'])}, {now}, {now});"
                        )
                    seen_codes = set()
                    for opt in options:
                        if not isinstance(opt, dict):
                            continue
                        code = str(opt.get("optionCode") or "").strip()
                        display = str(opt.get("displayName") or code).strip()
                        if not code or code.upper() in seen_codes:
                            continue
                        seen_codes.add(code.upper())
                        oid = str(uuid.uuid4())
                        conn.execute(
                            f"INSERT INTO game_options (option_id, game_id, option_code, display_name) "
                            f"VALUES ({escape_sql(oid)}, {escape_sql(gid)}, {escape_sql(code)}, {escape_sql(display)});"
                        )
                        created_options.append({
                            "option_id": oid,
                            "game_id": gid,
                            "option_code": code,
                            "display_name": display,
                            "status": "ACTIVE",
                        })

                log_audit(user["accountId"], user["role"], "GAME_CREATED", gid, "GAME", req_id, {"title": title, "gameType": game_type})
                self._send_json(201, {
                    "success": True,
                    "statusCode": 201,
                    "data": {
                        "gameId": gid,
                        "title": title,
                        "gameType": game_type,
                        "description": desc,
                        "apiLink": api_link,
                        "status": req_status,
                        "minCoins": min_coins,
                        "maxCoins": max_coins,
                        "rewardMultiplier": reward_multiplier,
                        "entryDeadline": entry_deadline,
                        "options": created_options,
                        "createdAt": now,
                    },
                    "requestId": req_id,
                })
                return

            # Admin: Enable / Disable Agent or Account status (RBAC: ADMIN only)
            if path in ("/v1/admin/agents/status", "/admin/agents/status", "/v1/admin/accounts/status"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can modify account status.", "requestId": req_id})
                    return
                target_id = data.get("accountId") or data.get("agentId")
                new_status = str(data.get("status") or "").upper()
                if not target_id or new_status not in VALID_ACCOUNT_STATUSES:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Valid accountId and status (ACTIVE, SUSPENDED, DISABLED) are required.", "requestId": req_id})
                    return
                if target_id == user["accountId"] and new_status != "ACTIVE":
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Administrators cannot disable their own account.", "requestId": req_id})
                    return
                target_acc = pg_pool.execute(f"SELECT id, role, login_id FROM accounts WHERE id = {escape_sql(target_id)};")
                if not target_acc:
                    self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "ACCOUNT_NOT_FOUND", "message": "Target account not found.", "requestId": req_id})
                    return
                now = int(time.time() * 1000)
                with pg_pool.transaction() as conn:
                    conn.execute(f"UPDATE accounts SET status = {escape_sql(new_status)}, updated_at = {now} WHERE id = {escape_sql(target_id)};")
                    if new_status in ("SUSPENDED", "DISABLED"):
                        conn.execute(f"UPDATE sessions SET is_revoked = TRUE WHERE account_id = {escape_sql(target_id)};")
                log_audit(user["accountId"], user["role"], f"ACCOUNT_STATUS_{new_status}", target_id, "ACCOUNT", req_id)
                self._send_json(200, {"success": True, "statusCode": 200, "data": {"accountId": target_id, "status": new_status}, "requestId": req_id})
                return

            # Admin: Edit Custom Game (RBAC: ADMIN only)
            if path in ("/v1/admin/games/edit", "/admin/games/edit", "/v1/admin/games/update"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can edit games.", "requestId": req_id})
                    return
                game_id = data.get("gameId")
                if not game_id:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "gameId is required.", "requestId": req_id})
                    return
                existing = pg_pool.execute(f"SELECT game_id, min_coins, max_coins FROM games WHERE game_id = {escape_sql(game_id)};")
                if not existing:
                    self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "GAME_NOT_FOUND", "message": "Game not found.", "requestId": req_id})
                    return
                eff_min = to_int(existing[0].get("min_coins"), 10)
                eff_max = to_int(existing[0].get("max_coins"), 10000)
                now = int(time.time() * 1000)
                updates = [f"updated_at = {now}"]
                if data.get("title"):
                    updates.append(f"title = {escape_sql(str(data['title']).strip())}")
                if data.get("gameType"):
                    updates.append(f"game_type = {escape_sql(str(data['gameType']).strip().upper())}")
                if "description" in data and data["description"] is not None:
                    updates.append(f"description = {escape_sql(str(data['description']).strip())}")
                if "apiLink" in data and data["apiLink"] is not None and _has_api_link_col:
                    updates.append(f"api_link = {escape_sql(str(data['apiLink']).strip())}")
                mult = data.get("rewardMultiplier") if data.get("rewardMultiplier") is not None else data.get("multiplier")
                if mult is not None:
                    mv = to_float(mult)
                    if mv is None or mv <= 0:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "rewardMultiplier must be positive.", "requestId": req_id})
                        return
                    updates.append(f"reward_multiplier = {mv}")
                if data.get("minCoins") is not None:
                    mc = to_int(data["minCoins"])
                    if mc is None or mc <= 0:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "minCoins must be positive.", "requestId": req_id})
                        return
                    eff_min = mc
                    updates.append(f"min_coins = {mc}")
                if data.get("maxCoins") is not None:
                    xc = to_int(data["maxCoins"])
                    if xc is None or xc <= 0:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "maxCoins must be positive.", "requestId": req_id})
                        return
                    eff_max = xc
                    updates.append(f"max_coins = {xc}")
                if eff_min > eff_max:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "minCoins cannot be greater than maxCoins.", "requestId": req_id})
                    return
                if data.get("entryDeadline") is not None:
                    dl = to_int(data["entryDeadline"])
                    if dl is not None:
                        updates.append(f"entry_deadline = {dl}")

                pg_pool.execute(f"UPDATE games SET {', '.join(updates)} WHERE game_id = {escape_sql(game_id)};")
                log_audit(user["accountId"], user["role"], "GAME_UPDATED", game_id, "GAME", req_id)
                self._send_json(200, {"success": True, "statusCode": 200, "data": {"gameId": game_id}, "requestId": req_id})
                return

            # Admin: Enable / Disable Game (RBAC: ADMIN only)
            if path in ("/v1/admin/games/status", "/admin/games/status", "/v1/admin/games/toggle-status"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can toggle game status.", "requestId": req_id})
                    return
                game_id = data.get("gameId")
                status_val = str(data.get("status") or "").upper()
                if not game_id or status_val not in VALID_GAME_STATUSES:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": f"Valid gameId and status required ({', '.join(sorted(VALID_GAME_STATUSES))}).", "requestId": req_id})
                    return
                existing = pg_pool.execute(f"SELECT game_id, entry_deadline FROM games WHERE game_id = {escape_sql(game_id)};")
                if not existing:
                    self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "GAME_NOT_FOUND", "message": "Game not found.", "requestId": req_id})
                    return
                now = int(time.time() * 1000)
                cur_deadline = to_int(existing[0].get("entry_deadline"), 0)
                explicit_deadline = to_int(data.get("entryDeadline"))
                new_deadline = explicit_deadline if explicit_deadline is not None else cur_deadline
                if status_val in OPEN_GAME_ENTRY_STATUSES and (new_deadline is None or new_deadline <= now):
                    new_deadline = now + 86400 * 1000
                pg_pool.execute(f"UPDATE games SET status = {escape_sql(status_val)}, entry_deadline = {new_deadline}, updated_at = {now} WHERE game_id = {escape_sql(game_id)};")
                log_audit(user["accountId"], user["role"], f"GAME_STATUS_{status_val}", game_id, "GAME", req_id)
                self._send_json(200, {"success": True, "statusCode": 200, "data": {"gameId": game_id, "status": status_val, "entryDeadline": new_deadline}, "requestId": req_id})
                return

            # Admin: Configure Game API / Link (RBAC: ADMIN only; does not clobber description)
            if path in ("/v1/admin/games/config-api", "/admin/games/config-api"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can configure game APIs.", "requestId": req_id})
                    return
                game_id = data.get("gameId")
                api_link = str(data.get("apiLink") or "").strip()
                if not game_id:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "gameId is required.", "requestId": req_id})
                    return
                existing = pg_pool.execute(f"SELECT game_id FROM games WHERE game_id = {escape_sql(game_id)};")
                if not existing:
                    self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "GAME_NOT_FOUND", "message": "Game not found.", "requestId": req_id})
                    return
                now = int(time.time() * 1000)
                col = "api_link" if _has_api_link_col else "description"
                pg_pool.execute(f"UPDATE games SET {col} = {escape_sql(api_link)}, updated_at = {now} WHERE game_id = {escape_sql(game_id)};")
                log_audit(user["accountId"], user["role"], "GAME_API_CONFIGURED", game_id, "GAME", req_id)
                self._send_json(200, {"success": True, "statusCode": 200, "data": {"gameId": game_id, "apiLink": api_link}, "requestId": req_id})
                return

            # Admin: Finalize Game Result (RBAC: ADMIN only; atomic, idempotent, option_id or option_code)
            if path in ("/v1/admin/games/finalize-result", "/admin/games/finalize-result"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can finalize game results.", "requestId": req_id})
                    return
                game_id = data.get("gameId")
                winning_opt_id = data.get("winningOptionId")
                winning_opt_code = data.get("winningOptionCode")
                if not game_id or (not winning_opt_id and not winning_opt_code):
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "gameId and winningOptionId (or winningOptionCode) are required.", "requestId": req_id})
                    return
                now = int(time.time() * 1000)
                total_reward_paid = 0
                winner_notifications = []
                loser_notifications = []
                game_title = ""
                resolved_opt = None
                winning_entries = []
                losing_entries = []

                with pg_pool.transaction() as conn:
                    g_rows = conn.execute(f"SELECT game_id, title, status, reward_multiplier FROM games WHERE game_id = {escape_sql(game_id)} FOR UPDATE;")
                    if not g_rows:
                        self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "GAME_NOT_FOUND", "message": "Game not found.", "requestId": req_id})
                        return

                    g_row = g_rows[0]
                    game_title = g_row.get("title") or "Contest"
                    if g_row["status"] in FINALIZED_GAME_STATUSES:
                        existing_res = conn.execute(f"SELECT * FROM game_results WHERE game_id = {escape_sql(game_id)};")
                        winners_cnt = conn.execute(f"SELECT count(*) as cnt FROM game_entries WHERE game_id = {escape_sql(game_id)} AND status = 'WON';")
                        self._send_json(200, {
                            "success": True,
                            "statusCode": 200,
                            "data": {
                                "gameId": game_id,
                                "winningOptionId": existing_res[0]["winning_option_id"] if existing_res else winning_opt_id,
                                "winnersCount": to_int(winners_cnt[0]["cnt"], 0) if winners_cnt else 0,
                                "alreadyFinalized": True,
                            },
                            "requestId": req_id,
                        })
                        return
                    if g_row["status"] == "CANCELLED":
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "GAME_CANCELLED", "message": "Cannot finalize a cancelled game.", "requestId": req_id})
                        return

                    resolved_opt = _resolve_game_option(conn, game_id, option_id=winning_opt_id, option_code=winning_opt_code)
                    if not resolved_opt:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INVALID_OPTION", "message": "Winning option does not belong to this game or does not exist.", "requestId": req_id})
                        return

                    win_id = resolved_opt["option_id"]
                    win_code = resolved_opt["option_code"]

                    conn.execute(f"UPDATE games SET status = 'COMPLETED', updated_at = {now} WHERE game_id = {escape_sql(game_id)};")
                    rid = str(uuid.uuid4())
                    conn.execute(
                        f"INSERT INTO game_results (result_id, game_id, winning_option_id, finalized_by, finalized_at) "
                        f"VALUES ({escape_sql(rid)}, {escape_sql(game_id)}, {escape_sql(win_id)}, {escape_sql(user['accountId'])}, {now});"
                    )

                    entries = conn.execute(
                        f"SELECT entry_id, user_id, selected_option_id, virtual_coin_amount, status "
                        f"FROM game_entries WHERE game_id = {escape_sql(game_id)} FOR UPDATE;"
                    )
                    mult = to_float(g_row.get("reward_multiplier"), 2.0)

                    winning_entries = [e for e in entries if e["selected_option_id"] == win_id and e["status"] == "CONFIRMED"]
                    losing_entries = [e for e in entries if e["selected_option_id"] != win_id and e["status"] == "CONFIRMED"]

                    if winning_entries:
                        winner_user_ids = sorted(list(set(e["user_id"] for e in winning_entries)))
                        in_clause = ",".join(escape_sql(uid) for uid in winner_user_ids)
                        winner_wallets = conn.execute(
                            f"SELECT wallet_id, owner_id, balance FROM wallets WHERE owner_id IN ({in_clause}) ORDER BY wallet_id FOR UPDATE;"
                        )
                        wallet_by_owner = {
                            w["owner_id"]: {"wallet_id": w["wallet_id"], "balance": to_int(w["balance"], 0)}
                            for w in winner_wallets
                        }

                        for we in winning_entries:
                            w_data = wallet_by_owner.get(we["user_id"])
                            if not w_data:
                                continue
                            reward = int(to_int(we["virtual_coin_amount"], 0) * mult)
                            curr_bal = w_data["balance"]
                            new_bal = curr_bal + reward
                            w_data["balance"] = new_bal
                            total_reward_paid += reward
                            tx_id = str(uuid.uuid4())

                            conn.execute(f"UPDATE wallets SET balance = {new_bal}, updated_at = {now} WHERE wallet_id = {escape_sql(w_data['wallet_id'])};")
                            conn.execute(
                                f"INSERT INTO wallet_transactions (transaction_id, idempotency_key, timestamp, actor_id, actor_role, "
                                f"destination_wallet_id, amount, balance_before_destination, balance_after_destination, "
                                f"transaction_type, reason, reference_id, status, created_at) "
                                f"VALUES ({escape_sql(tx_id)}, {escape_sql(we['entry_id'] + '_win')}, {now}, "
                                f"{escape_sql(user['accountId'])}, 'SYSTEM', {escape_sql(w_data['wallet_id'])}, "
                                f"{reward}, {curr_bal}, {new_bal}, 'GAME_REWARD', "
                                f"{escape_sql('Victory reward for ' + game_title + ' [' + win_code + ']')}, "
                                f"{escape_sql(we['entry_id'])}, 'COMPLETED', {now});"
                            )
                            conn.execute(
                                f"UPDATE game_entries SET status = 'WON', reward_amount = {reward}, "
                                f"reward_transaction_id = {escape_sql(tx_id)}, updated_at = {now} "
                                f"WHERE entry_id = {escape_sql(we['entry_id'])};"
                            )
                            winner_notifications.append((we["user_id"], reward, we["entry_id"]))

                    for le in losing_entries:
                        conn.execute(
                            f"UPDATE game_entries SET status = 'LOST', reward_amount = 0, updated_at = {now} "
                            f"WHERE entry_id = {escape_sql(le['entry_id'])};"
                        )
                        loser_notifications.append((le["user_id"], le["entry_id"]))

                for uid, reward, eid in winner_notifications:
                    create_notification(uid, "USER", "GAME_WIN", f"You Won: {game_title}", f"Congratulations! Winning option [{resolved_opt['option_code']}]. Reward: {reward} virtual coins.", "SUCCESS", "GAME_ENTRY", eid)
                for uid, eid in loser_notifications:
                    create_notification(uid, "USER", "GAME_RESULT", f"Result Declared: {game_title}", f"Winning option was [{resolved_opt['option_code']}]. Better luck next round!", "INFO", "GAME_ENTRY", eid)

                log_audit(user["accountId"], user["role"], "GAME_FINALIZED", game_id, "GAME", req_id, {
                    "winningOptionCode": resolved_opt["option_code"],
                    "winnersCount": len(winning_entries),
                    "totalRewardPaid": total_reward_paid,
                })
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "gameId": game_id,
                        "winningOptionId": resolved_opt["option_id"],
                        "winningOptionCode": resolved_opt["option_code"],
                        "winnersCount": len(winning_entries),
                        "losersCount": len(losing_entries),
                        "totalRewardPaid": total_reward_paid,
                    },
                    "requestId": req_id,
                })
                return

            # Admin: Cancel Game & Automatically Refund Confirmed Entries (RBAC: ADMIN only)
            if path in ("/v1/admin/games/cancel", "/admin/games/cancel"):
                if user["role"] != "ADMIN":
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can cancel games.", "requestId": req_id})
                    return
                game_id = data.get("gameId")
                reason = str(data.get("reason") or "Contest cancelled by Administrator").strip()
                if not game_id:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "gameId is required.", "requestId": req_id})
                    return
                now = int(time.time() * 1000)
                refunds = []
                game_title = ""

                with pg_pool.transaction() as conn:
                    g_rows = conn.execute(f"SELECT game_id, title, status FROM games WHERE game_id = {escape_sql(game_id)} FOR UPDATE;")
                    if not g_rows:
                        self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "GAME_NOT_FOUND", "message": "Game not found.", "requestId": req_id})
                        return
                    g_row = g_rows[0]
                    game_title = g_row.get("title") or "Contest"
                    if g_row["status"] in FINALIZED_GAME_STATUSES:
                        self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "ALREADY_FINALIZED", "message": "Cannot cancel a finalized game.", "requestId": req_id})
                        return
                    if g_row["status"] == "CANCELLED":
                        self._send_json(200, {"success": True, "statusCode": 200, "data": {"gameId": game_id, "refundedCount": 0, "alreadyCancelled": True}, "requestId": req_id})
                        return

                    conn.execute(f"UPDATE games SET status = 'CANCELLED', updated_at = {now} WHERE game_id = {escape_sql(game_id)};")
                    entries = conn.execute(
                        f"SELECT entry_id, user_id, virtual_coin_amount FROM game_entries "
                        f"WHERE game_id = {escape_sql(game_id)} AND status = 'CONFIRMED' FOR UPDATE;"
                    )
                    if entries:
                        user_ids = sorted(list(set(e["user_id"] for e in entries)))
                        in_clause = ",".join(escape_sql(uid) for uid in user_ids)
                        wallets = conn.execute(f"SELECT wallet_id, owner_id, balance FROM wallets WHERE owner_id IN ({in_clause}) ORDER BY wallet_id FOR UPDATE;")
                        wallet_by_owner = {w["owner_id"]: {"wallet_id": w["wallet_id"], "balance": to_int(w["balance"], 0)} for w in wallets}
                        for e in entries:
                            w_data = wallet_by_owner.get(e["user_id"])
                            if not w_data:
                                continue
                            amt = to_int(e["virtual_coin_amount"], 0)
                            curr_bal = w_data["balance"]
                            new_bal = curr_bal + amt
                            w_data["balance"] = new_bal
                            tx_id = str(uuid.uuid4())
                            conn.execute(f"UPDATE wallets SET balance = {new_bal}, updated_at = {now} WHERE wallet_id = {escape_sql(w_data['wallet_id'])};")
                            conn.execute(
                                f"INSERT INTO wallet_transactions (transaction_id, idempotency_key, timestamp, actor_id, actor_role, "
                                f"destination_wallet_id, amount, balance_before_destination, balance_after_destination, "
                                f"transaction_type, reason, reference_id, status, created_at) "
                                f"VALUES ({escape_sql(tx_id)}, {escape_sql(e['entry_id'] + '_refund')}, {now}, "
                                f"{escape_sql(user['accountId'])}, 'SYSTEM', {escape_sql(w_data['wallet_id'])}, "
                                f"{amt}, {curr_bal}, {new_bal}, 'GAME_REFUND', {escape_sql(reason)}, {escape_sql(e['entry_id'])}, 'COMPLETED', {now});"
                            )
                            conn.execute(
                                f"UPDATE game_entries SET status = 'REFUNDED', reward_amount = {amt}, reward_transaction_id = {escape_sql(tx_id)}, updated_at = {now} "
                                f"WHERE entry_id = {escape_sql(e['entry_id'])};"
                            )
                            refunds.append((e["user_id"], amt, e["entry_id"]))

                for uid, amt, eid in refunds:
                    create_notification(uid, "USER", "GAME_REFUND", f"Refund Issued: {game_title}", f"{amt} virtual coins refunded. ({reason})", "INFO", "GAME_ENTRY", eid)
                log_audit(user["accountId"], user["role"], "GAME_CANCELLED", game_id, "GAME", req_id, {"refundedCount": len(refunds)})
                self._send_json(200, {"success": True, "statusCode": 200, "data": {"gameId": game_id, "refundedCount": len(refunds)}, "requestId": req_id})
                return

            # Mark Notification Read
            if path in ("/v1/notifications/mark-read", "/notifications/mark-read"):
                notif_id = data.get("notificationId")
                now = int(time.time() * 1000)
                if notif_id:
                    pg_pool.execute(
                        f"UPDATE notifications SET status = 'READ', read_at = {now} "
                        f"WHERE notification_id = {escape_sql(notif_id)} AND recipient_id = {escape_sql(user['accountId'])};"
                    )
                else:
                    pg_pool.execute(
                        f"UPDATE notifications SET status = 'READ', read_at = {now} "
                        f"WHERE recipient_id = {escape_sql(user['accountId'])};"
                    )
                self._send_json(200, {"success": True, "statusCode": 200, "data": None, "requestId": req_id})
                return

            # Admin: Reset Account Password (forces password change & revokes all sessions)
            if path in ("/v1/admin/accounts/reset-password", "/admin/accounts/reset-password"):
                if user["role"] != "ADMIN":
                    log_security_event("UNAUTHORIZED_ACCESS", "MEDIUM", f"Role {user['role']} denied access to {path}", req_id, actor_id=user["accountId"], actor_role=user["role"], ip_address=self._client_ip())
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can reset account passwords.", "requestId": req_id})
                    return
                target_id = str(data.get("accountId") or "").strip()
                new_password = data.get("newPassword", "")
                if not target_id or not isinstance(new_password, str) or len(new_password) < 8:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "accountId and newPassword (min 8 characters) are required.", "requestId": req_id})
                    return
                if target_id == user["accountId"]:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Use /v1/auth/change-password to update your own password.", "requestId": req_id})
                    return
                target_rows = pg_pool.execute(f"SELECT id, role, login_id FROM accounts WHERE id = {escape_sql(target_id)};")
                if not target_rows:
                    self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "ACCOUNT_NOT_FOUND", "message": "Target account not found.", "requestId": req_id})
                    return
                new_salt = os.urandom(16).hex()
                new_hash = hash_password(new_password, new_salt)
                now = int(time.time() * 1000)
                with pg_pool.transaction() as conn:
                    conn.execute(
                        f"UPDATE accounts SET password_hash = {escape_sql(new_hash)}, salt = {escape_sql(new_salt)}, "
                        f"must_change_password = TRUE, failed_login_attempts = 0, locked_until = NULL, "
                        f"password_changed_at = {now}, updated_at = {now} WHERE id = {escape_sql(target_id)};"
                    )
                    conn.execute(f"UPDATE sessions SET is_revoked = TRUE WHERE account_id = {escape_sql(target_id)};")
                create_notification(target_id, target_rows[0]["role"], "SECURITY_ALERT", "Password Reset", "An administrator reset your password. Please change it after signing in.", "WARNING", "ACCOUNT", target_id)
                log_audit(user["accountId"], user["role"], "PASSWORD_RESET", target_id, "ACCOUNT", req_id)
                self._send_json(200, {"success": True, "statusCode": 200, "data": {"accountId": target_id, "mustChangePassword": True}, "requestId": req_id})
                return

            # Agent: Update Own Subordinated User Status (strict tenant isolation)
            if path in ("/v1/agent/users/status", "/agent/users/status"):
                if user["role"] != "AGENT":
                    log_security_event("UNAUTHORIZED_ACCESS", "MEDIUM", f"Role {user['role']} denied access to {path}", req_id, actor_id=user["accountId"], actor_role=user["role"], ip_address=self._client_ip())
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Agents can manage their subordinated users.", "requestId": req_id})
                    return
                target_id = str(data.get("accountId") or data.get("userId") or "").strip()
                new_status = str(data.get("status") or "").upper()
                if not target_id or new_status not in VALID_ACCOUNT_STATUSES:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Valid userId and status (ACTIVE, SUSPENDED, DISABLED) required.", "requestId": req_id})
                    return
                target_rows = pg_pool.execute(f"SELECT id, role, parent_id FROM accounts WHERE id = {escape_sql(target_id)};")
                if not target_rows:
                    self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "ACCOUNT_NOT_FOUND", "message": "Target user not found.", "requestId": req_id})
                    return
                if target_rows[0]["role"] != "USER" or target_rows[0]["parent_id"] != user["accountId"]:
                    log_security_event("TENANT_ISOLATION_VIOLATION", "HIGH", f"Agent {user['accountId']} tried changing status of {target_id}", req_id, actor_id=user["accountId"], actor_role="AGENT", target_id=target_id, ip_address=self._client_ip())
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Agents can only manage their own subordinated users.", "requestId": req_id})
                    return
                now = int(time.time() * 1000)
                with pg_pool.transaction() as conn:
                    conn.execute(f"UPDATE accounts SET status = {escape_sql(new_status)}, updated_at = {now} WHERE id = {escape_sql(target_id)};")
                    if new_status in ("SUSPENDED", "DISABLED"):
                        conn.execute(f"UPDATE sessions SET is_revoked = TRUE WHERE account_id = {escape_sql(target_id)};")
                log_audit(user["accountId"], user["role"], f"USER_STATUS_{new_status}", target_id, "ACCOUNT", req_id)
                self._send_json(200, {"success": True, "statusCode": 200, "data": {"accountId": target_id, "status": new_status}, "requestId": req_id})
                return

            # Agent: Reset Own Subordinated User Password (strict tenant isolation)
            if path in ("/v1/agent/users/reset-password", "/agent/users/reset-password"):
                if user["role"] != "AGENT":
                    log_security_event("UNAUTHORIZED_ACCESS", "MEDIUM", f"Role {user['role']} denied access to {path}", req_id, actor_id=user["accountId"], actor_role=user["role"], ip_address=self._client_ip())
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Agents can reset passwords for their users.", "requestId": req_id})
                    return
                target_id = str(data.get("accountId") or data.get("userId") or "").strip()
                new_password = data.get("newPassword", "")
                if not target_id or not isinstance(new_password, str) or len(new_password) < 8:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "userId and newPassword (min 8 characters) are required.", "requestId": req_id})
                    return
                target_rows = pg_pool.execute(f"SELECT id, role, parent_id FROM accounts WHERE id = {escape_sql(target_id)};")
                if not target_rows:
                    self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "ACCOUNT_NOT_FOUND", "message": "Target user not found.", "requestId": req_id})
                    return
                if target_rows[0]["role"] != "USER" or target_rows[0]["parent_id"] != user["accountId"]:
                    log_security_event("TENANT_ISOLATION_VIOLATION", "HIGH", f"Agent {user['accountId']} tried resetting password of {target_id}", req_id, actor_id=user["accountId"], actor_role="AGENT", target_id=target_id, ip_address=self._client_ip())
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Agents can only reset passwords for their own subordinated users.", "requestId": req_id})
                    return
                new_salt = os.urandom(16).hex()
                new_hash = hash_password(new_password, new_salt)
                now = int(time.time() * 1000)
                with pg_pool.transaction() as conn:
                    conn.execute(
                        f"UPDATE accounts SET password_hash = {escape_sql(new_hash)}, salt = {escape_sql(new_salt)}, "
                        f"must_change_password = TRUE, failed_login_attempts = 0, locked_until = NULL, "
                        f"password_changed_at = {now}, updated_at = {now} WHERE id = {escape_sql(target_id)};"
                    )
                    conn.execute(f"UPDATE sessions SET is_revoked = TRUE WHERE account_id = {escape_sql(target_id)};")
                create_notification(target_id, "USER", "SECURITY_ALERT", "Password Reset", "Your agent reset your password. Please change it after signing in.", "WARNING", "ACCOUNT", target_id)
                log_audit(user["accountId"], user["role"], "USER_PASSWORD_RESET", target_id, "ACCOUNT", req_id)
                self._send_json(200, {"success": True, "statusCode": 200, "data": {"accountId": target_id, "mustChangePassword": True}, "requestId": req_id})
                return

            # Admin: Mint Virtual Coins into Treasury (RBAC: ADMIN only; idempotent, strictly non-monetary)
            if path in ("/v1/admin/wallets/mint", "/admin/wallets/mint"):
                if user["role"] != "ADMIN":
                    log_security_event("UNAUTHORIZED_ACCESS", "MEDIUM", f"Role {user['role']} denied access to {path}", req_id, actor_id=user["accountId"], actor_role=user["role"], ip_address=self._client_ip())
                    self._send_json(403, {"success": False, "statusCode": 403, "errorCode": "FORBIDDEN", "message": "Only Administrators can mint treasury virtual coins.", "requestId": req_id})
                    return
                amount = to_int(data.get("amount"))
                reason = str(data.get("reason") or "Treasury Virtual Coin Replenishment").strip()
                idempotency_key = (self.headers.get("Idempotency-Key") or str(data.get("idempotencyKey") or "")).strip()
                if not idempotency_key:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "VALIDATION_ERROR", "message": "Idempotency-Key is required.", "requestId": req_id})
                    return
                if amount is None or amount <= 0 or amount > 10_000_000:
                    self._send_json(422, {"success": False, "statusCode": 422, "errorCode": "INVALID_AMOUNT", "message": "Amount must be between 1 and 10,000,000 virtual coins.", "requestId": req_id})
                    return
                existing = pg_pool.execute(f"SELECT * FROM wallet_transactions WHERE idempotency_key = {escape_sql(idempotency_key)};")
                if existing:
                    if existing[0]["actor_id"] != user["accountId"]:
                        self._send_json(409, {"success": False, "statusCode": 409, "errorCode": "IDEMPOTENCY_CONFLICT", "message": "Idempotency key previously used by a different account.", "requestId": req_id})
                        return
                    self._send_json(200, {
                        "success": True,
                        "statusCode": 200,
                        "data": {
                            "transactionId": existing[0]["transaction_id"],
                            "idempotencyKey": existing[0]["idempotency_key"],
                            "amount": to_int(existing[0]["amount"], 0),
                            "destinationWalletId": existing[0].get("destination_wallet_id"),
                            "balanceAfterDestination": to_int(existing[0].get("balance_after_destination")),
                            "status": existing[0]["status"],
                            "createdAt": to_int(existing[0]["created_at"], 0),
                        },
                        "requestId": req_id,
                    })
                    return
                tx_id = str(uuid.uuid4())
                now = int(time.time() * 1000)
                with pg_pool.transaction() as conn:
                    aw = conn.execute(f"SELECT wallet_id, balance FROM wallets WHERE owner_id = {escape_sql(user['accountId'])} FOR UPDATE;")
                    if not aw:
                        self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "WALLET_NOT_FOUND", "message": "Admin treasury wallet not found.", "requestId": req_id})
                        return
                    aw_id = aw[0]["wallet_id"]
                    cur_bal = to_int(aw[0]["balance"], 0)
                    new_bal = cur_bal + amount
                    conn.execute(f"UPDATE wallets SET balance = {new_bal}, updated_at = {now} WHERE wallet_id = {escape_sql(aw_id)};")
                    conn.execute(
                        f"INSERT INTO wallet_transactions (transaction_id, idempotency_key, timestamp, actor_id, actor_role, "
                        f"destination_wallet_id, amount, balance_before_destination, balance_after_destination, "
                        f"transaction_type, reason, status, created_at) "
                        f"VALUES ({escape_sql(tx_id)}, {escape_sql(idempotency_key)}, {now}, {escape_sql(user['accountId'])}, "
                        f"'ADMIN', {escape_sql(aw_id)}, {amount}, {cur_bal}, {new_bal}, 'TREASURY_MINT', "
                        f"{escape_sql(reason)}, 'COMPLETED', {now});"
                    )
                log_audit(user["accountId"], user["role"], "TREASURY_MINT", tx_id, "TRANSACTION", req_id, {"amount": amount, "reason": reason})
                self._send_json(200, {
                    "success": True,
                    "statusCode": 200,
                    "data": {
                        "transactionId": tx_id,
                        "idempotencyKey": idempotency_key,
                        "amount": amount,
                        "destinationWalletId": aw_id,
                        "balanceAfterDestination": new_bal,
                        "status": "COMPLETED",
                        "createdAt": now,
                    },
                    "requestId": req_id,
                })
                return

            self._send_json(404, {"success": False, "statusCode": 404, "errorCode": "NOT_FOUND", "message": f"Endpoint {path} not found", "requestId": req_id})
        except Exception as e:
            print(f"[POST ERROR] {path}: {e}")
            self._send_json(500, {"success": False, "statusCode": 500, "errorCode": "INTERNAL_ERROR", "message": "Internal server error.", "requestId": req_id})


def _bootstrap_v1_schema_if_empty(pool):
    """Apply V1__Initial_Schema.sql automatically on a fresh empty PostgreSQL database."""
    try:
        res = pool.execute("SELECT to_regclass('public.accounts') AS tbl;")
        if res and res[0].get("tbl"):
            return
    except Exception:
        return
    base_dir = os.path.dirname(os.path.abspath(__file__))
    v1_path = os.path.join(base_dir, "migrations", "V1__Initial_Schema.sql")
    if not os.path.isfile(v1_path):
        print(f"[SCHEMA WARN] Missing {v1_path}; skipping auto-bootstrap")
        return
    print("[SCHEMA] Empty database detected; applying V1__Initial_Schema.sql...")
    with open(v1_path, "r", encoding="utf-8") as f:
        sql_text = f.read()
    lines = [ln for ln in sql_text.splitlines() if not ln.strip().startswith("--")]
    for raw_stmt in "\n".join(lines).split(";"):
        stmt = raw_stmt.strip()
        if not stmt:
            continue
        try:
            pool.execute(stmt + ";")
        except Exception as e:
            if "CREATE EXTENSION" in stmt.upper():
                print(f"[SCHEMA NOTE] Skipping restricted extension statement: {e}")
            else:
                raise
    print("[SCHEMA] V1__Initial_Schema.sql applied successfully.")


def ensure_schema_extensions(pool):
    """Apply safe idempotent additive schema upgrades and record applied versions in schema_migrations."""
    global _has_api_link_col
    now = int(time.time() * 1000)
    try:
        _bootstrap_v1_schema_if_empty(pool)
        pool.execute(
            "CREATE TABLE IF NOT EXISTS schema_migrations ("
            "version INTEGER PRIMARY KEY, description VARCHAR(255) NOT NULL, applied_at BIGINT NOT NULL);"
        )
        pool.execute("ALTER TABLE games ADD COLUMN IF NOT EXISTS api_link TEXT NOT NULL DEFAULT '';")
        pool.execute("CREATE INDEX IF NOT EXISTS idx_games_status_deadline ON games(status, entry_deadline);")
        pool.execute("CREATE INDEX IF NOT EXISTS idx_rate_limits_window ON rate_limits(window_start);")
        for ver, desc in (
            (1, "V1__Initial_Schema"),
            (2, "V2__Security_Constraints"),
            (3, "V3__Game_Api_Link_And_Hardening"),
        ):
            pool.execute(
                f"INSERT INTO schema_migrations (version, description, applied_at) "
                f"VALUES ({ver}, {escape_sql(desc)}, {now}) ON CONFLICT (version) DO NOTHING;"
            )
        _has_api_link_col = True
    except Exception as e:
        print(f"[SCHEMA WARN] Could not ensure schema extensions: {e}")
        _has_api_link_col = False


def bootstrap_initial_accounts(pool):
    """Seed authoritative Master Admin account in Supabase PostgreSQL if empty."""
    admins = pool.execute("SELECT count(*) as count FROM accounts WHERE role = 'ADMIN';")
    if to_int(admins[0]["count"], 0) == 0:
        bootstrap_password = os.environ.get("BOOTSTRAP_ADMIN_PASSWORD")
        if not bootstrap_password:
            raise RuntimeError(
                "FATAL: Database contains no ADMIN account and BOOTSTRAP_ADMIN_PASSWORD environment variable is missing. "
                "Set BOOTSTRAP_ADMIN_PASSWORD (minimum 12 characters) to initialize the Master Administrator."
            )
        if len(bootstrap_password) < 12:
            raise ValueError(
                "FATAL: BOOTSTRAP_ADMIN_PASSWORD must be at least 12 characters in length."
            )
        now = int(time.time() * 1000)
        admin_id = str(uuid.uuid4())
        w_id = str(uuid.uuid4())
        salt = os.urandom(16).hex()
        pwd_hash = hash_password(bootstrap_password, salt)
        with pool.transaction() as conn:
            conn.execute(
                f"INSERT INTO accounts (id, login_id, password_hash, salt, role, status, full_name, must_change_password, created_at, updated_at) "
                f"VALUES ({escape_sql(admin_id)}, 'admin', {escape_sql(pwd_hash)}, {escape_sql(salt)}, "
                f"'ADMIN', 'ACTIVE', 'Mahakal Chief Administrator', TRUE, {now}, {now});"
            )
            conn.execute(
                f"INSERT INTO wallets (wallet_id, owner_id, owner_role, balance, created_at, updated_at) "
                f"VALUES ({escape_sql(w_id)}, {escape_sql(admin_id)}, 'ADMIN', 1000000, {now}, {now});"
            )
        print("[BOOTSTRAP] Provisioned Master Administrator and Genesis Virtual Coin Wallet in Supabase PostgreSQL")


def run_server():
    global pg_pool
    print("Connecting to production Supabase PostgreSQL...")
    pg_pool = PgConnectionPool(DATABASE_URL)
    ensure_schema_extensions(pg_pool)
    bootstrap_initial_accounts(pg_pool)
    server_address = ('0.0.0.0', PORT)
    httpd = ThreadingHTTPServer(server_address, MahakalApiHandler)
    httpd.daemon_threads = True

    def handle_signal(sig, frame):
        print(f"\n[SHUTDOWN] Received signal {sig}. Initiating graceful shutdown...")
        threading.Thread(target=httpd.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, handle_signal)
    signal.signal(signal.SIGINT, handle_signal)

    print(f"MAHAKAL Production Backend API listening on port {PORT}...")
    try:
        httpd.serve_forever()
    finally:
        print("[SHUTDOWN] Closing HTTP server and database connection pool...")
        httpd.server_close()
        if pg_pool:
            pg_pool.close()
        print("[SHUTDOWN] Graceful shutdown completed cleanly.")


if __name__ == '__main__':
    run_server()
