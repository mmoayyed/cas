#!/usr/bin/env python3
"""PreToolUse hook for Bash: keep git from leaving .git/index.lock behind and leave commits to the maintainer.

Blocks `git status` and `git diff` without `--no-optional-locks` (or GIT_OPTIONAL_LOCKS=0), and any `git commit` or
`git push`. Only commands that run git count, not text that mentions it. Exit code 2 blocks the call and shows the
message to Claude; anything unexpected lets the call through.
"""
import json
import re
import shlex
import sys

OPTIONS_WITH_VALUE = {"-C", "-c", "--git-dir", "--work-tree", "--namespace", "--exec-path"}


def git_calls(command):
    for segment in re.split(r"&&|\|\||;|\||\n|\$\(|`", command):
        try:
            words = shlex.split(segment.strip().strip("()"))
        except ValueError:
            continue
        env = []
        while words and re.match(r"^[A-Za-z_][A-Za-z0-9_]*=", words[0]):
            env.append(words.pop(0))
        if not words or words[0].rsplit("/", 1)[-1] != "git":
            continue
        options, index = [], 1
        while index < len(words) and words[index].startswith("-"):
            options.append(words[index])
            index += 2 if words[index] in OPTIONS_WITH_VALUE else 1
        if index < len(words):
            yield env, options, words[index]


def main():
    try:
        command = json.load(sys.stdin).get("tool_input", {}).get("command", "")
    except Exception:
        return 0
    for env, options, sub in git_calls(command or ""):
        if sub in ("commit", "push"):
            print("Blocked: the maintainer commits and pushes himself (AGENTS.md, cas-handoff). Leave the changes "
                  "uncommitted and end with a ready-to-use commit message instead.", file=sys.stderr)
            return 2
        if sub in ("status", "diff") and "--no-optional-locks" not in options \
                and "GIT_OPTIONAL_LOCKS=0" not in env and "GIT_OPTIONAL_LOCKS=0" not in command:
            print("Blocked: `git %s` refreshes the index and can leave .git/index.lock behind. Run it as "
                  "`git --no-optional-locks %s ...` instead." % (sub, sub), file=sys.stderr)
            return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
