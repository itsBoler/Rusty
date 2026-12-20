#!/bin/sh
# Write/check the OpenCode 2.5.1 V2 MCP config for Rusty using the absolute token-only
# file path (no literal token in config). POSIX sh/busybox compatible; python3 required;
# never prints the token.
#
# Usage:
#   sh scripts/mcp-test/write-opencode-config.sh [--check|--write] [config-path]
# Default action is --check. Config path defaults to $OPENCODE_CONFIG or
# $HOME/.config/opencode/opencode.json. Token file defaults to $HOME/.rusty-mcp-token
# (override RUSTY_MCP_TOKEN_FILE for tests).
set -u

ACTION="--check"
CFG=""
for arg in "$@"; do
    case "$arg" in
        --check|--write) ACTION="$arg" ;;
        -*) echo "Unknown option: $arg" >&2; exit 2 ;;
        *) CFG="$arg" ;;
    esac
done
if [ -z "$CFG" ]; then
    CFG="${OPENCODE_CONFIG:-${HOME}/.config/opencode/opencode.json}"
fi
TOKEN_FILE="${RUSTY_MCP_TOKEN_FILE:-${HOME}/.rusty-mcp-token}"

if ! command -v python3 >/dev/null 2>&1; then
    echo "BLOCKED: python3 is required" >&2
    exit 2
fi
if [ ! -f "$TOKEN_FILE" ]; then
    echo "MISSING_TOKEN_FILE: run Rusty Settings → Copy setup command first" >&2
    exit 3
fi

python3 - "$ACTION" "$CFG" "$TOKEN_FILE" <<'PY'
import json, os, stat, sys, tempfile

action, cfg_path, token_path = sys.argv[1], sys.argv[2], sys.argv[3]
token_path = os.path.realpath(os.path.expanduser(token_path))
raw_tok = open(token_path, "rb").read()
if not raw_tok or raw_tok.endswith(b"\n") or raw_tok.endswith(b"\r") or b"\r" in raw_tok:
    print("INVALID_TOKEN_FILE: token file must exist, be non-empty, and have no trailing newline/CR", file=sys.stderr)
    sys.exit(3)
mode = stat.S_IMODE(os.stat(token_path).st_mode)
if mode not in (0o600, 0o400):
    print(f"INVALID_TOKEN_FILE: mode is {oct(mode)}; run chmod 600 {token_path}", file=sys.stderr)
    sys.exit(3)
auth = "Bearer {file:" + token_path + "}"

raw = b""
if os.path.exists(cfg_path):
    raw = open(cfg_path, "rb").read()
    try:
        cfg = json.loads(raw.decode("utf-8"))
    except Exception as e:
        print(f"CONFIG_PARSE_ERROR: {e}", file=sys.stderr)
        sys.exit(2)
    if not isinstance(cfg, dict):
        print("CONFIG_PARSE_ERROR: root must be an object", file=sys.stderr)
        sys.exit(2)
else:
    cfg = {}

servers = cfg.setdefault("mcp", {}).setdefault("servers", {})
if not isinstance(servers, dict):
    print("CONFIG_PARSE_ERROR: mcp.servers must be an object", file=sys.stderr)
    sys.exit(2)
desired = {
    "type": "remote",
    "url": "http://127.0.0.1:8765/mcp",
    "protocol": "legacy",
    "oauth": False,
    "headers": {"Authorization": auth},
}
current = servers.get("rusty")
current_ok = current == desired
if action == "--check":
    result = current_ok and raw_tok not in raw
    # Equivalent byte check for the literal token.
    if raw_tok in raw:
        result = False
    if result:
        print(f"OK: {cfg_path} uses {auth} (literal token occurrences: 0)")
        sys.exit(0)
    print(f"MISMATCH: {cfg_path} does not match the file-based Rusty config (run --write)")
    sys.exit(1)

# --write: preserve unrelated keys/config, atomic replace, backup existing file.
if not current_ok or raw_tok in raw:
    servers["rusty"] = desired
    out = (json.dumps(cfg, indent=2) + "\n").encode("utf-8")
    if raw_tok in out:
        print("INTERNAL_ERROR: refusing to write a literal token", file=sys.stderr)
        sys.exit(2)
    parent = os.path.dirname(os.path.abspath(cfg_path))
    os.makedirs(parent, exist_ok=True)
    old_mode = stat.S_IMODE(os.stat(cfg_path).st_mode) if os.path.exists(cfg_path) else 0o600
    if os.path.exists(cfg_path):
        try:
            open(cfg_path + ".bak-rusty", "wb").write(open(cfg_path, "rb").read())
            os.chmod(cfg_path + ".bak-rusty", 0o600)
        except OSError:
            pass
    fd, tmp = tempfile.mkstemp(prefix=".opencode-", dir=parent)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(out)
            f.flush()
            os.fsync(f.fileno())
        os.chmod(tmp, old_mode)
        os.replace(tmp, cfg_path)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)
    print(f"UPDATED: {cfg_path} uses {auth} (literal token occurrences: 0)")
else:
    print(f"UNCHANGED: {cfg_path} already uses {auth} (idempotent)")
sys.exit(0)
PY
