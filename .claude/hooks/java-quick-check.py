#!/usr/bin/env python3
"""PostToolUse hook for Edit/Write: flag CAS rules that Checkstyle does not cover in Java lines an edit just added.

Compares the edited file with its committed version and reports only new lines (Javadoc and comment lines excepted).
The rules come from the maintainer's conventions and from the fixes he had to make after hand-offs: Error Prone and
deprecation failures under -Werror, codebase checks in `ci/checks`, and style corrections. `checkstyle-on-edit.py` runs
Checkstyle itself. Exit code 2 shows the report to Claude; the edit itself stays.
"""
import json
import os
import re
import subprocess
import sys

LINE_RULES = [
    (re.compile(r"\bsynchronized\b"), "`synchronized` (use CasReentrantLock or another concurrency approach)"),
    (re.compile(r"^\s*//(?!\s*CHECKSTYLE)"), "inline `//` comment (explanation belongs in Javadoc)"),
    (re.compile(r"@SneakyThrows\b"), "`@SneakyThrows` (use the FunctionUtils helpers)"),
    (re.compile(r"catch\s*\(\s*(final\s+)?(java\.lang\.)?(RuntimeException|Error)\b"),
     "catching RuntimeException/Error (catch the specific exception, or Exception)"),
    (re.compile(r"\.equalsIgnoreCase\(|\bStringUtils\.\w+IgnoreCase\("),
     "case-insensitive comparison (use `Strings.CI.equals/startsWith/...`)"),
    (re.compile(r"\bStringUtils\.(equals|equalsAny|startsWith|startsWithAny|endsWith|endsWithAny|removeStart|removeEnd"
                r"|replace|replaceOnce|indexOf|lastIndexOf|contains|containsAny|appendIfMissing|prependIfMissing)\("),
     "`StringUtils` comparison or search (use `Strings.CS`, or `Strings.CI` for case-insensitive)"),
    (re.compile(r'(?<![\\"\w])""(?!")'), '`""` (use `StringUtils.EMPTY`)'),
    (re.compile(r"\b(FileUtils|IOUtils|Files|URLEncoder|URLDecoder)\.\w+\(.*StandardCharsets\.\w+\.name\(\)"),
     "charset passed by name (pass the `Charset`; the String overloads are deprecated, and -Werror fails the build)"),
    (re.compile(r'System\.getProperty\(\s*"line\.separator"\s*\)'), "`line.separator` (use `System.lineSeparator()`)"),
    (re.compile(r"\b(\w+)\s*->\s*\1\s*[),]"), "identity lambda (use `Function.identity()`/`UnaryOperator.identity()`)"),
    (re.compile(r"\.putIfAbsent\(.*\bnew\b"), "`putIfAbsent` with an eagerly built value (use `computeIfAbsent`)"),
    (re.compile(r"assertEquals\(\s*[\w.]+\.class\s*,|assertEquals\([^,]*\.getClass\(\)\s*,"),
     "`assertEquals` on classes (use `assertSame`)"),
    (re.compile(r"@Execution\(\s*(ExecutionMode\.)?SAME_THREAD"),
     "`@Execution(SAME_THREAD)` (never add it back; make the test safe to run in parallel instead)"),
]
TEST_LINE_RULES = [
    (re.compile(r"\bThread\.sleep\("), "`Thread.sleep` in a test (wait for the condition with Awaitility `await()`)"),
]
CONSTRUCTOR_BODY = re.compile(r"^(this\.\w+\s*=\s*\w+;|super\(\);)$")


def committed_lines(path, root):
    relative = os.path.relpath(path, root)
    try:
        out = subprocess.run(["git", "--no-optional-locks", "show", "HEAD:" + relative], cwd=root,
                             capture_output=True, text=True, timeout=10)
        return set(out.stdout.splitlines()) if out.returncode == 0 else set()
    except Exception:
        return set()


def code_only(line):
    """The line without string literals, for rules that must not match text inside strings."""
    return re.sub(r'"(?:\\.|[^"\\])*"', '"…"', line)


