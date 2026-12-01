#!/data/data/com.termux/files/usr/bin/python
"""Home Server Hub - dashboard + API for the OPPO A3s home server.

Stdlib only. Serves the dashboard on PORT and exposes:
  GET  /api/stats              system stats (cpu, ram, storage, battery, net)
  GET  /api/services           service list with runit status
  POST /api/services/<n>/<op>  op = start | stop | restart
  GET  /api/services/<n>/log   last log lines
All /api routes need the dashboard password (cookie set by POST /api/login).
"""
import hashlib, hmac, http.server, json, os, re, secrets, shutil, socket
import socketserver, subprocess, threading, time, urllib.parse

HOME = os.path.expanduser("~")
BASE = os.path.join(HOME, "server")
CONF = os.path.join(BASE, "config.json")
SVC_DIR = os.path.join(os.environ.get("PREFIX", "/data/data/com.termux/files/usr"), "var", "service")
LOG_DIR = os.path.join(os.environ.get("PREFIX", "/data/data/com.termux/files/usr"), "var", "log", "sv")
STARTED = time.time()

with open(CONF) as f:
    CFG = json.load(f)
PORT = int(CFG.get("port", 8080))
_SECRET_FILE = os.path.join(BASE, ".session_secret")
if not os.path.exists(_SECRET_FILE):  # persistent, so logins survive hub restarts
    with open(_SECRET_FILE, "w") as f:
        f.write(secrets.token_hex(16))
    os.chmod(_SECRET_FILE, 0o600)
with open(_SECRET_FILE) as f:
    SESSION_SECRET = f.read().strip()

# ---------------------------------------------------------------- stats ----
_cpu_prev = None
_hist = {"cpu": [], "ram": [], "temp": []}
_battery = {"ts": 0, "data": None}
_lock = threading.Lock()


def read(path, default=""):
    try:
        with open(path) as f:
            return f.read()
    except Exception:
        return default


def cpu_percent():
    """Use /proc/stat when readable, else fall back to `top`."""
    global _cpu_prev
    line = read("/proc/stat").split("\n", 1)[0]
    if line.startswith("cpu "):
        v = [int(x) for x in line.split()[1:]]
        idle, total = v[3] + v[4], sum(v)
        prev, _cpu_prev = _cpu_prev, (idle, total)
        if prev and total != prev[1]:
            return round(100 * (1 - (idle - prev[0]) / (total - prev[1])), 1)
        return 0.0
    try:
        pass
    except Exception:
        pass
    # Android 8 blocks /proc/stat for apps: estimate load from core clock vs max clock
    cur, mx = [], []
    for i in range(16):
        c = read(f"/sys/devices/system/cpu/cpu{i}/cpufreq/scaling_cur_freq").strip()
        x = read(f"/sys/devices/system/cpu/cpu{i}/cpufreq/cpuinfo_max_freq").strip()
        n = read(f"/sys/devices/system/cpu/cpu{i}/cpufreq/cpuinfo_min_freq").strip()
        if c and x:
            lo = int(n) if n else 0
            cur.append(max(0, int(c) - lo)); mx.append(max(1, int(x) - lo))
    if cur:
        return round(100 * sum(cur) / sum(mx), 1)
    return None


def cpu_freqs():
    out = []
    for i in range(16):
        f = read(f"/sys/devices/system/cpu/cpu{i}/cpufreq/scaling_cur_freq").strip()
        if not f:
            if not os.path.exists(f"/sys/devices/system/cpu/cpu{i}"):
                break
            out.append(0)
        else:
            out.append(int(f) // 1000)
    return out


def meminfo():
    m = {}
    for ln in read("/proc/meminfo").splitlines():
        k, _, v = ln.partition(":")
        m[k] = int(v.split()[0]) * 1024 if v.strip() else 0
    total, avail = m.get("MemTotal", 0), m.get("MemAvailable", 0)
    return {"total": total, "used": total - avail, "swap_total": m.get("SwapTotal", 0),
            "swap_used": m.get("SwapTotal", 0) - m.get("SwapFree", 0)}


def disk(path):
    try:
        st = os.statvfs(path)
        total, free = st.f_blocks * st.f_frsize, st.f_bavail * st.f_frsize
        return {"total": total, "used": total - free, "free": free}
    except Exception:
        return None


def battery():
    now = time.time()
    # every 5 min: frequent Termux:API calls make ColorOS's battery guard flag Termux
    if now - _battery["ts"] > 300 and shutil.which("termux-battery-status"):
        try:
            out = subprocess.run(["termux-battery-status"], capture_output=True, text=True, timeout=8).stdout
            _battery["data"] = json.loads(out)
        except Exception:
            pass
        _battery["ts"] = now
    return _battery["data"]


def thermal():
    temps = []
    for z in range(40):
        t = read(f"/sys/class/thermal/thermal_zone{z}/temp").strip()
        typ = read(f"/sys/class/thermal/thermal_zone{z}/type").strip()
        if t.lstrip("-").isdigit():
            v = int(t)
            v = v / 1000 if v > 1000 else v
            if 10 < v < 120 and re.search(r"cpu|tsens|apc|xo|pa", typ, re.I):
                temps.append(v)
    return round(max(temps), 1) if temps else None


def lan_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))
        return s.getsockname()[0]
    except Exception:
        return "127.0.0.1"
    finally:
        s.close()


def sys_uptime():
    up = read("/proc/uptime").split()
    if up:
        return float(up[0])
    try:
        return time.clock_gettime(time.CLOCK_BOOTTIME)
    except Exception:
        return None


