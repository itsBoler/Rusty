# M0 spike scripts

All scripts are for **Termux on the Android device** (`sh` + `curl`; `jq` optional).
The M0 agent has no device/adb access, so these are **NOT TESTED** here. Run from a
checkout of this repo in Termux, or copy the scripts into Termux.

| Script | Needs | Purpose |
|---|---|---|
| `token-delivery.sh` | Termux only | Check env-file permissions and cross-UID boundaries for the recommended token delivery path |
| `background-timer.sh` | M1 server enabled | Poll `tools/list` for a duration (default 10 min) with the screen on/off/backgrounded; write a log |
| `offscreen-readback.md` | M4 PoC build | Manual procedure and measurements for the ImageReader offscreen render spike |

Paste the output of the scripts into the M0 review / M1 checklist. Never paste the token
into a report or issue.
