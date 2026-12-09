#!/bin/sh
# DocLens first-run assets: pinned URL, byte size and SHA-256 from assets.lock
# usage: sh fetch.sh <group>...    groups run in the given order: runtime server model
# exit: 0 installed, already there, left to another session, or a notice for Claude (unsupported platform, no Java 21 on Windows);
#       1 download, copy or check failed; 2 bad config
# stdout: at most one line of hook JSON; an async SessionStart hook passes only JSON additionalContext to Claude (PR0 #6)
# no lock: each process writes its own part file, named with its pid, and publishes it with an atomic mv
# POSIX sh syntax; find -mmin and date +%s are not POSIX but GNU, BSD (macOS) and busybox all have them
set -eu

data=${CLAUDE_PLUGIN_DATA:-${PLUGIN_DATA:-}}
[ -n "$data" ] || { echo "DocLens: CLAUDE_PLUGIN_DATA is not set" >&2; exit 2; }
self=$0
lock=${DOCLENS_ASSETS_LOCK:-}

# one line of hook JSON: Claude gets it on the next turn, the user does not see it (PR0 #6)
# callers pass fixed text and tr-filtered uname output, so the message needs no JSON escaping
context() {
    printf '{"hookSpecificOutput":{"hookEventName":"SessionStart","additionalContext":"%s"}}\n' "$1"
}

# exit 0, because an async hook that exits non-zero delivers nothing (PR0 #6)
unsupported() {
    context "DocLens: $1 is not supported. Tell the user to read Supported platforms in the DocLens README."
    exit 0
}

os=$(uname -s | tr -cd 'A-Za-z0-9._-')
arch=$(uname -m | tr -cd 'A-Za-z0-9._-')

case "$os" in
    Darwin)
        # under Rosetta uname -m says x86_64, so ask the hardware
        if [ "$(sysctl -n hw.optional.arm64 2>/dev/null || true)" = 1 ]; then
            platform=osx-aarch64
        else
            unsupported "Intel Mac (osx-x64)"
        fi
        ;;
    Linux)
        # the runtime and the ONNX Runtime natives are built for glibc
        if ls /lib/ld-musl-* >/dev/null 2>&1; then
            unsupported "Linux with musl libc (for example Alpine)"
        fi

        case "$arch" in
            x86_64) platform=linux-x64 ;;
            aarch64 | arm64) platform=linux-aarch64 ;;
            *) unsupported "Linux $arch" ;;
        esac
        ;;
    MINGW* | MSYS*)
        platform=win-x64
        # GNU tar reads C:\... as host:path and dirname does not split on \, so use the /c/... form everywhere
        self=$(cygpath -u "$self")
        data=$(cygpath -u "$data")
        [ -z "$lock" ] || lock=$(cygpath -u "$lock")
        ;;
    *)
        unsupported "$os"
        ;;
esac

here=$(CDPATH= cd -- "$(dirname -- "$self")" && pwd)
lock=${lock:-$here/assets.lock}
tmp=$data/tmp
log=$data/fetch.log
clean=$tmp/assets.lock.$$
fetched=0
keep=

[ -f "$lock" ] || { echo "DocLens: assets.lock not found: $lock" >&2; exit 2; }
mkdir -p "$tmp"
trap 'rm -f "$clean"' EXIT

sha256() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | cut -d ' ' -f 1
    else
        shasum -a 256 "$1" | cut -d ' ' -f 1
    fi
}

size() {
    if [ -f "$1" ]; then
        wc -c < "$1" | tr -d ' '
    else
        echo 0
    fi
}

# fetch.log line: start end pid asset result detail bytes-transferred curl-seconds url
note() {
    printf '%s %s %s %s %s %s %s %s %s\n' "$start" "$(date +%s)" "$$" "${dest##*/}" "$1" "$2" "$3" "${secs:-0}" "$url" >> "$log"
}

# true when dest is complete: the marker <dest>.sha256 is written last, after the install check
# a file copied by hand (section 9) is checked once, then trusted through its marker
have() {
    if [ "$kind" = tar ] || [ "$kind" = local ]; then
        # a Windows delete that stopped halfway can leave bin/java.exe behind, but the marker goes first
        [ "$(cat "$dest.sha256" 2>/dev/null || true)" = "$hash" ] || return 1
        [ -f "$dest/bin/java" ] || [ -f "$dest/bin/java.exe" ]
        return
    fi

    [ -f "$dest" ] || return 1

    if [ "$(cat "$dest.sha256" 2>/dev/null || true)" = "$hash" ]; then
        return 0
    fi

    if [ "$(size "$dest")" = "$bytes" ] && [ "$(sha256 "$dest")" = "$hash" ]; then
        printf '%s\n' "$hash" > "$dest.sha256"
        return 0
    fi

    return 1
}

