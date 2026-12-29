"""Udawane API Lounge: parowanie, sesja, zdarzenia o reklamie, komendy."""
import json, subprocess, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

COMMANDS = []
SUBSCRIBES = []


def chunk(events):
    d = json.dumps(events) + "\n"
    return f"{len(d)}\n{d}".encode()


class Api(BaseHTTPRequestHandler):
    def reply(self, data):
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        url = urlparse(self.path)
        form = {k: v[0] for k, v in parse_qs(self.rfile.read(int(self.headers["Content-Length"])).decode()).items()}
        if url.path == "/pairing/get_screen":
            assert form["pairing_code"] == "123456789012"
            self.reply(json.dumps({"screen": {"screenId": "screen1", "name": "TV", "loungeToken": "t"}}).encode())
        elif url.path == "/pairing/get_lounge_token_batch":
            self.reply(json.dumps({"screens": [{"screenId": "screen1", "loungeToken": "t"}]}).encode())
        elif "req0__sc" in form:
            COMMANDS.append((form["req0__sc"], form.get("req0_muted", form.get("req0_newTime", form.get("req0_videoId"))),
                             form.get("req0_volume")))
            self.reply(b"ok")
        else:
            self.reply(chunk([[0, ["c", "SID1"]], [1, ["S", "G1"]]]))

    def do_GET(self):
        if "/skipSegments/" in self.path:
            self.reply(json.dumps([{"videoID": "vid00000001", "segments": [{"segment": [11.0, 40.5]}]}]).encode())
            return
        q = parse_qs(urlparse(self.path).query)
        assert q["SID"] == ["SID1"] and q["gsessionid"] == ["G1"], q
        SUBSCRIBES.append(q["AID"][0])
        if len(SUBSCRIBES) > 1:
            time.sleep(30)
            return
        self.send_response(200)
        self.end_headers()
        ad = {"adState": "1", "currentTime": "1", "isSkipEnabled": "false"}
        for events in (
            [[2, ["onVolumeChanged", {"volume": "37", "muted": "false"}]]],
            [[3, ["adPlaying", dict(ad, adTitle="reklama zażółć")]]],
            [[4, ["onAdStateChange", dict(ad, isSkipEnabled="true")]]],
            [[5, ["onAdStateChange", dict(ad, isSkipEnabled="true")]]],
            [[6, ["onStateChange", {"state": "1"}]]],
            [[7, ["nowPlaying", {"videoId": "vid00000001", "state": "1", "currentTime": "10", "duration": "100"}]]],
        ):
            self.wfile.write(chunk(events))
            self.wfile.flush()
            time.sleep(0.2)

    def log_message(self, *a):
        pass


server = ThreadingHTTPServer(("127.0.0.1", 0), Api)
server.daemon_threads = True
threading.Thread(target=server.serve_forever, daemon=True).start()
r = subprocess.run(["java", "-cp", sys.argv[1], "pl.larp.pilottv.LoungeTest",
                    f"http://127.0.0.1:{server.server_port}"], timeout=60)
print("YouTube odebrał:", COMMANDS, "AID:", SUBSCRIBES)
assert r.returncode == 0
assert COMMANDS == [("setVolume", "true", "37"), ("skipAd", None, None), ("setVolume", "false", "37"),
                    ("seekTo", "40.5", None), ("setPlaylist", "dQw4w9WgXcQ", None)], COMMANDS
assert SUBSCRIBES[:2] == ["1", "7"], SUBSCRIBES
print("REKLAMY OK")
