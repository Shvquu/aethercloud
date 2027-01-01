"""The few calls that cloudflared makes to Cloudflare's API to create a tunnel, for tunnel.sh. Prints one line per call.

Like Cloudflare, it adds the domain of the sign-in to names that do not belong to it.
"""
import base64
import http.server
import json

DOMAIN = "example.com"
ID = "11111111-2222-4333-8444-555555555555"
tunnels = {}


class Api(http.server.BaseHTTPRequestHandler):
    def answer(self, result, status=200):
        body = json.dumps({"success": status == 200, "errors": [], "messages": [], "result": result}).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def body(self):
        return json.loads(self.rfile.read(int(self.headers["Content-Length"])))

    def do_POST(self):
        wanted = self.body()
        if wanted["name"] in tunnels:
            return self.answer(None, 409)
        tunnels[wanted["name"]] = wanted["tunnel_secret"]
        print("created", wanted["name"], flush=True)
        self.answer({"id": ID, "name": wanted["name"], "token": ""})

    def do_GET(self):
        if self.path.endswith("/token"):
            print("token", flush=True)
            secret = next(iter(tunnels.values()))
            return self.answer(base64.b64encode(json.dumps({"a": "account", "t": ID, "s": secret}).encode()).decode())
        self.answer([{"id": ID, "name": name, "created_at": "2026-01-01T00:00:00Z", "conns": []} for name in tunnels])

    def do_PUT(self):
        name = self.body()["user_hostname"]
        if name != DOMAIN and not name.endswith("." + DOMAIN):
            name += "." + DOMAIN
        print("routed", name, flush=True)
        self.answer({"cname": "new", "name": name})

    def log_message(self, *_):
        pass


http.server.HTTPServer(("127.0.0.1", 8787), Api).serve_forever()
