---
name: device-logs-first
description: >-
  When the user asks to verify the status of a test, check whether a fix works, or investigate a
  device-side problem (phone or Garmin watch), look at the logs captured by scripts/device-logs.sh
  FIRST, and pair each log with the app version and git commit it came from. Use for "verify
  status of test", "did it work", "check the logs", "what happened on the watch/phone",
  "investigate", "sync problem".
keywords:
  - logs
  - logcat
  - adb
  - watch log
  - verify
  - test status
  - investigation
  - device-logs
---

# Device logs first

`scripts/device-logs.sh` captures logs plus the app version/commit they belong to. When asked to
verify a test or investigate a problem, read these captures **before** anything else (code reading,
builds, simulator). Config lives in the git-ignored `.env` at the repo root (template: `.env.example`; the same file serves all scripts).

## Steps

1. **Find existing captures**: `scripts/device-logs.sh list`, or look at `out/device-logs/latest-phone`
   and `out/device-logs/latest-watch-<device id>` (one per matched watch). Read `meta.txt` and `log.txt` of the relevant ones.
2. **Capture fresh logs if the user's test was run after the newest capture** (compare
   `captured_at`, UTC, with now). Run `scripts/device-logs.sh all --tag <investigation>`
   (or `phone` / `watch`). Reuse the same `--tag` for the whole investigation; pick a short slug
   from the user's topic if none was given, and say which one you used.
3. **Pair log and build** from `meta.txt` before drawing any conclusion:
   - `app_version` / `app_commit`: what the device reports. The watch logs it on every start
     (`onStart v<ver> (<commit>)`); the phone reports the versionName only.
   - `git_commit` / `git_dirty`: local HEAD when the log was captured.
   - If the watch `app_commit` differs from the commit under test (or is `dev` / `-dirty`), the
     log does not describe that code. Say so, and ask for a redeploy (`scripts/deploy_local_fenix.sh`)
     instead of reporting a pass or fail.
4. **Report** with the pairing first: `target, app_version, app_commit, git_commit, capture dir`,
   then the evidence (quote the relevant log lines with their line numbers or `#seq`), then the
   verdict (pass / fail / inconclusive) per test step.
5. When the log is from before the change or the logs are empty, the verdict is inconclusive.
   Do not infer success from the absence of errors.

## Rules

- The `no-physical-devices` skill applies when the agent's own machine has no device attached: if
  `device-logs.sh` fails with "not reachable" or "not visible", do not retry in a loop. Use the
  existing captures, or ask the user to run the script (or the test) and report back.
- The user runs the script on their machine; captures in `out/device-logs/` are git-ignored.
- Never paste the pairing secret or server URL from logs into replies (the watch app does not log
  them; if a line shows one, redact it).
- Missing `adb`: tell the user to run `sudo apt install adb`; do not install it.