def objects_hash_of_one(line):
    for match in re.finditer(r"\bObjects\.hash\(", line):
        depth, commas, index = 1, 0, match.end()
        while index < len(line) and depth:
            char = line[index]
            depth += 1 if char in "([{" else -1 if char in ")]}" else 0
            commas += 1 if char == "," and depth == 1 else 0
            index += 1
        if depth == 0 and commas == 0 and line[match.end():index - 1].strip():
            return True
    return False


def field_assigning_constructors(lines, new_numbers):
    """Line numbers of new constructors whose body only assigns parameters to fields, which Lombok generates."""
    names = set(re.findall(r"\b(?:class|enum|record)\s+(\w+)", "\n".join(lines)))
    found = []
    for number in sorted(new_numbers):
        line = lines[number - 1]
        match = re.match(r"^\s*(?:public\s+|protected\s+|private\s+)?(\w+)\s*\(", line)
        if not match or match.group(1) not in names:
            continue
        index = number - 1
        while index < len(lines) and "{" not in lines[index]:
            index += 1
        if index >= len(lines):
            continue
        body, depth = [], lines[index].count("{") - lines[index].count("}")
        tail = lines[index].split("{", 1)[1].strip()
        if tail and tail != "}":
            body.append(tail.rstrip("}").strip())
        index += 1
        while index < len(lines) and depth > 0:
            depth += lines[index].count("{") - lines[index].count("}")
            text = lines[index].strip()
            if depth > 0 or text != "}":
                body.append(text.rstrip("}").strip() if depth == 0 else text)
            index += 1
        statements = [s for s in body if s]
        if statements and all(CONSTRUCTOR_BODY.match(s) for s in statements):
            found.append(number)
    return found


def main():
    try:
        payload = json.load(sys.stdin)
        path = payload.get("tool_input", {}).get("file_path", "")
    except Exception:
        return 0
    if not path.endswith(".java") or not os.path.isfile(path):
        return 0
    root = os.environ.get("CLAUDE_PROJECT_DIR") or payload.get("cwd") or os.getcwd()
    relative = os.path.relpath(path, root)
    if relative.startswith("ci" + os.sep) or "/generated/" in path:
        return 0
    before = committed_lines(path, root)
    with open(path, encoding="utf-8", errors="replace") as handle:
        lines = handle.read().split("\n")
    test = "/src/test/" in path
    rules = LINE_RULES + (TEST_LINE_RULES if test else [])
    name = os.path.basename(path)
    findings, new_numbers = [], set()
    for number, line in enumerate(lines, 1):
        if line in before:
            continue
        new_numbers.add(number)
        stripped = line.lstrip()
        if stripped.startswith(("*", "/*")):
            continue
        code = code_only(line)
        for pattern, message in rules:
            subject = line if '""' in message or "line.separator" in message else code
            if pattern.search(subject):
                findings.append((number, "  %s:%d: %s" % (name, number, message)))
        if objects_hash_of_one(code):
            findings.append((number, "  %s:%d: `Objects.hash` of one value (use `Objects.hashCode`; Error Prone fails "
                                     "the build)" % (name, number)))
    for number in field_assigning_constructors(lines, new_numbers):
        findings.append((number, "  %s:%d: constructor that only assigns fields (Lombok `@RequiredArgsConstructor` or "
                                 "`@AllArgsConstructor` generates it, unless it takes a subset of the fields)"
                                 % (name, number)))
    if (re.fullmatch(r".*Tests\.java", relative) and not re.fullmatch(r".*(Base|Abstract).+Tests\.java", relative)
            and "@Tag" not in "\n".join(lines)):
        findings.append((0, "  %s: test class without a JUnit `@Tag` (CheckMissingTestTagAnnotation fails CI, and "
                            "tagged test tasks would not run it)" % name))
    if findings:
        report = "\n".join(text for _, text in sorted(findings))
        print("CAS checks on lines this change added (Checkstyle does not cover these):\n" + report, file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
