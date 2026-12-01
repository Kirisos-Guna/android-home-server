#!/data/data/com.termux/files/usr/bin/bash
# Installs PostgreSQL + PocketBase as supervised services.
# Usage: bash setup-db.sh <postgres-password> <pocketbase-admin-password>
set -e
PGPW="$1"; PBPW="$2"
[ -n "$PGPW" ] && [ -n "$PBPW" ] || { echo "usage: setup-db.sh <pg-pass> <pb-pass>"; exit 1; }
SV=$PREFIX/var/service
pkg install -y postgresql pocketbase >/dev/null

mksvc() { local d="$SV/$1"; mkdir -p "$d/log"
  printf '#!/data/data/com.termux/files/usr/bin/sh\nexec 2>&1\n%s\n' "$2" > "$d/run"; chmod +x "$d/run"
  ln -sf "$PREFIX/share/termux-services/svlogger" "$d/log/run"; }

# ---- PostgreSQL
PGDATA=$HOME/server/pgdata
if [ ! -f "$PGDATA/PG_VERSION" ]; then
  echo "$PGPW" > $PREFIX/tmp/pgpw
  initdb -D "$PGDATA" -U admin --pwfile=$PREFIX/tmp/pgpw -A scram-sha-256 >/dev/null
  rm -f $PREFIX/tmp/pgpw
  cat >> "$PGDATA/postgresql.conf" <<EOF
listen_addresses = '*'
port = 5432
shared_buffers = 64MB
max_connections = 30
work_mem = 4MB
EOF
  echo "host all all 192.168.0.0/16 scram-sha-256" >> "$PGDATA/pg_hba.conf"
  echo "host all all 100.64.0.0/10 scram-sha-256" >> "$PGDATA/pg_hba.conf"   # Tailscale
fi
mksvc postgres "exec postgres -D $PGDATA"

# ---- PocketBase
mkdir -p $HOME/server/pb_data
mksvc pocketbase "exec pocketbase serve --http 0.0.0.0:8090 --dir $HOME/server/pb_data"
pocketbase superuser upsert admin@home.local "$PBPW" --dir $HOME/server/pb_data >/dev/null

# ---- register on dashboard
python - <<'PY'
import json, os
p = os.path.expanduser("~/server/config.json"); c = json.load(open(p))
add = [
 {"id":"postgres","name":"PostgreSQL 18","desc":"SQL database · user admin · db home","icon":"db","port":5432},
 {"id":"pocketbase","name":"PocketBase","desc":"Supabase-style backend: DB, auth, files, realtime API","icon":"db","port":8090,"web":True,"path":"/_/"},
]
ids = {a["id"] for a in add}
c["services"] = [s for s in c["services"] if s["id"] not in ids] + add
json.dump(c, open(p, "w"), indent=2)
PY
sleep 6
for i in 1 2 3 4 5 6 7 8 9 10; do pg_isready -h 127.0.0.1 -q && break; sleep 2; done
PGPASSWORD="$PGPW" psql -h 127.0.0.1 -U admin -d postgres -tc "SELECT 1 FROM pg_database WHERE datname='home'" | grep -q 1 \
  || PGPASSWORD="$PGPW" createdb -h 127.0.0.1 -U admin home
sv restart $SV/hub >/dev/null
echo DB_SETUP_DONE
