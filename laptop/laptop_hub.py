#!/usr/bin/env python3
"""
CardFight laptop hub.

Keep this running on your laptop. It
  1. receives your partner's photos (and videos, when they are on Wi-Fi) from phone B
     through the relay and saves them in a folder here, and
  2. forwards every new file on to your phone A, whenever phone A has CardFight open.

First run (saves your settings, so after that you can just run the script):

    python laptop_hub.py --relay wss://YOUR-RELAY.onrender.com --room YOUR-ROOM-CODE --out D:\\PhoneBackup

Needs only Python 3.8+. No extra packages.
"""
import argparse
import base64
import hashlib
import json
import os
import socket
import ssl
import struct
import sys
import threading
import time
import urllib.parse

CONFIG_FILE = os.path.join(os.path.expanduser("~"), ".cardfight_hub.json")
BAD_CHARS = '<>:"|?*\\'
APP_PREFIX = "Pictures/CardFight/"
GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


# ======================================================================
#  Minimal WebSocket client (RFC 6455) that looks like a socket
# ======================================================================

class PairTimeout(Exception):
    pass


class WsConn:
    """Connects to the relay, waits for the partner, then behaves like a connected socket."""

    def __init__(self, relay, room, link, side):
        self.relay, self.room, self.link, self.side = relay, room, link, side
        self.sock = None
        self.buf = bytearray()
        self.left = 0            # bytes still to come in the current binary frame
        self.eof = False
        self.lock = threading.Lock()
        self.timeout = None

    # ---- connect ----
    def open(self, connect_timeout=90, pair_timeout=None):
        u = urllib.parse.urlparse(self.relay)
        tls = u.scheme == "wss"
        host = u.hostname
        port = u.port or (443 if tls else 80)
        raw = socket.create_connection((host, port), connect_timeout)
        raw.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        raw.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
        if tls:
            raw = ssl.create_default_context().wrap_socket(raw, server_hostname=host)
        self.sock = raw
        self.sock.settimeout(connect_timeout)

        key = base64.b64encode(os.urandom(16)).decode()
        path = "/pipe?" + urllib.parse.urlencode({"room": self.room, "link": self.link, "side": self.side})
        self.sock.sendall(("GET %s HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                           "Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n\r\n" % (path, host, key)).encode())
        head = b""
        while b"\r\n\r\n" not in head:
            chunk = self.sock.recv(1)
            if not chunk:
                raise ConnectionError("relay closed during handshake")
            head += chunk
            if len(head) > 8192:
                raise ConnectionError("handshake too long")
        text = head.decode("latin-1")
        if " 101" not in text.split("\r\n")[0]:
            raise ConnectionError("relay refused: " + text.split("\r\n")[0])
        accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        if accept not in text:
            raise ConnectionError("bad websocket handshake")

        # wait for the partner ("paired"); relay pings keep arriving, so use a real deadline
        deadline = None if pair_timeout is None else time.time() + pair_timeout
        while True:
            if deadline is not None:
                left = deadline - time.time()
                if left <= 0:
                    self.close()
                    raise PairTimeout()
                self.sock.settimeout(min(left, 10))
            else:
                self.sock.settimeout(10)
            try:
                op, payload = self._read_control_or_data_start()
            except socket.timeout:
                continue
            if op == 0x1 and payload == b"paired":
                break
            if op == 0x8:
                raise ConnectionError("relay closed")
        self.sock.settimeout(self.timeout)

    # ---- low level reading ----
    def _need(self, n):
        while len(self.buf) < n:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise EOFError("connection closed")
            self.buf.extend(chunk)

    def _take(self, n):
        self._need(n)
        out = bytes(self.buf[:n])
        del self.buf[:n]
        return out

    def _header(self):
        b0, b1 = self._take(2)
        op = b0 & 0x0F
        if b1 & 0x80:
            raise ConnectionError("server frames must not be masked")
        ln = b1 & 0x7F
        if ln == 126:
            ln = struct.unpack(">H", self._take(2))[0]
        elif ln == 127:
            ln = struct.unpack(">Q", self._take(8))[0]
        return op, ln

    def _read_control_or_data_start(self):
        """Used while waiting for 'paired': returns (op, payload) for small frames."""
        op, ln = self._header()
        payload = self._take(ln) if ln else b""
        if op == 0x9:
            self._send_frame(0xA, payload)
        return op, payload

    # ---- socket-like API ----
    def settimeout(self, t):
        self.timeout = t
        if self.sock:
            self.sock.settimeout(t)

    def recv(self, n):
        while self.left == 0:
            if self.eof:
                return b""
            op, ln = self._header()
            if op in (0x2, 0x0):
                self.left = ln
            else:
                payload = self._take(ln) if ln else b""
                if op == 0x9:
                    self._send_frame(0xA, payload)
                elif op == 0x8:
                    self.eof = True
        take = min(n, self.left)
        if not self.buf:
            self._need(1)
        data = bytes(self.buf[:take])
        del self.buf[:len(data)]
        self.left -= len(data)
        return data

    def sendall(self, data):
        view = memoryview(data)
        for i in range(0, len(view), 32768):
            self._send_frame(0x2, bytes(view[i:i + 32768]))

    def _send_frame(self, op, payload):
        n = len(payload)
        head = bytearray([0x80 | op])
        if n < 126:
            head.append(0x80 | n)
        elif n < 65536:
            head.append(0x80 | 126)
            head += struct.pack(">H", n)
        else:
            head.append(0x80 | 127)
            head += struct.pack(">Q", n)
        mask = os.urandom(4)
        head += mask
        if n:
            m = (mask * (n // 4 + 1))[:n]
            body = (int.from_bytes(payload, "big") ^ int.from_bytes(m, "big")).to_bytes(n, "big")
        else:
            body = b""
        with self.lock:
            self.sock.sendall(bytes(head) + body)

    def close(self):
        try:
            if self.sock:
                try:
                    self._send_frame(0x8, b"")
                except Exception:
                    pass
                self.sock.close()
        except Exception:
            pass


# ======================================================================
#  The app's wire format (Java DataInput / DataOutput)
# ======================================================================

def read_exact(conn, n):
    buf = bytearray()
    while len(buf) < n:
        chunk = conn.recv(n - len(buf))
        if not chunk:
            raise EOFError("connection closed")
        buf.extend(chunk)
    return bytes(buf)


def read_utf(conn):
    (length,) = struct.unpack(">H", read_exact(conn, 2))
    raw = read_exact(conn, length).replace(b"\xc0\x80", b"\x00")
    text = raw.decode("utf-8", "surrogatepass")
    try:
        return text.encode("utf-16", "surrogatepass").decode("utf-16")
    except UnicodeError:
        return text.encode("utf-8", "replace").decode("utf-8", "replace")


def write_utf(s):
    raw = s.encode("utf-16-be", "surrogatepass")
    units = struct.unpack(">%dH" % (len(raw) // 2), raw)
    out = b"".join(chr(u).encode("utf-8", "surrogatepass") for u in units).replace(b"\x00", b"\xc0\x80")
    return struct.pack(">H", len(out)) + out


# ======================================================================
#  Safe paths
# ======================================================================

def clean(part):
    part = "".join("_" if (c in BAD_CHARS or ord(c) < 32) else c for c in part)
    part = part.strip().rstrip(". ")
    return part or "_"


def dest_path(root, rel, name):
    parts = [clean(p) for p in rel.replace("\\", "/").split("/") if p not in ("", ".", "..")]
    if parts[:2] in (["Pictures", "CardFight"], ["Movies", "CardFight"]):
        parts = parts[2:]
    path = os.path.abspath(os.path.join(root, *parts, clean(name)))
    root_abs = os.path.abspath(root)
    if os.path.commonpath([root_abs, path]) != root_abs:
        raise ValueError("path escapes the output folder")
    return path


# ======================================================================
#  Phone B -> laptop (receive one pass)
# ======================================================================

def receive_pass(conn, root):
    conn.settimeout(120)
    (total,) = struct.unpack(">q", read_exact(conn, 8))
    log("Phone B connected, announcing %.1f MB" % (total / 1e6))
    got = skipped = 0
    while True:
        rel = read_utf(conn)
        if rel == "":
            break
        name = read_utf(conn)
        size, taken = struct.unpack(">qq", read_exact(conn, 16))
        path = dest_path(root, rel, name)

        if os.path.isfile(path) and os.path.getsize(path) == size:
            conn.sendall(b"\x00")
            skipped += 1
            continue

        os.makedirs(os.path.dirname(path), exist_ok=True)
        conn.sendall(b"\x01")
        tmp = path + ".part"
        try:
            with open(tmp, "wb") as f:
                left = size
                while left > 0:
                    chunk = conn.recv(min(1 << 20, left))
                    if not chunk:
                        raise EOFError("connection closed mid-file")
                    f.write(chunk)
                    left -= len(chunk)
            os.replace(tmp, path)
        except BaseException:
            try:
                os.remove(tmp)
            except OSError:
                pass
            raise
        if taken > 0:
            try:
                os.utime(path, (taken / 1000.0, taken / 1000.0))
            except OSError:
                pass
        conn.sendall(b"\x01")
        got += 1
        if got % 25 == 0:
            log("  ...%d new files so far" % got)
    conn.sendall(b"\x01")
    log("Pass from phone B finished: %d new, %d already here" % (got, skipped))
    return got


# ======================================================================
#  Laptop -> phone A (forward what A hasn't been given yet)
# ======================================================================

class Ledger:
    """Remembers what was already forwarded to phone A, so we never ask per file over the internet."""

    def __init__(self, path):
        self.path = path
        self.keys = set()
        self.lock = threading.Lock()
        if os.path.isfile(path):
            with open(path, encoding="utf-8") as f:
                self.keys = set(line.rstrip("\n") for line in f)

    def has(self, key):
        with self.lock:
            return key in self.keys

    def add(self, key):
        with self.lock:
            if key not in self.keys:
                self.keys.add(key)
                with open(self.path, "a", encoding="utf-8") as f:
                    f.write(key + "\n")


def list_unforwarded(root, ledger):
    items = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if not d.startswith(".")]
        for fn in filenames:
            if fn.startswith(".") or fn.endswith(".part"):
                continue
            path = os.path.join(dirpath, fn)
            sub = os.path.relpath(dirpath, root).replace(os.sep, "/")
            sub = "" if sub == "." else sub + "/"
            key = "%s%s|%d" % (sub, fn, os.path.getsize(path))
            if ledger.has(key):
                continue
            st = os.stat(path)
            items.append((path, APP_PREFIX + sub, fn, st.st_size, int(st.st_mtime * 1000), key))
    items.sort(key=lambda it: os.path.getmtime(it[0]))
    return items


def send_pass(conn, items, ledger):
    conn.settimeout(120)
    conn.sendall(struct.pack(">q", sum(it[3] for it in items)))
    sent = 0
    for path, rel, name, size, taken, key in items:
        conn.sendall(write_utf(rel) + write_utf(name) + struct.pack(">qq", size, taken))
        if read_exact(conn, 1)[0] == 1:
            with open(path, "rb") as f:
                left = size
                while left > 0:
                    chunk = f.read(min(256 * 1024, left))
                    if not chunk:
                        raise EOFError("file shrank: " + path)
                    conn.sendall(chunk)
                    left -= len(chunk)
            read_exact(conn, 1)
            sent += 1
        ledger.add(key)
    conn.sendall(write_utf(""))
    read_exact(conn, 1)
    log("Forwarded %d file(s) to phone A" % sent)


# ======================================================================
#  The two background workers
# ======================================================================

class Hub:
    def __init__(self, relay, room, root):
        self.relay, self.room, self.root = relay, room, root
        self.ledger = Ledger(os.path.join(root, ".cardfight_forwarded.txt"))
        self.wake = threading.Event()

    def listen_for_phone_b(self):
        delay = 5
        while True:
            conn = WsConn(self.relay, self.room, "up", "l")
            try:
                conn.open(pair_timeout=None)       # waits here until phone B shows up
                delay = 5
                receive_pass(conn, self.root)
                self.wake.set()
            except (EOFError, OSError, ConnectionError) as e:
                log("Waiting for phone B... (%s)" % (e,))
                time.sleep(delay)
                delay = min(delay * 2, 60)
            except Exception as e:
                log("Problem receiving: %r" % (e,))
                time.sleep(5)
            finally:
                conn.close()

    def forward_to_phone_a(self):
        self.wake.set()                            # look once at start-up
        while True:
            self.wake.wait(timeout=180)
            self.wake.clear()
            items = list_unforwarded(self.root, self.ledger)
            if not items:
                continue
            log("%d file(s) waiting to go to phone A" % len(items))
            conn = WsConn(self.relay, self.room, "down", "l")
            try:
                conn.open(pair_timeout=600)        # wait for phone A to have CardFight open
                send_pass(conn, items, self.ledger)
                self.wake.set()                    # in case more arrived meanwhile
            except PairTimeout:
                log("Phone A is not online; will try again")
                time.sleep(30)
                self.wake.set()
            except (EOFError, OSError, ConnectionError) as e:
                log("Forwarding interrupted (%s); will resume" % (e,))
                time.sleep(15)
                self.wake.set()
            except Exception as e:
                log("Problem forwarding: %r" % (e,))
                time.sleep(15)
                self.wake.set()
            finally:
                conn.close()


def main():
    saved = {}
    if os.path.isfile(CONFIG_FILE):
        try:
            with open(CONFIG_FILE, encoding="utf-8") as f:
                saved = json.load(f)
        except (OSError, ValueError):
            pass

    ap = argparse.ArgumentParser(description="CardFight laptop hub")
    ap.add_argument("--relay", default=saved.get("relay"), help="e.g. wss://your-relay.onrender.com")
    ap.add_argument("--room", default=saved.get("room"), help="the secret room code from the app")
    ap.add_argument("--out", default=saved.get("out") or os.path.join(os.path.expanduser("~"), "PhoneBackup"),
                    help="folder to keep the photos in")
    args = ap.parse_args()

    if not args.relay or not args.room:
        sys.exit("Need --relay and --room the first time, for example:\n"
                 "  python laptop_hub.py --relay wss://YOUR-RELAY.onrender.com --room YOUR-ROOM-CODE")
    if len(args.room) < 12:
        sys.exit("The room code must be at least 12 characters.")

    try:
        with open(CONFIG_FILE, "w", encoding="utf-8") as f:
            json.dump({"relay": args.relay, "room": args.room, "out": args.out}, f)
    except OSError:
        pass

    root = os.path.abspath(args.out)
    os.makedirs(root, exist_ok=True)
    log("Relay: %s" % args.relay)
    log("Saving to %s" % root)

    hub = Hub(args.relay, args.room, root)
    threading.Thread(target=hub.listen_for_phone_b, daemon=True).start()
    threading.Thread(target=hub.forward_to_phone_a, daemon=True).start()
    log("Hub running. Leave this window open.")
    while True:
        time.sleep(3600)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
