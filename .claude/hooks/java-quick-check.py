#!/usr/bin/env python3
"""PostToolUse hook for Edit/Write: flag a few CAS rules in Java lines an edit just added.

Compares the edited file with its committed version and reports only new lines that use `synchronized`, an inline
`//` comment, `@SneakyThrows`, or catch `RuntimeException`/`Error`. Exit code 2 shows the report to Claude; the edit
itself stays. Checkstyle remains the full check (cas-java-style).
"""
import json
import os
import re
import subprocess
import sys

RULES = [
    (re.compile(r"\bsynchronized\b"), "`synchronized` (use CasReentrantLock or another concurrency approach)"),
    (re.compile(r"^\s*//(?!\s*CHECKSTYLE)"), "inline `//` comment (explanation belongs in Javadoc)"),
    (re.compile(r"@SneakyThrows\b"), "`@SneakyThrows` (use the FunctionUtils helpers)"),
    (re.compile(r"catch\s*\(\s*(final\s+)?(java\.lang\.)?(RuntimeException|Error)\b"),
     "catching RuntimeException/Error (catch the specific exception, or Exception)"),
]


def committed_lines(path, root):
    relative = os.path.relpath(path, root)
    try:
        out = subprocess.run(["git", "--no-optional-locks", "show", "HEAD:" + relative], cwd=root,
                             capture_output=True, text=True, timeout=10)
        return set(out.stdout.splitlines()) if out.returncode == 0 else set()
    except Exception:
        return set()


def main():
    try:
        payload = json.load(sys.stdin)
        path = payload.get("tool_input", {}).get("file_path", "")
    except Exception:
        return 0
    if not path.endswith(".java") or not os.path.isfile(path):
        return 0
    root = os.environ.get("CLAUDE_PROJECT_DIR") or payload.get("cwd") or os.getcwd()
    before = committed_lines(path, root)
    findings = []
    with open(path, encoding="utf-8", errors="replace") as handle:
        for number, line in enumerate(handle, 1):
            line = line.rstrip("\n")
            if line in before:
                continue
            javadoc = line.lstrip().startswith(("*", "/*"))
            for pattern, message in RULES:
                if not javadoc and pattern.search(line):
                    findings.append("  %s:%d: %s" % (os.path.basename(path), number, message))
    if findings:
        print("CAS style check on lines this change added:\n" + "\n".join(findings), file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
