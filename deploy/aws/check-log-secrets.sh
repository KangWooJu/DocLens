#!/usr/bin/env bash
# Counts journal lines of the DocLens and PostgreSQL units that contain a secret value from /etc/doclens/*.env.
# Expected output: 0. Run in one root shell on each VM: sudo bash check-log-secrets.sh
set -euo pipefail

if [ "$(id -u)" -ne 0 ]; then
    echo "run as root: sudo bash $0" >&2
    exit 2
fi

patterns=$(mktemp)
journal=$(mktemp)
trap 'rm -f "$patterns" "$journal"' EXIT

# Secret values: *PASSWORD, *SECRET_KEY, *ACCESS_KEY, *TOKEN (not the TOKENS hash list) and the COLLECTOR_DB_URL password
shopt -s nullglob
for env_file in /etc/doclens/*.env; do
    sed -nE \
        -e 's/^[A-Z0-9_]*(PASSWORD|SECRET_KEY|ACCESS_KEY|TOKEN)=(.+)$/\2/p' \
        -e 's#^COLLECTOR_DB_URL=postgres(ql)?://[^:/@]*:([^@]+)@.*$#\2#p' \
        "$env_file"
done | { grep -v '^$' || true; } > "$patterns"

# An empty pattern file would match nothing and pass silently
if [ ! -s "$patterns" ]; then
    echo "no secret values found in /etc/doclens/*.env" >&2
    exit 2
fi

journalctl -u 'doclens-*' -u 'postgresql@*' -o cat --no-pager > "$journal"
count=$(grep -cFf "$patterns" "$journal" || true)
echo "$count"
[ "$count" -eq 0 ]
