#!/usr/bin/env python3
"""PreToolUse hook for the read-only subagents: allow read-only Bash only.

With `--build` (cas-verifier) it also allows the build: `./gradlew`, `./testcas.sh`, `java` (the standalone Checkstyle
jar and the `ci/checks` codebase checks), `timeout` around an allowed command, removing `.git/*.lock`, and creating or
writing files under `build/` only. Both modes allow `ci/tests/puppeteer/select-scenarios.py`, which only prints.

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


GH_READ = {"pr": {"view", "diff", "checks", "list", "status"}, "issue": {"view", "list"},
           "repo": {"view"}, "run": {"view", "list"}, "release": {"view", "list"}}
GH_API_WRITING = ("-X", "--method", "-f", "-F", "--field", "--raw-field", "--input")


def gh_read_only(args):
    if not args:
        return False
    if args[0] == "search":
        return True
    if args[0] == "api":
        return not any(a == flag or a.startswith(flag + "=") or (flag.startswith("-") and len(flag) == 2 and a.startswith(flag))
                       for a in args[1:] for flag in GH_API_WRITING)
    return len(args) > 1 and args[1] in GH_READ.get(args[0], set())


CURL_WRITING_LONG = ("--output", "--remote-name", "--remote-name-all", "--output-dir", "--upload-file", "--data",
                     "--form", "--json", "--request", "--dump-header", "--cookie-jar", "--trace", "--create-dirs")
CURL_WRITING_SHORT = set("oOTdFXDc")


def curl_read_only(args):
    for word in args:
        if word.startswith("--"):
            if word.split("=", 1)[0].startswith(CURL_WRITING_LONG):
                return False
        elif word.startswith("-") and len(word) > 1 and CURL_WRITING_SHORT & set(word[1:]):
            return False
    return True


def refuse(reason):
    print("Blocked: this subagent is read-only (%s). Report the finding instead of changing anything." % reason,
          file=sys.stderr)
    return 2


BUILD = "--build" in sys.argv[1:]
BUILD_PROGRAMS = {"gradlew", "testcas.sh", "java"}


def under_build(path):
    return re.match(r"^(\./)?build/", path) is not None and ".." not in path


def scenario_selection(program, words):
    args = [w for w in words[1:] if not w.startswith("-")]
    return (program in ("python3", "python") and bool(args)
            and re.fullmatch(r"(\./)?ci/tests/puppeteer/select-scenarios\.py", args[0]) is not None)


def build_command(program, words):
    args = [w for w in words[1:] if not w.startswith("-")]
    if program in BUILD_PROGRAMS:
        return True
    if program == "rm":
        return bool(args) and all(re.fullmatch(r"(\./)?\.git/[\w.-]*\.lock", a) for a in args)
    if program in ("mkdir", "tar", "cp"):
        targets = args[-1:] if program == "cp" else args
        if program == "tar":
            names = [w for w in words[1:] if w.startswith("-") and not w.startswith("--") and "f" in w]
            if not names and len(words) > 1 and not words[1].startswith("-") and "f" in words[1]:
                names = [words[1]]
            index = words.index(names[0]) + 1 if names else -1
            if names and "x" in names[0]:
                where = words.index("-C") + 1 if "-C" in words else -1
                return 0 < where < len(words) and under_build(words[where])
            targets = [words[index]] if 0 < index < len(words) else []
        return bool(targets) and all(under_build(t) for t in targets)
    return False


def main():
    try:
        command = json.load(sys.stdin).get("tool_input", {}).get("command", "")
    except Exception:
        return 0
    for target in re.findall(r"(?<![0-9&])>>?\s*([^\s;&|]+)", re.sub(r"\d?>&\d", "", command)):
        if target != "/dev/null" and not (BUILD and under_build(target)):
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
        if program == "timeout" and BUILD:
            rest = words[1:]
            while rest and (rest[0].startswith("-") or re.fullmatch(r"\d+[smhd]?", rest[0])):
                rest = rest[1:]
            words = rest
            if not words:
                continue
            program = words[0].rsplit("/", 1)[-1]
        if BUILD and build_command(program, words):
            continue
        if scenario_selection(program, words):
            if "GITHUB_STEP_SUMMARY" in command:
                return refuse("writing a GitHub step summary")
            continue
        if program == "xargs":
            rest = [w for w in words[1:] if not w.startswith("-")]
            program = rest[0].rsplit("/", 1)[-1] if rest else "echo"
            words = rest or ["echo"]
        if program == "curl":
            if not curl_read_only(words[1:]):
                return refuse("curl writing a file or sending data")
            continue
        if program == "gh":
            if not gh_read_only(words[1:]):
                return refuse("gh %s" % " ".join(words[1:3]))
            continue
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
