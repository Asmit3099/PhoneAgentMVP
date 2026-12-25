"""
Tiny local forwarder: lets Claude Code on this laptop talk to the phone's MCP server as http://localhost:<port>/mcp.

Claude Code refuses to send OAuth credentials to a non-HTTPS token endpoint unless it is localhost, and the phone's
address is a plain-http Wi-Fi IP. This listens on 127.0.0.1 only and passes every request to the phone unchanged,
including the Host header, so the phone writes localhost URLs into its OAuth metadata.

Usage:  python phone_forwarder.py <phone-ip>[:8765] [--port 8765]
Stop with Ctrl+C. Nothing is stored or logged except one line per request (method, path, status).
"""
import argparse, http.client, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOP = {"connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te", "trailers",
       "transfer-encoding", "upgrade", "content-length"}


def make_handler(phone_host, phone_port):
    class H(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *a):  # quiet default log; we print our own line
            pass

        def _body(self):
            if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
                out = b""
                while True:
                    n = int(self.rfile.readline().split(b";")[0].strip() or b"0", 16)
                    if n == 0:
                        while self.rfile.readline().strip():
                            pass
                        return out
                    out += self.rfile.read(n)
                    self.rfile.readline()
            n = int(self.headers.get("Content-Length") or 0)
            return self.rfile.read(n) if n else b""

        def _forward(self):
            body = self._body()
            headers = {k: v for k, v in self.headers.items() if k.lower() not in HOP}  # Host is kept as sent
            headers["Connection"] = "close"
            if body:
                headers["Content-Length"] = str(len(body))
            try:
                c = http.client.HTTPConnection(phone_host, phone_port, timeout=75)  # phone may wait 60 s for an Allow tap
                c.request(self.command, self.path, body=body or None, headers=headers)
                r = c.getresponse()
                data = r.read()
                self.send_response(r.status)
                for k, v in r.getheaders():
                    if k.lower() not in HOP:
                        self.send_header(k, v)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)
                print(f"{self.command} {self.path.split('?')[0]} -> {r.status}", flush=True)
            except Exception as e:
                msg = f"Phone unreachable at {phone_host}:{phone_port}: {e}".encode()
                self.send_response(502)
                self.send_header("Content-Type", "text/plain")
                self.send_header("Content-Length", str(len(msg)))
                self.end_headers()
                self.wfile.write(msg)
                print(f"{self.command} {self.path.split('?')[0]} -> 502 ({e})", flush=True)

        do_GET = do_POST = do_PUT = do_DELETE = do_OPTIONS = do_HEAD = _forward

    return H


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("phone", help="phone Wi-Fi address shown in the app, e.g. 192.168.31.67 or 192.168.31.67:8765")
    ap.add_argument("--port", type=int, default=8765, help="local port (default 8765)")
    a = ap.parse_args()
    host, _, p = a.phone.partition(":")
    srv = ThreadingHTTPServer(("127.0.0.1", a.port), make_handler(host, int(p or 8765)))
    print(f"Forwarding http://localhost:{a.port}  ->  http://{host}:{p or 8765}   (Ctrl+C to stop)", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    sys.exit(main())
