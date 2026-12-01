#!/usr/bin/env bash
# Counts lines of the whole journal (every unit, systemd-run commands, sudo, sshd) and of /var/log/postgresql/*.log
# that contain a secret value from /etc/doclens/*.env. Expected output: 0. Run on each VM: sudo bash check-log-secrets.sh
set -euo pipefail
shopt -s nullglob

if [ "$(id -u)" -ne 0 ]; then
    echo "run as root: sudo bash $0" >&2
    exit 2
fi

# Secret values: *PASSWORD, *SECRET_KEY, *TOKEN (not the TOKENS hash list) and the COLLECTOR_DB_URL password.
# *ACCESS_KEY is left out: an access key ID is not secret and SDK error messages may echo it.
# Values are read as systemd reads them: trailing whitespace and CR dropped, one pair of surrounding quotes removed.
secrets() {
    local env_file

    for env_file in /etc/doclens/*.env; do
        sed -E \
            -e 's/[[:space:]]+$//' \
            -e 's/^([A-Z0-9_]+)="(.*)"$/\1=\2/' \
            -e "s/^([A-Z0-9_]+)='(.*)'\$/\\1=\\2/" \
            "$env_file" \
            | sed -nE \
                -e 's/^[A-Z0-9_]*(PASSWORD|SECRET_KEY|TOKEN)=(.+)$/\2/p' \
                -e 's#^COLLECTOR_DB_URL=postgres(ql)?://[^:/@]*:([^@]+)@.*$#\2#p'
    done | { grep -v '^$' || true; }
}

logs() {
    local pg_logs=(/var/log/postgresql/*.log /var/log/postgresql/*.log.[0-9]*)

    journalctl -o cat --no-pager

    # rotated files may be gzipped, zcat -f also passes plain text through
    if [ "${#pg_logs[@]}" -gt 0 ]; then
        zcat -f "${pg_logs[@]}"
    fi
}

# A failing journalctl inside <(logs) is not caught by pipefail and would count 0
journalctl -o cat --no-pager -n 1 >/dev/null

# No secret values would match nothing and pass silently
if [ "$(secrets | wc -l)" -eq 0 ]; then
    echo "no secret values found in /etc/doclens/*.env" >&2
    exit 2
fi

count=$(grep -cFf <(secrets) <(logs) || true)
echo "$count"
[ "$count" -eq 0 ]