# a part file of another running process: a live download
# kill -0 checks the pid in the name; a part unchanged for 30 minutes belongs to a reused pid, not to a download
busy() {
    for p in "$tmp/$hash".*.part; do
        [ -f "$p" ] || continue
        pid=${p%.part}
        pid=${pid##*.}
        [ "$pid" != "$$" ] || continue

        if kill -0 "$pid" 2>/dev/null && [ -n "$(find "$p" -mmin -30 2>/dev/null)" ]; then
            echo "$p"
            return
        fi
    done
}

# Windows antivirus may hold a new file for a moment, so try the rename a few times
move() {
    for i in 1 2 3; do
        if mv -f "$1" "$2" 2>/dev/null; then
            return 0
        fi

        sleep 2
    done

    return 1
}

# move a checked directory into dest; dest without a marker is a leftover, such as a delete that stopped halfway on Windows
place() {
    have || rm -rf "${dest:?}" 2>/dev/null || true

    # mv renames when dest is missing; when another process won, mv nests our copy inside dest, so drop it
    move "$1" "$dest" || true
    rm -rf "${1:?}" "${dest:?}/${1##*/}"
    [ -f "$dest/bin/java" ] || [ -f "$dest/bin/java.exe" ]
}

# the marker comes last, so have() never trusts a half-installed asset
finish() {
    printf '%s\n' "$hash" > "$dest.sha256"
    note ok 0 "$1"
    fetched=$((fetched + 1))
}

download() {
    mkdir -p "$(dirname "$dest")" || return 1
    part=$tmp/$hash.$$.part

    # busy() found no running owner, so another part file was left by a dead process: continue it
    if [ ! -f "$part" ]; then
        for old in "$tmp/$hash".*.part; do
            [ -f "$old" ] || continue

            if mv "$old" "$part" 2>/dev/null; then
                break
            fi
        done
    fi

    attempt=0
    got=0
    rc=0
    code=000

    while [ "$(size "$part")" -lt "$bytes" ]; do
        attempt=$((attempt + 1))
        was=$(size "$part")
        rc=0
        out=$(curl -fsSL --proto '=https' --proto-redir '=https' --max-redirs 5 \
            --connect-timeout 20 --speed-limit 1024 --speed-time 60 \
            -w '%{http_code} %{time_total}' -C - -o "$part" "$url") || rc=$?
        out=${out:-000 0}
        code=${out%% *}
        secs=${secs:+$secs+}${out#* }
        now=$(size "$part")
        got=$((got + now - was))

        # -C - answered with 416 still exits 0, so a finished curl counts only with 200 or 206
        if [ "$rc" -eq 0 ]; then
            case $code in
                200 | 206) break ;;
            esac
        fi

        # an unexpected code or curl 33 (no range support): this part cannot be continued, so start from byte 0;
        # 403, 429, 5xx and network errors keep the part for the next attempt
        if [ "$rc" -eq 0 ] || [ "$rc" -eq 33 ]; then
            rm -f "$part"
            now=0
        fi

        # progress resets the budget, so a slow download that still moves is not cut off
        if [ "$now" -gt "$was" ]; then
            attempt=0
        fi

        if [ "$attempt" -ge 5 ]; then
            note fail "curl-$rc/http-$code" "$got"
            echo "DocLens: download failed (curl exit $rc, HTTP $code): $url" >&2
            return 1
        fi

        # rate limits and overload get a longer pause
        case $code in
            429 | 503) sleep $((attempt * 30)) ;;
            *) sleep $((attempt * 2 + 1)) ;;
        esac
    done

    if [ "$(size "$part")" != "$bytes" ] || [ "$(sha256 "$part")" != "$hash" ]; then
        rm -f "$part"
        note fail mismatch "$got"
        echo "DocLens: size or SHA-256 mismatch: $url" >&2
        return 1
    fi

    if [ "$kind" = tar ]; then
        unpack=$tmp/$hash.$$.d

        if ! { mkdir -p "$unpack" && tar -xzf "$part" -C "$unpack"; }; then
            rm -rf "${unpack:?}" "${part:?}"
            note fail unpack "$got"
            echo "DocLens: unpack failed: $url" >&2
            return 1
        fi

        # the rename can fail (a full disk, a file held on Windows): keep the checked part, the next run unpacks it again
        if ! place "$unpack"; then
            note fail install "$got"
            echo "DocLens: no bin/java in $dest after unpacking" >&2
            return 1
        fi

        rm -f "$part"
    else
        if ! move "$part" "$dest"; then
            note fail install "$got"
            echo "DocLens: could not move the download to $dest" >&2
            return 1
        fi
    fi

    finish "$got"
}

