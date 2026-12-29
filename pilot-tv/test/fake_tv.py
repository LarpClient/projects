"""Udawany telewizor Samsung: REST na HTTP i pilot na wss."""
import base64, hashlib, json, os, socket, ssl, struct, subprocess, sys, tempfile, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOG = []
MUTE = ["0"]


class Rest(BaseHTTPRequestHandler):
    def do_GET(self):
        body = json.dumps({"device": {"name": "Fake Q6", "wifiMac": "aa:bb:cc:dd:ee:ff"}}).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if "RenderingControl" in self.path:
            body = self.rfile.read(int(self.headers["Content-Length"])).decode()
            if "SetMute" in body:
                MUTE[0] = body.split("<DesiredMute>")[1][0]
            out = f"<CurrentMute>{MUTE[0]}</CurrentMute>".encode()
            self.send_response(200)
            self.send_header("Content-Length", str(len(out)))
            self.end_headers()
            self.wfile.write(out)
            return
        LOG.append("launch " + self.path.rsplit("/", 1)[1])
        self.send_response(200)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def log_message(self, *a):
        pass


def recv(f, n):
    b = f.read(n)
    if len(b) < n:
        raise EOFError
    return b


def send(c, obj):
    d = json.dumps(obj).encode()
    head = bytes([0x81, len(d)]) if len(d) < 126 else bytes([0x81, 126]) + struct.pack(">H", len(d))
    c.sendall(head + d)


def client(ctx, raw):
    try:
        c = ctx.wrap_socket(raw, server_side=True)
        f = c.makefile("rb")
        request = f.readline().decode()
        headers = {}
        while (line := f.readline().decode().strip()):
            k, v = line.split(": ", 1)
            headers[k] = v
        assert "name=UGlsb3QgVFY=" in request, request
        accept = base64.b64encode(hashlib.sha1((headers["Sec-WebSocket-Key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
        c.sendall(f"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {accept}\r\n\r\n".encode())
        send(c, {"event": "ms.channel.connect", "data": {"token": "12345678"}})
        while True:
            a, b = recv(f, 2)
            n = b & 127
            if n == 126:
                n = struct.unpack(">H", recv(f, 2))[0]
            assert b & 128, "klient musi maskować"
            mask = recv(f, 4)
            data = bytes(x ^ mask[i % 4] for i, x in enumerate(recv(f, n)))
            p = json.loads(data)["params"]
            if p.get("event") == "ed.installedApp.get":
                send(c, {"event": "ed.installedApp.get", "data": {"data": [
                    {"appId": "111299001912", "name": "YouTube"}, {"appId": "x.cda", "name": "CDA"}]}})
                continue
            if p.get("DataOfCmd") == "DROP":
                c.shutdown(socket.SHUT_RDWR)
                return
            if p["TypeOfRemote"] == "ProcessMouseDevice":
                LOG.append(f"move {p['Position']['x']} {p['Position']['y']}")
            elif p["TypeOfRemote"] == "SendInputString":
                LOG.append("text " + base64.b64decode(p["Cmd"]).decode())
            elif p["TypeOfRemote"] == "SendRemoteKey":
                assert p["Cmd"] == "Click"
                LOG.append(p["DataOfCmd"])
    except (EOFError, OSError):
        pass


def main():
    d = tempfile.mkdtemp()
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1", "-subj", "/CN=tv",
                    "-keyout", d + "/k", "-out", d + "/c"], check=True, capture_output=True)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(d + "/c", d + "/k")
    rest = ThreadingHTTPServer(("127.0.0.1", 0), Rest)
    threading.Thread(target=rest.serve_forever, daemon=True).start()
    ws = socket.create_server(("127.0.0.1", 0))

    def accept():
        while True:
            threading.Thread(target=client, args=(ctx, ws.accept()[0]), daemon=True).start()

    threading.Thread(target=accept, daemon=True).start()
    r = subprocess.run(["java", "-cp", sys.argv[1], "pl.larp.pilottv.ProtocolTest",
                        str(ws.getsockname()[1]), str(rest.server_port)], timeout=60)
    print("TV odebrał:", LOG)
    assert r.returncode == 0
    assert LOG == ["KEY_VOLUP", "text zażółć", "launch 111299001912", "KEY_HOME", "move 12 -7"], LOG
    print("WSZYSTKO OK")


main()
