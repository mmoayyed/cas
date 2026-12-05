#!/usr/bin/env python3
"""PreToolUse hook for the read-only subagents (cas-reviewer, cas-scenario-scout): allow read-only Bash only.

Every command of a pipeline or list must start with a read-only program; git is limited to read subcommands; output
redirection is allowed only to /dev/null. Exit code 2 blocks the call and tells the subagent why.
"""
import json
import re
import shlex
import sys

READ_ONLY = {
    "cat", "head", "tail", "wc", "ls", "grep", "rg", "find", "sed", "awk", "cut", "sort", "uniq", "tr", "jq", "diff",
    "comm", "column", "nl", "file", "stat", "basename", "dirname", "realpath", "readlink", "pwd", "cd", "echo",
    "printf", "test", "[", "true", "false", "xargs", "tree", "date", "which",
}
GIT_READ = {"status", "diff", "log", "show", "grep", "ls-files", "ls-tree", "blame", "rev-parse", "merge-base",
            "cat-file", "describe", "shortlog", "check-ignore", "cherry"}
WRITING_FLAGS = {"sed": ("-i", "--in-place"), "find": ("-delete", "-exec", "-execdir", "-ok", "-fprint")}


def refuse(reason):
    print("Blocked: this subagent is read-only (%s). Report the finding instead of changing anything." % reason,
          file=sys.stderr)
    return 2


def main():
    try:
        command = json.load(sys.stdin).get("tool_input", {}).get("command", "")
    except Exception:
        return 0
    if re.search(r"(?<![0-9&])>>?(?!\s*/dev/null)(?!&)", re.sub(r"\d?>&\d", "", command)):
        return refuse("output redirection to a file")
    for segment in re.split(r"&&|\|\||;|\||\n|\$\(|`", command):
        try:
            words = shlex.split(segment.strip().strip("()"))
        except ValueError:
            words = segment.split()
        while words and re.match(r"^[A-Za-z_][A-Za-z0-9_]*=", words[0]):
            words = words[1:]
        if not words:
            continue
        program = words[0].rsplit("/", 1)[-1]
        if program == "xargs":
            rest = [w for w in words[1:] if not w.startswith("-")]
            program = rest[0].rsplit("/", 1)[-1] if rest else "echo"
            words = rest or ["echo"]
        if program == "git":
            index = 1
            while index < len(words) and words[index].startswith("-"):
                index += 2 if words[index] in ("-C", "-c", "--git-dir", "--work-tree") else 1
            sub = words[index] if index < len(words) else ""
            listing = sub == "branch" and any(w in ("--show-current", "--list", "-a", "-r", "-v", "-vv") for w in words)
            checking = sub == "apply" and "--check" in words
            if sub not in GIT_READ and not listing and not checking:
                return refuse("git %s" % sub)
            continue
        if program not in READ_ONLY:
            return refuse(program)
        for flag in WRITING_FLAGS.get(program, ()):
            if any(w == flag or w.startswith(flag) for w in words[1:]):
                return refuse("%s %s" % (program, flag))
    return 0


if __name__ == "__main__":
    sys.exit(main())
