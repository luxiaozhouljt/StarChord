"""Local WebDAV fixtures. Only a full scan visits /music/ in the named account scenario."""

import base64
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Event, Lock, Thread


TITLES = ("Alpha", "Bravo", "Cedar", "Delta")
USERS = {"A": "scFixtureOne", "B": "scFixtureTwo"}


def listing(paths):
    entries = []
    for path in paths:
        kind = "<D:collection/>" if path.endswith("/") else ""
        entries.append(f"""<D:response><D:href>{path}</D:href><D:propstat><D:prop>
            <D:resourcetype>{kind}</D:resourcetype></D:prop>
            <D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>""")
    return ('<D:multistatus xmlns:D="DAV:">' + "".join(entries) + '</D:multistatus>').encode()


class Catalog(ThreadingHTTPServer):
    def __init__(self, accounts, password):
        super().__init__(("127.0.0.1", 0), Handler)
        self.accounts = accounts
        self.password = password
        self.lock = Lock()
        self.requests = []
        self.errors = []
        self.pending = Event()
        self.release = Event()
        self.phase = "initial"
        self.owner = "A" if accounts else None

    def stage(self, phase, owner=None):
        with self.lock:
            self.phase = phase
            if owner:
                self.owner = owner

    def record(self, header, kind):
        with self.lock:
            expected = None
            if self.owner:
                token = (USERS[self.owner] + ":" + self.password).encode()
                expected = "Basic " + base64.b64encode(token).decode()
            if header != expected:
                self.errors.append(f"Unexpected account during {self.phase}")
                return False, False
            self.requests.append((self.phase, self.owner, kind))
            return True, self.phase == "return" and kind == "scan"

    def check(self):
        if self.errors:
            raise AssertionError(self.errors)
        if not self.accounts:
            return {}
        counts = {}
        for phase, total in (("initial", 1), ("remove-delta", 0), ("remove-bravo", 0),
                             ("other", 1), ("return", 1), ("restart", 1)):
            scans = sum(p == phase and kind == "scan" for p, _, kind in self.requests)
            if scans != total:
                raise AssertionError(f"{phase}: expected {total} full scans, got {scans}")
            counts[phase] = scans
        return counts


class Handler(BaseHTTPRequestHandler):
    def do_PROPFIND(self):
        child = self.server.accounts and self.path == "/music/"
        if self.path != "/" and not child:
            self.send_error(404)
            return
        shallow = self.headers.get("Depth") == "0"
        kind = "probe" if shallow else "scan" if child else "root"
        accepted, hold = self.server.record(self.headers.get("Authorization"), kind)
        if not accepted:
            self.send_error(403)
            return
        paths = [self.path]
        if not shallow:
            if self.server.accounts and not child:
                paths.append("/music/")
            else:
                paths.extend(f"{self.path}{name}.mp3" for name in TITLES)
        data = listing(paths)
        self.send_response(207)
        self.send_header("Content-Type", "application/xml; charset=utf-8")
        if not hold:
            self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if hold:
            self.server.pending.set()
            # Keep the socket readable, but withhold every entry until the UI has been observed.
            for _ in range(18):
                if self.server.release.wait(5):
                    break
                self.wfile.write(b" ")
            else:
                self.server.errors.append("Timed out waiting to release catalog")
                return
        self.wfile.write(data)

    def log_message(self, format, *args):
        pass


@contextmanager
def catalog(accounts=False, password=""):
    with Catalog(accounts, password) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield server
        finally:
            server.release.set()
            server.shutdown()
            thread.join()