# Windows (P7-2): DocLens ships no Windows runtime, so copy the user's own Java 21 or later into the version directory;
# .mcp.json keeps one java path on every OS, and the cleanup below deletes only the copy, never the user's JDK
# ponytail: a full JDK copy (about 300 MB for each kept version); run the user's jlink with the module list if size matters
copy_java() {
    j=java
    [ -z "${JAVA_HOME:-}" ] || j=$(cygpath -u "$JAVA_HOME")/bin/java

    # java.home is the real installation, also behind the Oracle javapath stub on PATH
    props=$("$j" -XshowSettings:properties -version 2>&1 | tr -d '\r')
    home=$(printf '%s\n' "$props" | sed -n 's/^ *java\.home = //p')
    spec=$(printf '%s\n' "$props" | sed -n 's/^ *java\.specification\.version = //p')

    case ${spec%%.*} in
        2[1-9] | [3-9][0-9]) ;;
        *) home= ;;
    esac

    if [ -z "$home" ]; then
        note fail java 0
        context "DocLens: Windows needs Java 21 or later (JAVA_HOME or java on PATH), and none was found. Tell the user to install Java 21 and start a new session, and to read Supported platforms in the DocLens README."
        exit 0
    fi

    copy=$tmp/local.$$.d
    rm -rf "${copy:?}"

    # place() renames into the version directory, so it must exist first, as in download()
    if ! { mkdir -p "$(dirname "$dest")" && cp -R "$(cygpath -u "$home")" "$copy" && place "$copy"; }; then
        rm -rf "${copy:?}"
        note fail install 0
        echo "DocLens: could not copy Java from $home to $dest" >&2
        return 1
    fi

    finish 0
}

# one asset; set -e is off inside a function called with ||, so every step checks itself
fetch() {
    kind=$1 bytes=$2 hash=$3 url=$4 dest=$data/$5
    start=$(date +%s)
    secs=

    # the Windows runtime row has no URL or hash; the marker of a copied Java says "local"
    if [ "$kind" = local ]; then
        hash=local
        have || copy_java
        return
    fi

    # placeholders (<bytes>, <sha256>) mean no release is pinned yet (section 10.3)
    case $bytes$hash in
        '' | *[!0-9a-f]*)
            note unpinned 0 0
            echo "DocLens: assets.lock has no pinned release yet" >&2
            return 2
            ;;
    esac

    have && return 0

    # another session (a second terminal, or /clear during the first download) is fetching it:
    # stop the whole script, because that session also fetches the groups after this one,
    # so two sessions never split the bandwidth
    if [ -n "$(busy)" ]; then
        note busy 0 0
        echo "DocLens: another session is downloading ${dest##*/}" >&2
        exit 0
    fi

    download
}

# true when every runtime and server asset of this platform is in place
ready() {
    while read -r g plat kind bytes hash url path; do
        case $g in
            runtime | server) ;;
            *) continue ;;
        esac

        [ "$plat" = any ] || [ "$plat" = "$platform" ] || continue
        [ "$kind" != local ] || hash=local
        dest=$data/$path
        have || return 1
    done < "$clean"
}

# a Windows checkout may add CR, and read drops a last line without a newline
{ tr -d '\r' < "$lock"; echo; } > "$clean"

for group in "$@"; do
    if [ "$group" = model ] && [ -n "${DOCLENS_SKIP_MODEL:-}" ]; then
        continue
    fi

    matched=0

    # a redirect, not a pipe, so the loop runs in this shell and exit stops the script
    while read -r g plat kind bytes hash url path; do
        case $g in
            '' | '#'*) continue ;;
        esac

        [ "$g" = "$group" ] || continue
        [ "$plat" = any ] || [ "$plat" = "$platform" ] || continue
        fetch "$kind" "$bytes" "$hash" "$url" "$path" || exit $?
        matched=$((matched + 1))

        if [ "$g" = server ]; then
            keep=${path%%/*}
        fi
    done < "$clean"

    if [ "$matched" -eq 0 ]; then
        echo "DocLens: assets.lock has no $group asset for $platform" >&2
        exit 2
    fi

    # this process installed something, and nothing of the runtime or the server is missing
    if [ "$group" = server ] && [ "$fetched" -gt 0 ] && ready; then
        context "DocLens: server ready. If DocLens tools (mcp__plugin_doclens_doclens__*) are missing, ask the user to run /mcp and reconnect plugin:doclens:doclens. Searches use BM25 until the search model is installed and a new session starts."
    fi
done

# keep the current version and the most recently installed other one: a running session may still use it (PR0 #13)
# ls -t orders by install time, so rc names need no version sort
# ponytail: a session two versions behind loses its files; keep more versions if fetch.log or reports show it
if [ -n "$keep" ]; then
    ls -t "$data" \
        | grep -E '^[0-9]+\.[0-9]+\.[0-9]+(-rc\.[0-9]+)?$' \
        | grep -vxF "$keep" \
        | sed 1d \
        | while read -r old; do
            # markers first, so a delete that stops halfway on Windows never looks installed
            find "${data:?}/$old" -name '*.sha256' -exec rm -f {} + 2>/dev/null || true
            rm -rf "${data:?}/$old" 2>/dev/null || true
        done
fi

# a day-old part, unpack or copy directory, or lock copy has no live owner (dash skips the EXIT trap on TERM);
# -prune keeps find out of the directories it removes
find "$tmp" \( -name '*.part' -o -name '*.d' -o -name 'assets.lock.*' \) -prune -mmin +1440 -exec rm -rf {} + 2>/dev/null || true
