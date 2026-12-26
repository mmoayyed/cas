#!/usr/bin/env python3
"""PreToolUse hook for Bash: keep git from leaving .git/index.lock behind and keep commits local and the maintainer's.

Blocks `git status` and `git diff` without `--no-optional-locks` (or GIT_OPTIONAL_LOCKS=0), and any `git push`. A
`git commit` (which the permissions ask the maintainer to approve) must be unsigned (`--no-gpg-sign`), and may not
amend, skip hooks, sign, take every tracked change (`-a`), set another author or identity, or carry attribution
trailers (`cas-handoff`). Only commands
that run git count, not text that mentions it. Exit code 2 blocks the call and shows the message to Claude; anything
unexpected lets the call through.
"""
import json
import re
import shlex
import sys

OPTIONS_WITH_VALUE = {"-C", "-c", "--git-dir", "--work-tree", "--namespace", "--exec-path"}
COMMIT_OPTIONS_WITH_VALUE = {"-m", "--message", "-F", "--file", "-C", "--reuse-message", "-c", "--reedit-message",
                             "--fixup", "--squash", "--trailer", "--date", "--cleanup", "-t", "--template",
                             "--pathspec-from-file"}
COMMIT_REFUSED = {"--amend", "--no-verify", "--author", "--reset-author", "--gpg-sign", "-S", "-n", "-a", "--all"}
IDENTITY = re.compile(r"^(user\.|author\.|committer\.|commit\.gpgsign|core\.hookspath)", re.I)
TRAILERS = re.compile(r"co-authored-by|claude-session|generated with", re.I)


def segments(command):
    """Split a command line on its operators, joining pieces again while a quote is still open (multi-line messages)."""
    pending = None
    for piece in re.split(r"(&&|\|\||;|\||\n|\$\(|`)", command):
        pending = piece if pending is None else pending + piece
        try:
            words = shlex.split(pending.strip().strip("()"))
        except ValueError:
            continue
        pending = None
        yield words


def git_calls(command):
    for words in segments(command):
        env = []
        while words and re.match(r"^[A-Za-z_][A-Za-z0-9_]*=", words[0]):
            env.append(words.pop(0))
        if not words or words[0].rsplit("/", 1)[-1] != "git":
            continue
        options, index = [], 1
        while index < len(words) and words[index].startswith("-"):
            options.append(words[index])
            if words[index] in OPTIONS_WITH_VALUE and index + 1 < len(words):
                options.append(words[index + 1])
                index += 2
            else:
                index += 1
        if index < len(words):
            yield env, options, words[index], words[index + 1:]


def commit_problem(env, options, args, command):
    if any(re.match(r"^GIT_(AUTHOR|COMMITTER)_", name) for name in env):
        return "sets GIT_AUTHOR_*/GIT_COMMITTER_*"
    if any(IDENTITY.match(value) for value in options if "=" in value):
        return "overrides the git identity, signing or hooks with -c"
    flags, index = [], 0
    while index < len(args):
        word = args[index]
        if word == "--":
            break
        if word.startswith("--"):
            name = word.split("=", 1)[0]
            flags.append(name)
            if "=" not in word and name in COMMIT_OPTIONS_WITH_VALUE:
                index += 1
        elif word.startswith("-") and len(word) > 1:
            for position, letter in enumerate(word[1:]):
                flags.append("-" + letter)
                if "-" + letter in COMMIT_OPTIONS_WITH_VALUE:
                    if position == len(word) - 2:
                        index += 1
                    break
        index += 1
    refused = sorted(set(flags) & COMMIT_REFUSED)
    if refused:
        return "uses %s" % ", ".join(refused)
    if "--no-gpg-sign" not in flags:
        return "is not run with --no-gpg-sign"
    messages = [command] + [args[i + 1] for i, word in enumerate(args[:-1]) if word in ("-F", "--file")]
    messages += [word.split("=", 1)[1] for word in args if word.startswith("--file=")]
    for message in messages[1:]:
        try:
            messages[0] += open(message, encoding="utf-8").read()
        except OSError:
            pass
    if TRAILERS.search(messages[0]):
        return "carries an attribution trailer"
    return None


def main():
    try:
        command = json.load(sys.stdin).get("tool_input", {}).get("command", "")
    except Exception:
        return 0
    for env, options, sub, args in git_calls(command or ""):
        if sub == "push":
            print("Blocked: never push or otherwise write to GitHub; the maintainer pushes himself (cas-handoff).",
                  file=sys.stderr)
            return 2
        if sub == "commit":
            problem = commit_problem(env, options, args, command)
            if problem:
                print("Blocked: this commit %s. Commit only when the maintainer asks, locally, as his configured "
                      "identity, with `git commit --no-gpg-sign -m ...` on the files staged by name, no "
                      "-a/--amend/--no-verify/--author/-S and no attribution trailers (cas-handoff)." % problem,
                      file=sys.stderr)
                return 2
        if sub in ("status", "diff") and "--no-optional-locks" not in options \
                and "GIT_OPTIONAL_LOCKS=0" not in env and "GIT_OPTIONAL_LOCKS=0" not in command:
            print("Blocked: `git %s` refreshes the index and can leave .git/index.lock behind. Run it as "
                  "`git --no-optional-locks %s ...` instead." % (sub, sub), file=sys.stderr)
            return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