def sampler():
    while True:
        c, r = cpu_percent(), meminfo()
        t = thermal()
        with _lock:
            for k, v in (("cpu", c), ("ram", round(100 * r["used"] / max(r["total"], 1), 1)), ("temp", t)):
                _hist[k].append(v)
                del _hist[k][:-60]
        time.sleep(5)


def stats():
    b = battery() or {}
    with _lock:
        hist = {k: list(v) for k, v in _hist.items()}
    return {
        "host": CFG.get("name", "OPPO A3s"), "ip": lan_ip(), "time": time.time(),
        "uptime": sys_uptime(), "hub_uptime": time.time() - STARTED,
        "cpu": hist["cpu"][-1] if hist["cpu"] else None, "cores": cpu_freqs(),
        "load": read("/proc/loadavg").split()[:3],
        "ram": meminfo(), "storage": disk(HOME), "shared": disk("/storage/emulated/0"),
        "temp": hist["temp"][-1] if hist["temp"] else battery_temp(b),
        "battery": {"pct": b.get("percentage"), "status": b.get("status"),
                    "plugged": b.get("plugged"), "temp": b.get("temperature"), "health": b.get("health")},
        "history": hist,
        "update": update_status(),
    }


def update_status():
    try:
        with open(os.path.join(BASE, "update-status.json")) as f:
            return json.load(f)
    except Exception:
        return None


def battery_temp(b):
    return b.get("temperature") if b else None

# ------------------------------------------------------------- services ----

def services():
    out = []
    for s in CFG.get("services", []):
        d = os.path.join(SVC_DIR, s["id"])
        st = {"state": "missing"}
        if os.path.isdir(d):
            r = subprocess.run(["sv", "status", d], capture_output=True, text=True).stdout
            st["state"] = "up" if r.startswith("run:") else ("down" if r.startswith("down:") else "unknown")
            m = re.search(r"\(pid (\d+)\) (\d+)s", r)
            if m:
                st["pid"], st["since"] = int(m.group(1)), int(m.group(2))
        out.append({**s, **st})
    return out


def svc_action(sid, op):
    if sid not in {s["id"] for s in CFG.get("services", [])}:
        return False, "unknown service"
    cmd = {"start": "up", "stop": "down", "restart": "restart"}.get(op)
    if not cmd:
        return False, "bad op"
    r = subprocess.run(["sv", cmd, os.path.join(SVC_DIR, sid)], capture_output=True, text=True)
    return r.returncode == 0, (r.stdout + r.stderr).strip()


def svc_log(sid, n=80):
    if sid not in {s["id"] for s in CFG.get("services", [])}:
        return ""
    p = os.path.join(LOG_DIR, sid, "current")
    lines = read(p).splitlines()
    return "\n".join(lines[-n:])

# ----------------------------------------------------------------- http ----

def token():
    return hmac.new(SESSION_SECRET.encode(), CFG["password_hash"].encode(), hashlib.sha256).hexdigest()


class Handler(http.server.BaseHTTPRequestHandler):
    server_version = "HomeHub/1.0"

    def log_message(self, *a):
        pass

    def send(self, code, body, ctype="application/json", headers=None):
        data = body if isinstance(body, bytes) else (json.dumps(body) if ctype == "application/json" else body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def authed(self):
        c = self.headers.get("Cookie", "")
        m = re.search(r"hub=([0-9a-f]+)", c)
        return bool(m) and hmac.compare_digest(m.group(1), token())

    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        if path in ("/", "/index.html"):
            with open(os.path.join(BASE, "index.html"), "rb") as f:
                return self.send(200, f.read(), "text/html; charset=utf-8")
        if path == "/api/me":
            return self.send(200, {"authed": self.authed(), "name": CFG.get("name")})
        if not path.startswith("/api/"):
            return self.send(404, {"error": "not found"})
        if not self.authed():
            return self.send(401, {"error": "login required"})
        if path == "/api/stats":
            return self.send(200, stats())
        if path == "/api/services":
            return self.send(200, services())
        m = re.fullmatch(r"/api/services/([\w-]+)/log", path)
        if m:
            return self.send(200, {"log": svc_log(m.group(1))})
        self.send(404, {"error": "not found"})

    def do_POST(self):
        path = urllib.parse.urlparse(self.path).path
        n = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(min(n, 4096)) if n else b""
        if path == "/api/login":
            try:
                pw = json.loads(body or b"{}").get("password", "")
            except Exception:
                pw = ""
            h = hashlib.sha256((CFG["salt"] + pw).encode()).hexdigest()
            if hmac.compare_digest(h, CFG["password_hash"]):
                return self.send(200, {"ok": True}, headers={
                    "Set-Cookie": f"hub={token()}; Path=/; HttpOnly; SameSite=Strict; Max-Age=2592000"})
            time.sleep(1)
            return self.send(401, {"ok": False})
        if path == "/api/logout":
            return self.send(200, {"ok": True}, headers={"Set-Cookie": "hub=; Path=/; Max-Age=0"})
        if not self.authed():
            return self.send(401, {"error": "login required"})
        m = re.fullmatch(r"/api/services/([\w-]+)/(start|stop|restart)", path)
        if m:
            ok, msg = svc_action(m.group(1), m.group(2))
            return self.send(200 if ok else 400, {"ok": ok, "msg": msg})
        self.send(404, {"error": "not found"})


class Server(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


if __name__ == "__main__":
    threading.Thread(target=sampler, daemon=True).start()
    print(f"Home Hub on http://{lan_ip()}:{PORT}", flush=True)
    Server(("0.0.0.0", PORT), Handler).serve_forever()
