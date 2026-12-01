#!/data/data/com.termux/files/usr/bin/bash
# Home server setup for Termux. Usage: bash setup.sh <dashboard-password>
set -e
PW="$1"; [ -n "$PW" ] || { echo "usage: setup.sh <password>"; exit 1; }
SV="$PREFIX/var/service"
mkdir -p ~/server ~/projects ~/files ~/.termux/boot ~/bin

echo "== packages"
yes | pkg upgrade -y -o Dpkg::Options::=--force-confnew >/dev/null
pkg install -y python nodejs-lts termux-services termux-api dufs proot-distro git \
  clang make binutils pkg-config procps curl nano htop >/dev/null

echo "== config"
SALT=$(python -c 'import secrets;print(secrets.token_hex(8))')
HASH=$(python -c "import hashlib,sys;print(hashlib.sha256(('$SALT'+sys.argv[1]).encode()).hexdigest())" "$PW")
cat > ~/server/config.json <<EOF
{
  "name": "OPPO A3s Home Server",
  "port": 8080,
  "salt": "$SALT",
  "password_hash": "$HASH",
  "services": [
    {"id":"hub","name":"Dashboard","desc":"This page (Python)","icon":"hub","port":8080,"locked":true},
    {"id":"sshd","name":"SSH server","desc":"Remote shell, key login only","icon":"ssh","port":8022,"locked":true},
    {"id":"files","name":"File server","desc":"Browse, upload & download (dufs) · ~/files","icon":"files","port":5000,"web":true},
    {"id":"hello","name":"Sample Python app","desc":"~/projects/hello · template for your projects","icon":"python","port":8000,"web":true}
  ]
}
EOF
chmod 600 ~/server/config.json

mksvc() { # name, run-command, [autostart=1]
  local d="$SV/$1"; mkdir -p "$d/log"
  printf '#!/data/data/com.termux/files/usr/bin/sh\nexec 2>&1\n%s\n' "$2" > "$d/run"; chmod +x "$d/run"
  ln -sf "$PREFIX/share/termux-services/svlogger" "$d/log/run"
  if [ "${3:-1}" = 0 ]; then touch "$d/down"; else rm -f "$d/down"; fi
}

echo "== services"
mksvc hub "cd ~/server && exec python -u hub.py"
mksvc files "exec dufs ~/files -b 0.0.0.0 -p 5000 -A --auth 'admin:$PW@/:rw'"
mkdir -p ~/projects/hello
cat > ~/projects/hello/app.py <<'EOF'
from http.server import BaseHTTPRequestHandler, HTTPServer
class H(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200); self.send_header("Content-Type","text/html"); self.end_headers()
        self.wfile.write(b"<h1>Hello from the OPPO A3s home server</h1><p>Edit ~/projects/hello/app.py</p>")
HTTPServer(("0.0.0.0", 8000), H).serve_forever()
EOF
printf '#!/data/data/com.termux/files/usr/bin/sh\ncd "$(dirname "$0")"\nexec python -u app.py\n' > ~/projects/hello/run.sh
chmod +x ~/projects/hello/run.sh
mksvc hello "exec ~/projects/hello/run.sh" 0

# hs-add: register ~/projects/<name>/run.sh as a dashboard service
cat > ~/bin/hs-add <<'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# hs-add <name> [port] [description]   -- project must have ~/projects/<name>/run.sh
set -e; N="$1"; P="${2:-0}"; D="${3:-Personal project}"
[ -x ~/projects/$N/run.sh ] || { echo "Create executable ~/projects/$N/run.sh first"; exit 1; }
d="$PREFIX/var/service/$N"; mkdir -p "$d/log"
printf '#!/data/data/com.termux/files/usr/bin/sh\nexec 2>&1\nexec ~/projects/%s/run.sh\n' "$N" > "$d/run"; chmod +x "$d/run"
ln -sf "$PREFIX/share/termux-services/svlogger" "$d/log/run"
python - "$N" "$P" "$D" <<'PY'
import json,os,sys
p=os.path.expanduser("~/server/config.json"); c=json.load(open(p)); n,port,desc=sys.argv[1],int(sys.argv[2]),sys.argv[3]
c["services"]=[s for s in c["services"] if s["id"]!=n]+[{"id":n,"name":n,"desc":desc,"icon":"python","port":port or None,"web":bool(port)}]
json.dump(c,open(p,"w"),indent=2)
PY
sv restart hub >/dev/null 2>&1 || true
echo "Added $N. It starts within a few seconds and is now on the dashboard."
EOF
chmod +x ~/bin/hs-add
grep -q 'HOME/bin' ~/.bashrc 2>/dev/null || echo 'export PATH="$HOME/bin:$PATH"' >> ~/.bashrc

# watchdog: owns the runit supervisor; recovers it if Android kills it (see hs-watchdog)
tr -d '\015' < ~/server/hs-watchdog > ~/bin/hs-watchdog && chmod +x ~/bin/hs-watchdog
sv-enable sshd 2>/dev/null || true

echo "== boot"
# Termux:Boot (needs Termux:Boot allowed in ColorOS Startup Manager)
cat > ~/.termux/boot/start-server <<'EOF'
#!/data/data/com.termux/files/usr/bin/sh
termux-wake-lock
sleep 10
nohup setsid $HOME/bin/hs-watchdog >/dev/null 2>&1 < /dev/null &
EOF
chmod +x ~/.termux/boot/start-server
# fallback: opening the Termux app also starts the server
grep -q "auto-start home server" ~/.bashrc 2>/dev/null || cat >> ~/.bashrc <<'EOF'
# auto-start home server when Termux opens (fallback if Termux:Boot is blocked)
pgrep -f "^/data/data/com.termux/files/usr/bin/sh $HOME/bin/hs-watchdog" >/dev/null || (nohup setsid $HOME/bin/hs-watchdog >/dev/null 2>&1 < /dev/null &)
EOF
termux-wake-lock || true
pgrep -f "^/data/data/com.termux/files/usr/bin/sh $HOME/bin/hs-watchdog" >/dev/null || (nohup setsid $HOME/bin/hs-watchdog >/dev/null 2>&1 < /dev/null &)
echo "SETUP_DONE"
