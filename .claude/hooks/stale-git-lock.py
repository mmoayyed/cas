#!/usr/bin/env python3
"""Stop hook: do not finish while a stale .git/index.lock blocks the maintainer's git commands.

Reports a lock older than a minute once (not again while the stop hook is already active). Exit code 2 keeps Claude
working with the message; anything unexpected lets it stop.
"""
import json
import os
import sys
import time


def main():
    try:
        payload = json.load(sys.stdin)
    except Exception:
        return 0
    if payload.get("stop_hook_active"):
        return 0
    root = os.environ.get("CLAUDE_PROJECT_DIR") or payload.get("cwd") or os.getcwd()
    lock = os.path.join(root, ".git", "index.lock")
    try:
        age = time.time() - os.path.getmtime(lock)
    except OSError:
        return 0
    if age > 60:
        print("A stale .git/index.lock (%d s old) is left in the repository and blocks every git command. If no git "
              "command of yours is still running, remove it before finishing." % age, file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
