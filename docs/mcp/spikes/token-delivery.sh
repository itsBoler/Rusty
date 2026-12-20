#!/bin/sh
# Rusty MCP M0/M1 spike: token delivery across UIDs.
# Client environment: OpenCode 2.5.1 in Acode's Alpine terminal (not Termux).
# POSIX sh / busybox ash compatible. Run: sh token-delivery.sh
# Optional: RUSTY_MCP_ENV_FILE=/path/to/test.env to check a simulated file.
set -u

ENV_FILE="${RUSTY_MCP_ENV_FILE:-${HOME}/.rusty-mcp.env}"
ANDROID_BIN="${ANDROID_BIN:-/system/bin}"

echo "rusty-mcp-token-delivery-spike"
echo "timestamp=$(date -u +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || echo unknown)"
echo "uname=$(uname -a 2>/dev/null || echo unknown)"
echo "id=$(id 2>/dev/null || echo unknown)"
PROC_VERSION=$(cat /proc/version 2>&1 || true)
echo "proc_version=${PROC_VERSION:-unknown}"
[ -f /etc/alpine-release ] && echo "alpine=$(cat /etc/alpine-release 2>/dev/null || echo unknown)"
[ -f /etc/os-release ] && echo "os_release=$(grep '^PRETTY_NAME=' /etc/os-release 2>/dev/null | cut -d= -f2- | tr -d '"' || echo unknown)"
echo "home=${HOME}"
echo "path=${PATH}"

echo "--- tools ---"
for tool in sh curl jq python3 base64 stat date grep sed head sleep chmod run-as am cmd su termux-clipboard-get xclip wl-copy; do
    if command -v "$tool" >/dev/null 2>&1; then
        echo "tool_${tool}=present"
    elif [ -x "${ANDROID_BIN}/${tool}" ]; then
        echo "tool_${tool}=present-at-${ANDROID_BIN} (not in PATH)"
    else
        echo "tool_${tool}=missing"
    fi
done

echo "--- token env file ---"
if [ -f "$ENV_FILE" ]; then
    echo "env_file=present (${ENV_FILE})"
    mode=""
    if command -v stat >/dev/null 2>&1; then
        mode=$(stat -c '%a' "$ENV_FILE" 2>/dev/null || echo "")
    fi
    if [ -n "$mode" ]; then
        echo "env_mode=${mode}"
        if [ "$mode" = "600" ] || [ "$mode" = "400" ]; then
            echo "env_permissions=ok"
        else
            echo "env_permissions=TOO_OPEN (run: chmod 600 ~/.rusty-mcp.env)"
        fi
    else
        echo "env_mode=unknown"
        echo "env_permissions=unknown (no usable stat; inspect ls -l)"
        ls -l "$ENV_FILE" 2>/dev/null || true
    fi
    if grep -q '^export RUSTY_MCP_TOKEN=.' "$ENV_FILE" 2>/dev/null; then
        echo "env_token_line=export-present"
    elif grep -q '^RUSTY_MCP_TOKEN=.' "$ENV_FILE" 2>/dev/null; then
        echo "env_token_line=present-but-not-exported (OpenCode needs exported env)"
    else
        echo "env_token_line=missing"
    fi
else
    echo "env_file=missing (expected before M1; set RUSTY_MCP_ENV_FILE to test a simulated file)"
    echo "env_permissions=n/a"
    echo "env_token_line=n/a"
fi

echo "--- cross-UID / Android tools ---"
RUN_AS=""
if command -v run-as >/dev/null 2>&1; then
    RUN_AS="run-as"
elif [ -x "${ANDROID_BIN}/run-as" ]; then
    RUN_AS="${ANDROID_BIN}/run-as"
fi
if [ -n "$RUN_AS" ]; then
    if "$RUN_AS" org.rusty.app true >/dev/null 2>&1; then
        echo "app_private_run_as=ALLOWED (unexpected for a release build)"
    else
        echo "app_private_run_as=denied (expected: release build / SELinux / DAC)"
    fi
else
    echo "app_private_run_as=no_run_as"
fi

if command -v cmd >/dev/null 2>&1; then
    CMD="cmd"
elif [ -x "${ANDROID_BIN}/cmd" ]; then
    CMD="${ANDROID_BIN}/cmd"
else
    CMD=""
fi
if [ -n "$CMD" ]; then
    if "$CMD" activity force-stop org.rusty.app >/dev/null 2>&1; then
        echo "am_force_stop=allowed (unexpected for this UID; cold start could be automated)"
    else
        echo "am_force_stop=denied (expected: no FORCE_STOP_PACKAGES; 3.1 stays manual)"
    fi
else
    echo "am_force_stop=no_cmd (Alpine may not see /system/bin)"
fi

if [ -d /sdcard/Download ]; then
    if [ -r /sdcard/Download ]; then
        echo "shared_storage_readable=yes (why shared files are NOT used for the token)"
    else
        echo "shared_storage_readable=no"
    fi
else
    echo "shared_storage_readable=no_directory"
fi

echo "--- expected ---"
echo "env_file present with mode 600; RUSTY_MCP_TOKEN exported; app_private_run_as denied; am_force_stop denied or missing"
echo "token_delivery_spike=done"