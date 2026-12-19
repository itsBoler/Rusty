#!/bin/sh
# Rusty MCP M0 spike: token delivery across UIDs (Termux side).
# Checks the environment for the recommended "copy once from Settings into
# ~/.rusty-mcp.env" path. Does not require the MCP server or a token value.
# Run in Termux:  sh token-delivery.sh
set -u

ENV_FILE="${HOME}/.rusty-mcp.env"
echo "rusty-mcp-token-delivery-spike"
echo "timestamp=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
echo "uid=$(id -u) user=$(id -un 2>/dev/null || echo unknown)"
echo "home=${HOME}"

if [ -f "$ENV_FILE" ]; then
    echo "env_file=present"
    if command -v stat >/dev/null 2>&1; then
        mode=$(stat -c '%a' "$ENV_FILE" 2>/dev/null || true)
        echo "env_mode=${mode:-unknown}"
        if [ "$mode" = "600" ] || [ "$mode" = "400" ]; then
            echo "env_permissions=ok"
        else
            echo "env_permissions=TOO_OPEN (run: chmod 600 ~/.rusty-mcp.env)"
        fi
    else
        echo "env_permissions=unknown (no stat)"
    fi
    # Never print the token value or file contents.
    if grep -q '^RUSTY_MCP_TOKEN=.' "$ENV_FILE" 2>/dev/null; then
        echo "env_token_line=present"
    else
        echo "env_token_line=missing"
    fi
else
    echo "env_file=missing"
    echo "env_permissions=n/a"
    echo "env_token_line=n/a"
fi

if command -v termux-clipboard-get >/dev/null 2>&1; then
    echo "clipboard_helper=available"
else
    echo "clipboard_helper=unavailable (optional convenience only)"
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

if command -v run-as >/dev/null 2>&1; then
    if run-as org.rusty.app true >/dev/null 2>&1; then
        echo "app_private_run_as=UNEXPECTEDLY_ALLOWED (is this a debuggable build?)"
    else
        echo "app_private_run_as=blocked (expected for a release build)"
    fi
else
    echo "app_private_run_as=no_run_as"
fi

if command -v am >/dev/null 2>&1; then
    if am force-stop org.rusty.app >/dev/null 2>&1; then
        echo "am_force_stop=allowed (unexpected for Termux UID)"
    else
        echo "am_force_stop=denied (expected; cold-start benchmark cannot self-force-stop)"
    fi
else
    echo "am_force_stop=no_am"
fi

echo "expected: env_file present with mode 600, app_private_run_as blocked, am_force_stop denied"
echo "token_delivery_spike=done"
