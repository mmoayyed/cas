#!/usr/bin/env python3
"""PostToolUse hook for Edit/Write: run Checkstyle on the Java file an edit just changed.

Uses the rules, suppressions and import control in `style/` and the Checkstyle version of `gradle/libs.versions.toml`,
as the Gradle `checkstyleMain`/`checkstyleTest` tasks do, and reports errors only (warnings do not fail the build).
The `checkstyle-<version>-all.jar` is looked up as CAS_CHECKSTYLE_JAR, then under `build/tools/`; when missing it is
fetched once from the Checkstyle GitHub releases (a failed fetch is retried after a day). Java 21 or later comes from
CAS_CHECKSTYLE_JAVA, then JAVA_HOME, then the PATH. Without either, or on any other problem, the hook stays silent.
Exit code 2 shows the errors to Claude; the edit itself stays.
"""
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

RELEASES = "https://github.com/checkstyle/checkstyle/releases/download/checkstyle-%s/checkstyle-%s-all.jar"
ERROR = re.compile(r"^\[ERROR\] (.+?):(\d+)(?::\d+)?: (.*)$")
LIMIT = 25


def checkstyle_version(root):
    try:
        with open(os.path.join(root, "gradle", "libs.versions.toml"), encoding="utf-8") as handle:
            match = re.search(r'^checkstyle\s*=\s*"([^"]+)"', handle.read(), re.MULTILINE)
            return match.group(1) if match else None
    except OSError:
        return None


def checkstyle_jar(root):
    configured = os.environ.get("CAS_CHECKSTYLE_JAR")
    if configured:
        return configured if os.path.isfile(configured) else None
    version = checkstyle_version(root)
    if not version:
        return None
    tools = os.path.join(root, "build", "tools")
    jar = os.path.join(tools, "checkstyle-%s-all.jar" % version)
    if os.path.isfile(jar):
        return jar
    marker = jar + ".failed"
    if os.path.isfile(marker) and time.time() - os.path.getmtime(marker) < 86400:
        return None
    try:
        os.makedirs(tools, exist_ok=True)
        partial = "%s.%d.part" % (jar, os.getpid())
        with urllib.request.urlopen(RELEASES % (version, version), timeout=60) as response, open(partial, "wb") as out:
            out.write(response.read())
        os.replace(partial, jar)
        return jar
    except Exception:
        try:
            open(marker, "w").close()
        except OSError:
            pass
        return None


def java_command():
    configured = os.environ.get("CAS_CHECKSTYLE_JAVA")
    if configured:
        return configured
    home = os.environ.get("JAVA_HOME")
    if home and os.path.isfile(os.path.join(home, "bin", "java")):
        return os.path.join(home, "bin", "java")
    return "java"


def main():
    try:
        payload = json.load(sys.stdin)
        path = payload.get("tool_input", {}).get("file_path", "")
    except Exception:
        return 0
    root = os.environ.get("CLAUDE_PROJECT_DIR") or payload.get("cwd") or os.getcwd()
    rules = os.path.join(root, "style", "checkstyle-rules.xml")
    if (not path.endswith(".java") or not os.path.isfile(path) or "/generated/" in path
            or not os.path.isfile(rules) or not os.path.abspath(path).startswith(os.path.abspath(root) + os.sep)):
        return 0
    jar = checkstyle_jar(root)
    if not jar:
        return 0
    command = [java_command(),
               "-Dcheckstyle.suppressions.file=" + os.path.join(root, "style", "checkstyle-suppressions.xml"),
               "-Dcheckstyle.importcontrol.file=" + os.path.join(root, "style", "import-control.xml"),
               "-jar", jar, "-c", rules, os.path.abspath(path)]
    try:
        result = subprocess.run(command, cwd=root, capture_output=True, text=True, timeout=90)
    except Exception:
        return 0
    errors = []
    for line in result.stdout.splitlines():
        match = ERROR.match(line.strip())
        if match:
            errors.append("  %s:%s: %s" % (os.path.relpath(match.group(1), root), match.group(2), match.group(3)))
    if not errors:
        return 0
    shown = errors[:LIMIT]
    if len(errors) > LIMIT:
        shown.append("  ... and %d more" % (len(errors) - LIMIT))
    print("Checkstyle errors in %s (the Gradle checkstyle task fails on these):\n%s"
          % (os.path.relpath(path, root), "\n".join(shown)), file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
