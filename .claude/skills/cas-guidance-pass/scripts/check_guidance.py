#!/usr/bin/env python3
"""Check an agent guidance pass against a snapshot taken before it.

Usage: check_guidance.py SNAPSHOT_DIR [REPO_DIR]

Compares every non-blank, non-heading line of AGENTS.md, .claude/skills/*/SKILL.md (frontmatter excluded) and the
skills' references/*.md with the snapshot, then checks each skill's frontmatter, title and code fences, that each
reference file is linked from its SKILL.md and each link resolves, and that the AGENTS.md index links every skill.
Exits 1 when a check fails; lines that are gone are listed for the caller to account for.
"""
import collections
import glob
import os
import re
import sys


def body_lines(path):
    lines = open(path, encoding="utf-8").read().split("\n")
    if path.endswith("SKILL.md") and lines and lines[0] == "---":
        lines = lines[lines.index("---", 1) + 1:]
    return [line for line in lines if line.strip() and not line.startswith("#")]


def corpus(root):
    files = [os.path.join(root, "AGENTS.md")] + sorted(glob.glob(os.path.join(root, ".claude/skills/*/SKILL.md")))
    files += sorted(glob.glob(os.path.join(root, ".claude/skills/*/references/*.md")))
    counter = collections.Counter()
    for path in files:
        if os.path.isfile(path):
            counter.update(body_lines(path))
    return counter


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    snapshot, repo = sys.argv[1], (sys.argv[2] if len(sys.argv) > 2 else ".")
    before, after = corpus(snapshot), corpus(repo)
    gone, new = before - after, after - before
    print("Lines gone: %d" % sum(gone.values()))
    for line in gone:
        print("  - " + line[:160])
    print("Lines new: %d" % sum(new.values()))
    for line in new:
        print("  + " + line[:160])

    failures = []
    names = set()
    for path in sorted(glob.glob(os.path.join(repo, ".claude/skills/*/SKILL.md"))):
        folder = os.path.basename(os.path.dirname(path))
        text = open(path, encoding="utf-8").read()
        match = re.match(r"---\n(.*?)\n---\n", text, re.S)
        if not match:
            failures.append("%s: no frontmatter" % folder)
            continue
        fields = dict(re.findall(r"^([a-z-]+):\s*(.*)$", match.group(1), re.M))
        description = fields.get("description", "").strip().strip('"')
        if fields.get("name") != folder:
            failures.append("%s: name %r does not match the folder" % (folder, fields.get("name")))
        if not description or len(description) > 1024 or "<" in description or ">" in description:
            failures.append("%s: description missing, longer than 1024 characters or with angle brackets" % folder)
        if not text[match.end():].lstrip("\n").startswith("# "):
            failures.append("%s: no '# Title' after the frontmatter" % folder)
        if text.count("```") % 2:
            failures.append("%s: unbalanced code fences" % folder)
        skill_dir = os.path.dirname(path)
        linked = set(re.findall(r"\]\((references/[^)#]+)\)", text))
        for reference in sorted(glob.glob(os.path.join(skill_dir, "references", "*.md"))):
            relative = os.path.relpath(reference, skill_dir)
            body = open(reference, encoding="utf-8").read()
            if relative not in linked:
                failures.append("%s: %s is not linked from SKILL.md" % (folder, relative))
            if not body.startswith("# "):
                failures.append("%s: %s has no '# Title'" % (folder, relative))
            if body.count("```") % 2:
                failures.append("%s: %s has unbalanced code fences" % (folder, relative))
        for target in sorted(linked):
            if not os.path.isfile(os.path.join(skill_dir, target)):
                failures.append("%s: SKILL.md links %s, which does not exist" % (folder, target))
        names.add(folder)
    index = set(re.findall(r"\]\(\.claude/skills/([^/]+)/SKILL\.md\)", open(os.path.join(repo, "AGENTS.md")).read()))
    for missing in sorted(names - index):
        failures.append("%s: no row in the AGENTS.md index" % missing)
    for broken in sorted(index - names):
        failures.append("AGENTS.md index links %s, which does not exist" % broken)

    print("Skills: %d, index rows: %d" % (len(names), len(index)))
    for failure in failures:
        print("FAIL " + failure)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
