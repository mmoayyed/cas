---
name: cas-guidance-pass
description: "Run by the maintainer as /cas-guidance-pass [focus]: re-examine AGENTS.md and the skills, extract new skills or regroup misfiled guidance, moving text verbatim, and verify that nothing was lost."
disable-model-invocation: true
argument-hint: "[optional focus: a skill, a section of AGENTS.md, or a topic]"
---

# Agent guidance pass

Focus: `$ARGUMENTS` (none means the whole of AGENTS.md and `.claude/skills/`). The organization is fixed: AGENTS.md holds
the core rules and the skills index, subsystem guidance lives in skills under `.claude/skills/`, nothing goes into
per-module AGENTS.md files, and what fits no skill stays in AGENTS.md.

## 1. Plan and snapshot

- Write the plan at the top of `PLANS.md` and check items off as they are done.
- Snapshot before touching anything: copy `AGENTS.md`, `CLAUDE.md` and `.claude/` to
  `build/guidance-snapshot-<date>/` (the `build/` folder is ignored and may be cleaned). Other sessions edit these files
  too, so take the snapshot right before the edits and compare against it.

## 2. Survey

- Sizes: AGENTS.md per section, every skill in total, and per skill the headings with their bullet counts.
- Compare with the last pass (git history of `AGENTS.md` and `.claude/`) to see what was added since.
- Look for:
  - AGENTS.md bullets that belong to one subsystem (they move to its skill, or start a new skill when several share a
    topic no skill owns);
  - skills past about 35 KB or 500 lines (move self-contained sections verbatim to `references/<topic>.md` in the
    skill, linked from a "Reference files" list in `SKILL.md` that says when to read each), or holding a second
    concern that a reader of the first does not need (split them into skills);
  - bullets filed under a heading that does not describe them (regroup within the skill);
  - rules in an area skill that apply to every change (they move to AGENTS.md or to a cross-cutting skill such as
    `cas-java-style` or `cas-web-security`);
  - user-invoked skills and subagents whose descriptions no longer match what they do.

## 3. Change

- Move text verbatim. Write new text only for headings, one-line pointers, descriptions, index rows and step lists.
  Never drop or reword a rule; if one is wrong, report it instead.
- A bullet that continues the one before it ("That…", "Two facts…", "So…") moves together with it.
- Where text leaves a place readers will look for it, leave a one-line pointer to its new skill.
- A new skill gets `name` (its folder), a `description` of at most 1,024 characters without angle brackets that says
  what it covers and when to use it, a `# Title`, and a row in the AGENTS.md index. Update the descriptions and index
  rows of the skills it came from.
- Edit with a script or exact replacements, never by retyping a file from earlier output.

## 4. Verify

- Run `python3 .claude/skills/cas-guidance-pass/scripts/check_guidance.py build/guidance-snapshot-<date>`. It lists
  every line of the snapshot that is gone (each must be a deliberate rewrite you can name), every new line, and fails on
  frontmatter, title, code-fence or index problems.
- Check that skills you did not touch are identical to the snapshot; if another session changed one meanwhile, keep
  its change and say so.
- `git --no-optional-locks diff --check -- AGENTS.md .claude`, and no `.git/*.lock` left behind.
- Review the changed files in rounds per `cas-handoff` (at least four, stopping early only when a round finds nothing).

## 5. Report

What moved where (old and new sizes), what was regrouped, what stayed in AGENTS.md and why, the review rounds, a
ready-to-use commit message (`docs:` subject), and the next action.
